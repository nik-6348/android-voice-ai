package com.nik.voiceassistant.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.nik.voiceassistant.data.macro.MacroDispatch
import com.nik.voiceassistant.data.macro.MacroStore
import com.nik.voiceassistant.data.macro.Trigger
import com.nik.voiceassistant.tools.DeviceToolExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Hardened local HTTP server (port 7474) for triggering Webhook macros from Tailscale (`100.64.0.0/10`)
 * or trusted private LAN subnets.
 *
 * Security controls:
 * 1. Source-IP allowlist: accepts only loopback, RFC1918 LAN, or Tailscale CGNAT addresses.
 * 2. POST-only trigger execution (blocks browser CSRF GET image/link attacks).
 * 3. Query-parameter `?token=` disabled so secrets never leak in URL logs.
 * 4. HMAC-SHA256 (`X-Timestamp` + `X-Signature: sha256=<hex>`) with 60s replay window & nonce/sig cache
 *    (plus constant-time `X-Webhook-Token` header fallback when a secret is vaulted).
 * 5. Per-IP brute-force backoff (429 Too Many Requests for 60s after 5 auth failures).
 */
object WebhookServer {
    const val PORT = 7474
    private const val TAG = "WebhookServer"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_ENABLED = "webhook_server_enabled"
    private const val PREF_REQUIRE_SECRET = "webhook_require_secret"

    internal const val REPLAY_WINDOW_SEC = 60L
    private const val MAX_AUTH_FAILURES = 5
    private const val LOCKOUT_DURATION_MS = 60_000L

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _requireSecret = MutableStateFlow(true)
    val requireSecret: StateFlow<Boolean> = _requireSecret.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Volatile private var prefsLoaded = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var lastScope: CoroutineScope? = null
    @Volatile private var lastExecutorProvider: (() -> DeviceToolExecutor?)? = null

    private data class FailureRecord(var count: Int = 0, var windowStartMs: Long = 0L, var blockedUntilMs: Long = 0L)
    private val failureTracker = ConcurrentHashMap<String, FailureRecord>()
    private val seenSignatures = ConcurrentHashMap<String, Long>()

    fun init(context: Context) {
        if (prefsLoaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _enabled.value = prefs.getBoolean(PREF_ENABLED, false)
        _requireSecret.value = prefs.getBoolean(PREF_REQUIRE_SECRET, true)
        prefsLoaded = true
    }

    fun isEnabled(context: Context): Boolean {
        init(context)
        return _enabled.value
    }

    fun setEnabled(
        context: Context,
        enabled: Boolean,
        scope: CoroutineScope? = null,
        toolExecutor: (() -> DeviceToolExecutor?)? = null
    ) {
        init(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_ENABLED, enabled).apply()
        _enabled.value = enabled
        if (scope != null) lastScope = scope
        if (toolExecutor != null) lastExecutorProvider = toolExecutor
        if (enabled) {
            val s = lastScope
            val e = lastExecutorProvider
            if (s != null && e != null) start(context, s, e)
        } else {
            stop()
        }
    }

    fun setRequireSecret(context: Context, required: Boolean) {
        init(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_REQUIRE_SECRET, required).apply()
        _requireSecret.value = required
    }

    internal fun secretMatches(expected: String, provided: String?): Boolean {
        if (provided.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8)
        )
    }

    /** Computes `sha256=<lowercase hex>` over `"$timestampSec.$method.$normalizedPath"`. */
    internal fun computeHmacHeader(secret: String, timestampSec: Long, method: String, normalizedPath: String): String {
        val payload = "$timestampSec.${method.uppercase()}.$normalizedPath"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        return "sha256=" + digest.joinToString("") { "%02x".format(it) }
    }

    internal fun verifyHmac(
        secret: String,
        timestampHeader: String?,
        signatureHeader: String?,
        method: String,
        normalizedPath: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        replayCache: MutableMap<String, Long>? = seenSignatures
    ): Boolean {
        val ts = timestampHeader?.trim()?.toLongOrNull() ?: return false
        val sig = signatureHeader?.trim()?.lowercase() ?: return false
        if (abs(nowSec - ts) > REPLAY_WINDOW_SEC) return false

        val expected = computeHmacHeader(secret, ts, method, normalizedPath)
        val rawHexExpected = expected.removePrefix("sha256=")
        val providedNormalized = if (sig.startsWith("sha256=")) sig else "sha256=$sig"
        val matches = MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            providedNormalized.toByteArray(Charsets.UTF_8)
        )
        if (!matches) return false

        if (replayCache != null) {
            pruneReplayCache(nowSec, replayCache)
            val replayKey = "$ts:$rawHexExpected:$normalizedPath"
            if (replayCache.putIfAbsent(replayKey, ts) != null) {
                return false
            }
        }
        return true
    }

    internal fun pruneReplayCache(
        nowSec: Long = System.currentTimeMillis() / 1000L,
        replayCache: MutableMap<String, Long> = seenSignatures
    ) {
        replayCache.entries.removeIf { abs(nowSec - it.value) > REPLAY_WINDOW_SEC + 5L }
        if (replayCache.size > 512) {
            val overflow = replayCache.size - 512
            replayCache.entries.sortedBy { it.value }.take(overflow).forEach { replayCache.remove(it.key) }
        }
    }

    internal fun requiresSecretForAddress(addr: InetAddress?, requireSecretSetting: Boolean): Boolean {
        if (addr == null) return true
        return requireSecretSetting || !addr.isLoopbackAddress
    }

    /** Only permits loopback, RFC1918 LAN, Tailscale CGNAT (100.64.0.0/10), or IPv6 ULA/link-local. */
    internal fun isAllowedAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        if (addr is Inet4Address) {
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16
            if (b0 == 10) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
            // Tailscale CGNAT: 100.64.0.0/10 (100.64.0.0 - 100.127.255.255)
            if (b0 == 100 && b1 in 64..127) return true
            return false
        }
        if (addr is Inet6Address) {
            val b0 = addr.address[0].toInt() and 0xFF
            // IPv6 ULA fc00::/7
            return (b0 and 0xFE) == 0xFC
        }
        return false
    }

    private fun isRateLimited(ip: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val rec = failureTracker[ip] ?: return false
        if (rec.blockedUntilMs > nowMs) return true
        if (nowMs - rec.windowStartMs > LOCKOUT_DURATION_MS) {
            failureTracker.remove(ip)
        }
        return false
    }

    private fun noteAuthFailure(ip: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val rec = failureTracker.computeIfAbsent(ip) { FailureRecord(0, nowMs, 0L) }
        synchronized(rec) {
            if (nowMs - rec.windowStartMs > LOCKOUT_DURATION_MS) {
                rec.count = 0
                rec.windowStartMs = nowMs
                rec.blockedUntilMs = 0L
            }
            rec.count++
            if (rec.count >= MAX_AUTH_FAILURES) {
                rec.blockedUntilMs = nowMs + LOCKOUT_DURATION_MS
                return true
            }
            return false
        }
    }

    fun start(context: Context, scope: CoroutineScope, toolExecutor: () -> DeviceToolExecutor?) {
        init(context)
        lastScope = scope
        lastExecutorProvider = toolExecutor
        if (!_enabled.value) {
            Log.i(TAG, "Webhook server is disabled in Settings — not starting")
            return
        }
        if (serverSocket?.isClosed == false) return
        scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket(PORT).also { serverSocket = it }
                _running.value = true
                Log.i(TAG, "Webhook server listening on port $PORT (requireSecret=${_requireSecret.value}, HMAC+IP allowlist active)")
                while (isActive && !ss.isClosed) {
                    val client = try { ss.accept() } catch (e: SocketException) { break }
                    launch { handle(client, context, toolExecutor) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Webhook server failed to start or crashed: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                _running.value = false
            }
        }
    }

    fun stop() {
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        _running.value = false
        Log.i(TAG, "Webhook server stopped")
    }

    /** Best-effort: returns the phone's Tailscale / Wi-Fi IP, or null if offline. */
    fun localAddress(context: Context): String? {
        return try {
            @Suppress("DEPRECATION")
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            val wifiIp = wm?.connectionInfo?.ipAddress ?: 0
            if (wifiIp != 0) {
                return "${wifiIp and 0xff}.${(wifiIp shr 8) and 0xff}.${(wifiIp shr 16) and 0xff}.${(wifiIp shr 24) and 0xff}"
            }
            NetworkInterface.getNetworkInterfaces()?.asSequence()
                ?.flatMap { iface -> iface.inetAddresses.asSequence() }
                ?.firstOrNull { addr -> !addr.isLoopbackAddress && addr.hostAddress?.contains(':') == false }
                ?.hostAddress
        } catch (_: Exception) { null }
    }

    private suspend fun handle(client: Socket, context: Context, toolExecutor: () -> DeviceToolExecutor?) =
        withContext(Dispatchers.IO) {
            try {
                client.soTimeout = 3000
                val writer = PrintWriter(client.getOutputStream(), true)
                val remoteAddr = client.inetAddress
                val remoteIp = remoteAddr?.hostAddress ?: "unknown"

                if (!isAllowedAddress(remoteAddr)) {
                    Log.w(TAG, "Rejected webhook connection from disallowed IP: $remoteIp")
                    sendResponse(writer, "403 Forbidden", """{"ok":false,"error":"ip_not_allowed"}""")
                    return@withContext
                }
                if (isRateLimited(remoteIp)) {
                    sendResponse(writer, "429 Too Many Requests", """{"ok":false,"error":"rate_limited"}""")
                    return@withContext
                }

                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val requestLine = reader.readLine() ?: return@withContext
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0)?.uppercase() ?: "GET"
                val rawPath = parts.getOrNull(1) ?: "/"

                val headers = mutableMapOf<String, String>()
                var line: String?
                var headerCount = 0
                while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                    if (++headerCount > 64) break
                    val colon = line!!.indexOf(':')
                    if (colon > 0) headers[line!!.substring(0, colon).trim().lowercase()] = line!!.substring(colon + 1).trim()
                }

                val (pathPart, queryPart) = if ('?' in rawPath) {
                    rawPath.substringBefore('?') to rawPath.substringAfter('?')
                } else { rawPath to "" }

                if (method == "GET" && pathPart == "/health") {
                    sendResponse(writer, "200 OK", """{"ok":true,"service":"shiv-webhook","auth":"hmac-sha256"}""")
                    return@withContext
                }

                if (method != "POST") {
                    sendResponse(writer, "405 Method Not Allowed", """{"ok":false,"error":"post_required"}""")
                    return@withContext
                }

                val queryParams = queryPart.split('&').filter { it.isNotBlank() }.associate {
                    val kv = it.split('=', limit = 2); (kv.getOrNull(0) ?: "") to (kv.getOrNull(1) ?: "")
                }
                if (queryParams.containsKey("token")) {
                    sendResponse(writer, "400 Bad Request", """{"ok":false,"error":"query_token_forbidden"}""")
                    return@withContext
                }

                val webhookPath = pathPart.removePrefix("/webhook").trimStart('/').lowercase()
                val tokenFromHeader = headers["x-webhook-token"]
                val timestampHeader = headers["x-timestamp"]
                val signatureHeader = headers["x-signature"]

                Log.i(TAG, "Webhook request: POST /$webhookPath from $remoteIp")

                val allMacros = MacroStore.getAll(context)
                val pathMacros = allMacros.filter { macro ->
                    macro.enabled && macro.triggers.any { trig ->
                        trig is Trigger.Webhook && trig.path.trimStart('/').lowercase() == webhookPath
                    }
                }
                if (pathMacros.isEmpty()) {
                    sendResponse(writer, "404 Not Found", """{"ok":false,"error":"no_webhook_for_path"}""")
                    return@withContext
                }

                pruneReplayCache()
                val mustHaveSecret = requiresSecretForAddress(remoteAddr, _requireSecret.value)
                var rejectedForMissingSecret = false
                val macros = pathMacros.filter { macro ->
                    macro.triggers.any { trig ->
                        if (trig !is Trigger.Webhook || trig.path.trimStart('/').lowercase() != webhookPath) {
                            false
                        } else {
                            val secret = MacroStore.resolveWebhookSecret(context, trig)
                            if (secret.isNullOrBlank()) {
                                if (mustHaveSecret) {
                                    rejectedForMissingSecret = true
                                    false
                                } else {
                                    true
                                }
                            } else {
                                verifyHmac(secret, timestampHeader, signatureHeader, method, "/webhook/$webhookPath") ||
                                    secretMatches(secret, tokenFromHeader)
                            }
                        }
                    }
                }

                if (macros.isEmpty()) {
                    val lockedOut = noteAuthFailure(remoteIp)
                    val status = if (lockedOut) "429 Too Many Requests" else "403 Forbidden"
                    val msg = when {
                        lockedOut -> "rate_limited"
                        rejectedForMissingSecret -> "secret_required"
                        else -> "invalid_signature_or_token"
                    }
                    sendResponse(writer, status, """{"ok":false,"error":"$msg"}""")
                    return@withContext
                }

                failureTracker.remove(remoteIp)
                val executor = toolExecutor()
                if (executor == null) {
                    sendResponse(writer, "503 Service Unavailable", """{"ok":false,"error":"assistant_not_ready"}""")
                    return@withContext
                }
                macros.forEach { macro ->
                    MacroDispatch.run(context, macro, executor)
                    Log.i(TAG, "Fired webhook macro '${macro.title}' for path /$webhookPath")
                }

                sendResponse(writer, "200 OK", """{"ok":true,"fired":${macros.size}}""")
            } catch (e: Exception) {
                Log.w(TAG, "Error handling webhook request: ${e.message}")
            } finally {
                try { client.close() } catch (_: Exception) {}
            }
        }

    private fun sendResponse(writer: PrintWriter, status: String, body: String) {
        writer.print("HTTP/1.1 $status\r\n")
        writer.print("Content-Type: application/json\r\n")
        writer.print("Content-Length: ${body.toByteArray().size}\r\n")
        writer.print("Connection: close\r\n")
        writer.print("\r\n")
        writer.print(body)
        writer.flush()
    }
}
