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
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.NetworkInterface
import java.security.MessageDigest

/**
 * Tiny HTTP server (port 7474) that runs on the phone itself, reachable only from the same local
 * network (Wi-Fi or Tailscale). An incoming POST/GET to /webhook/<path> fires any macro that has a
 * matching Trigger.Webhook. Disabled by default and can be toggled on/off in Settings.
 */
object WebhookServer {
    const val PORT = 7474
    private const val TAG = "WebhookServer"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_ENABLED = "webhook_server_enabled"
    private const val PREF_REQUIRE_SECRET = "webhook_require_secret"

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

    private fun secretMatches(expected: String, provided: String?): Boolean {
        if (provided.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8)
        )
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
                Log.i(TAG, "Webhook server listening on port $PORT (requireSecret=${_requireSecret.value})")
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

    /** Best-effort: returns the phone's LAN IP, or null if Wi-Fi is disconnected. */
    fun localAddress(context: Context): String? {
        return try {
            // Try Wi-Fi first (fast path)
            @Suppress("DEPRECATION")
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            val wifiIp = wm?.connectionInfo?.ipAddress ?: 0
            if (wifiIp != 0) {
                return "${wifiIp and 0xff}.${(wifiIp shr 8) and 0xff}.${(wifiIp shr 16) and 0xff}.${(wifiIp shr 24) and 0xff}"
            }
            // Fall back to iterating network interfaces (works for Tailscale too)
            NetworkInterface.getNetworkInterfaces()?.asSequence()
                ?.flatMap { iface -> iface.inetAddresses.asSequence() }
                ?.firstOrNull { addr -> !addr.isLoopbackAddress && addr.hostAddress?.contains(':') == false }
                ?.hostAddress
        } catch (e: Exception) { null }
    }

    private suspend fun handle(client: Socket, context: Context, toolExecutor: () -> DeviceToolExecutor?) =
        withContext(Dispatchers.IO) {
            try {
                client.soTimeout = 3000
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                val writer = PrintWriter(client.getOutputStream(), true)

                // Parse the request line: "POST /webhook/my-path HTTP/1.1"
                val requestLine = reader.readLine() ?: return@withContext
                val parts = requestLine.split(" ")
                val rawPath = if (parts.size >= 2) parts[1] else "/"

                // Collect headers
                val headers = mutableMapOf<String, String>()
                var line: String?
                while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                    val colon = line!!.indexOf(':')
                    if (colon > 0) headers[line!!.substring(0, colon).trim().lowercase()] = line!!.substring(colon + 1).trim()
                }

                // Normalise path and extract query params
                val (pathPart, queryPart) = if ('?' in rawPath) {
                    rawPath.substringBefore('?') to rawPath.substringAfter('?')
                } else { rawPath to "" }
                val queryParams = queryPart.split('&').associate {
                    val kv = it.split('=', limit = 2); (kv.getOrNull(0) ?: "") to (kv.getOrNull(1) ?: "")
                }

                // Webhook path: /webhook/<path> or /<path>
                val webhookPath = pathPart.removePrefix("/webhook").trimStart('/').lowercase()
                val tokenFromHeader = headers["x-webhook-token"]
                val tokenFromQuery = queryParams["token"]

                Log.i(TAG, "Webhook request: $requestLine path=$webhookPath")

                // Find matching macros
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

                val mustHaveSecret = _requireSecret.value
                var rejectedForMissingSecret = false
                val macros = pathMacros.filter { macro ->
                    macro.triggers.any { trig ->
                        if (trig !is Trigger.Webhook || trig.path.trimStart('/').lowercase() != webhookPath) {
                            false
                        } else if (trig.secret.isNullOrBlank()) {
                            if (mustHaveSecret) {
                                rejectedForMissingSecret = true
                                false
                            } else {
                                true
                            }
                        } else {
                            secretMatches(trig.secret, tokenFromHeader) || secretMatches(trig.secret, tokenFromQuery)
                        }
                    }
                }

                if (macros.isEmpty()) {
                    val msg = if (rejectedForMissingSecret) "secret_required" else "wrong_token"
                    sendResponse(writer, "403 Forbidden", """{"ok":false,"error":"$msg"}""")
                    return@withContext
                }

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
