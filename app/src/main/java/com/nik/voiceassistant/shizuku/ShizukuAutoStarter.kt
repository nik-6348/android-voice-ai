package com.nik.voiceassistant.shizuku

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.R
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.PaymentGuard
import com.nik.voiceassistant.service.PhoneAgentService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure JVM decision policy for non-root Shizuku boot/disconnect recovery.
 */
object ShizukuAutoStartPolicy {
    const val MAX_AUTO_ATTEMPTS_PER_BOOT = 5
    const val RETRY_COOLDOWN_MS = 25_000L

    fun shouldAttemptUiAutoStart(
        enabled: Boolean,
        shizukuInstalled: Boolean,
        binderAlive: Boolean,
        isUnlocked: Boolean,
        wifiConnected: Boolean,
        accessibilityConnected: Boolean,
        idleCall: Boolean,
        notInPayment: Boolean,
        bootAlreadyHandled: Boolean,
        forceManual: Boolean = false,
        attemptsThisBoot: Int = 0,
        lastAttemptMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!enabled || !shizukuInstalled || binderAlive) return false
        if (!isUnlocked || !wifiConnected || !accessibilityConnected) return false
        if (!idleCall || !notInPayment) return false
        if (forceManual) return true
        if (bootAlreadyHandled) return false
        if (attemptsThisBoot >= MAX_AUTO_ATTEMPTS_PER_BOOT) return false
        if (lastAttemptMs > 0L && (nowMs - lastAttemptMs) < RETRY_COOLDOWN_MS) return false
        return true
    }

    /** Exact match for the "Start" button inside Shizuku's Wireless Debugging card. */
    fun matchesShizukuStartAction(rawText: String?): Boolean {
        val cleaned = rawText
            ?.replace(Regex("[^A-Za-z0-9\\s-]"), " ")
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.lowercase()
            .orEmpty()
        return cleaned == "start"
    }

    fun isShizukuRunningBanner(rawText: String?): Boolean =
        rawText?.contains("shizuku is running", ignoreCase = true) == true
}

/**
 * Restores Shizuku automatically after device reboot or unexpected kill without requiring a PC:
 * 1) Keeps `WRITE_SECURE_SETTINGS` self-granted whenever Shizuku shell is connected.
 * 2) On boot / unlock / Wi-Fi reconnect, turns on `adb_wifi_enabled` (Wireless Debugging).
 * 3) If Shizuku 13.5 binder doesn't wake silently, uses Shiv's Accessibility helper (when unlocked
 *    and idle) to tap "Start" inside Shizuku's Wireless Debugging card and return Home.
 * 4) Falls back cleanly to a 1-tap notification when Accessibility is off or device is locked.
 */
object ShizukuAutoStarter {
    private const val TAG = "ShizukuAutoStarter"
    private const val PREFS = "shizuku_auto_start"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
    private const val KEY_LAST_STATUS = "last_status"
    private const val NOTIF_CHANNEL = "shizuku_recovery"
    private const val NOTIF_ID = 4812

    data class AutoStartStatus(
        val enabled: Boolean = true,
        val writeSecureGranted: Boolean = false,
        val wirelessAdbOn: Boolean = false,
        val wifiConnected: Boolean = false,
        val accessibilityReady: Boolean = false,
        val lastMessage: String = "Idle"
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val wifiWatcherRegistered = AtomicBoolean(false)
    private val unlockReceiverRegistered = AtomicBoolean(false)
    @Volatile private var attemptsInCurrentBoot = 0
    @Volatile private var attemptsForBootCount = -2
    @Volatile private var lastUiAttemptAtMs = 0L

    private val _status = MutableStateFlow(AutoStartStatus())
    val status: StateFlow<AutoStartStatus> = _status.asStateFlow()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        refreshSnapshot(context)
    }

    fun hasWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun isWirelessAdbEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        // Check ALL networks so Tailscale VPN or dual-network Cellular never hides an active Wi-Fi connection.
        val hasWifiNet = runCatching {
            cm.allNetworks.any { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }.getOrDefault(false)
        if (hasWifiNet) return true
        val wm = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull()
        return wm?.isWifiEnabled == true && runCatching { wm.connectionInfo?.networkId ?: -1 }.getOrDefault(-1) >= 0
    }

    private fun currentBootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    fun refreshSnapshot(context: Context) {
        val app = context.applicationContext
        _status.value = AutoStartStatus(
            enabled = isEnabled(app),
            writeSecureGranted = hasWriteSecureSettings(app),
            wirelessAdbOn = isWirelessAdbEnabled(app),
            wifiConnected = isWifiConnected(app),
            accessibilityReady = PhoneAgentService.instance != null,
            lastMessage = prefs(app).getString(KEY_LAST_STATUS, "Ready") ?: "Ready"
        )
    }

    private fun updateMessage(context: Context, msg: String) {
        prefs(context).edit().putString(KEY_LAST_STATUS, msg).apply()
        refreshSnapshot(context)
        Log.w(TAG, msg)
    }

    /** Registers passive Wi-Fi + screen-unlock observers so auto-start retries whenever conditions are met. */
    fun ensureWatchersRegistered(context: Context) {
        val app = context.applicationContext
        if (unlockReceiverRegistered.compareAndSet(false, true)) {
            runCatching {
                val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent?) {
                        if (intent?.action == Intent.ACTION_USER_PRESENT) {
                            onBootOrUnlock(app, "user_unlocked")
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    app.registerReceiver(receiver, filter)
                }
            }.onFailure {
                unlockReceiverRegistered.set(false)
            }
        }
        registerWifiRetryCallback(app)
    }

    private fun isPrimaryUserProcess(): Boolean =
        (android.os.Process.myUid() / 100_000) == 0

    /** Called on BOOT_COMPLETED, USER_UNLOCKED, MY_PACKAGE_REPLACED, USER_PRESENT, or Accessibility connect. */
    fun onBootOrUnlock(context: Context, reason: String) {
        if (!isPrimaryUserProcess()) return
        val app = context.applicationContext
        ensureWatchersRegistered(app)
        refreshSnapshot(app)
        if (!isEnabled(app)) return
        scope.launch {
            delay(1_200L)
            triggerAutoStart(app, reason = reason, forceManual = false)
        }
    }

    fun onBinderDied(context: Context?) {
        val app = context?.applicationContext ?: return
        if (!isEnabled(app)) return
        scope.launch {
            delay(1_500L)
            triggerAutoStart(app, reason = "binder_died", forceManual = false)
        }
    }

    fun triggerAutoStartAsync(context: Context, reason: String, forceManual: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            triggerAutoStart(app, reason = reason, forceManual = forceManual)
        }
    }

    /**
     * Best-effort Wireless Debugging switch-on using `WRITE_SECURE_SETTINGS`.
     * Returns `(enabledNow, diagnosticNote)`.
     */
    fun enableWirelessDebuggingIfPermitted(context: Context): Pair<Boolean, String> {
        if (!hasWriteSecureSettings(context)) {
            return false to "WRITE_SECURE_SETTINGS not granted (connect Shizuku once to self-grant)"
        }
        return runCatching {
            Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
            val actual = isWirelessAdbEnabled(context)
            if (actual) true to "Wireless Debugging turned ON"
            else false to "OS kept Wireless Debugging OFF (check Developer Options)"
        }.getOrElse { e ->
            false to "OS blocked adb_wifi_enabled: ${e.javaClass.simpleName}"
        }
    }

    suspend fun triggerAutoStart(context: Context, reason: String, forceManual: Boolean = false): Boolean {
        if (!isPrimaryUserProcess()) return false
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return false
        try {
            ShizukuCallBridge.init(app)
            if (!isEnabled(app) && !forceManual) return false
            val s = ShizukuCallBridge.state.value
            if (!s.installed) {
                updateMessage(app, "Shizuku app not installed")
                return false
            }

            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                ShizukuCallBridge.bindService()
                markBootHandled(app)
                cancelRecoveryNotification(app)
                updateMessage(app, "Shizuku already running ($reason)")
                return true
            }

            val wifiNow = isWifiConnected(app)
            if (!wifiNow && !forceManual) {
                registerWifiRetryCallback(app)
                updateMessage(app, "Mobile Data only — connect Wi-Fi/hotspot 5s once to start Shizuku ($reason)")
                return false
            }

            val (adbOn, adbNote) = enableWirelessDebuggingIfPermitted(app)
            if (!adbOn && !isWirelessAdbEnabled(app)) {
                val msg = if (!wifiNow) {
                    "Mobile Data only: Android OS blocks Wireless Debugging without Wi-Fi. Connect any Wi-Fi or 2nd-phone hotspot for 5s once; then Mobile Data works all day."
                } else {
                    adbNote
                }
                updateMessage(app, msg)
                if (!forceManual) return false
                if (!wifiNow) return false
            }

            // Give Shizuku daemon a brief window in case it wakes silently once adb_wifi_enabled=1
            repeat(6) {
                if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                    ShizukuCallBridge.bindService()
                    markBootHandled(app)
                    cancelRecoveryNotification(app)
                    updateMessage(app, "Shizuku auto-started silently ($reason)")
                    return true
                }
                delay(350L)
            }

            val km = app.getSystemService(KeyguardManager::class.java)
            val unlocked = km?.isKeyguardLocked != true
            val a11ySvc = PhoneAgentService.instance
            val idleCall = CallHandoffController.state.value.phase == CallHandoffController.Phase.IDLE
            val notInPayment = PaymentGuard.pausedFor == null
            val bootCount = currentBootCount(app)
            if (bootCount >= 0 && bootCount != attemptsForBootCount) {
                attemptsForBootCount = bootCount
                attemptsInCurrentBoot = 0
                lastUiAttemptAtMs = 0L
            }
            val bootAlreadyHandled = bootCount >= 0 && prefs(app).getInt(KEY_LAST_BOOT_COUNT, -2) == bootCount
            val nowMs = System.currentTimeMillis()

            if (ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                    enabled = isEnabled(app) || forceManual,
                    shizukuInstalled = s.installed,
                    binderAlive = false,
                    isUnlocked = unlocked,
                    wifiConnected = isWifiConnected(app),
                    accessibilityConnected = a11ySvc != null,
                    idleCall = idleCall,
                    notInPayment = notInPayment,
                    bootAlreadyHandled = bootAlreadyHandled,
                    forceManual = forceManual,
                    attemptsThisBoot = attemptsInCurrentBoot,
                    lastAttemptMs = lastUiAttemptAtMs,
                    nowMs = nowMs
                )
            ) {
                attemptsInCurrentBoot++
                lastUiAttemptAtMs = nowMs
                val launchIntent = app.packageManager.getLaunchIntentForPackage(ShizukuCallBridge.SHIZUKU_PKG)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (launchIntent != null && a11ySvc != null) {
                    app.startActivity(launchIntent)
                    var clickedStart = false
                    val deadline = System.currentTimeMillis() + 12_000L
                    while (System.currentTimeMillis() < deadline) {
                        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                            markBootHandled(app)
                            ShizukuCallBridge.bindService()
                            cancelRecoveryNotification(app)
                            a11ySvc.returnHomeCleanly()
                            updateMessage(app, "Shizuku auto-started via Wireless Debugging")
                            return true
                        }
                        if (!clickedStart) {
                            clickedStart = a11ySvc.tryAutoStartShizukuViaAccessibility()
                        } else {
                            // Also dismiss Android's "Allow wireless debugging on this network?" dialog if shown
                            a11ySvc.tryApproveWirelessDebugNetworkDialog()
                        }
                        delay(500L)
                    }
                    a11ySvc.returnHomeCleanly()
                    if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                        markBootHandled(app)
                        ShizukuCallBridge.bindService()
                        cancelRecoveryNotification(app)
                        updateMessage(app, "Shizuku auto-started via Wireless Debugging")
                        return true
                    }
                    updateMessage(app, "Shizuku opened — check Wireless Debugging pairing")
                    postRecoveryNotification(app)
                    return false
                }
            }

            if (!bootAlreadyHandled) {
                val why = when {
                    !unlocked -> "Unlock phone on Wi-Fi to auto-start Shizuku"
                    a11ySvc == null -> "Turn On Shiv Accessibility to auto-start Shizuku"
                    else -> "Shizuku stopped ($reason) — tap to start on Wi-Fi"
                }
                updateMessage(app, why)
                postRecoveryNotification(app)
            } else {
                refreshSnapshot(app)
            }
            return false
        } finally {
            running.set(false)
        }
    }

    private fun markBootHandled(context: Context) {
        val boot = currentBootCount(context)
        if (boot >= 0) {
            prefs(context).edit().putInt(KEY_LAST_BOOT_COUNT, boot).apply()
        }
    }

    private fun registerWifiRetryCallback(context: Context) {
        if (!wifiWatcherRegistered.compareAndSet(false, true)) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
                    scope.launch {
                        // Wait briefly for Wi-Fi IP & Keyguard state to settle after association
                        delay(1_500L)
                        triggerAutoStart(context, reason = "wifi_available", forceManual = false)
                    }
                }
            })
        }.onFailure {
            wifiWatcherRegistered.set(false)
        }
    }

    private fun postRecoveryNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    NOTIF_CHANNEL,
                    "Shizuku Recovery",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "1-tap Shizuku restart after reboot"
                }
            )
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(ShizukuCallBridge.SHIZUKU_PKG)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?: return
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, NOTIF_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Shizuku stopped after reboot")
            .setContentText("Tap to start Shizuku via Wireless Debugging")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    private fun cancelRecoveryNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }
}
