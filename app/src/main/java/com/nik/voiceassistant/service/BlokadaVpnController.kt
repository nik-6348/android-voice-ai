package com.nik.voiceassistant.service

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.Settings
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Calendar

/**
 * Manages Blokada AdBlocker VPN activation safely on Android TV / STB devices.
 *
 * Problem it solves:
 * Jio STB lacks a hardware RTC battery and starts at year 2015 on boot.
 * If Blokada VPN (using DNS-over-HTTPS / DoH) is started before system time is
 * synchronized via NTP, Cloudflare DoH SSL certificate validation fails (CertificateNotYetValid).
 * Furthermore, Android's always_on_vpn_app or premature VPN startup traps DNS queries into tun0.
 * Because DNS fails, domain names like time.jio.com or time.google.com can NEVER resolve, creating
 * a permanent deadlock: DNS Deadlock -> No NTP -> Clock stays at 2015 -> All OTT apps show network error.
 *
 * Solution:
 * 1. Disable Android's always_on_vpn_app so Blokada is never started by the OS before the clock is synced.
 * 2. If year < 2026, instantly advance the system clock to max(lastSavedTime, BUILD_TIME) so SSL certs
 *    are immediately valid.
 * 3. Actively query static Anycast NTP IPs (216.239.35.0, 162.159.200.1, 129.6.15.28) over raw UDP port 123
 *    (requiring ZERO DNS lookups).
 * 4. Update the system clock via AlarmManager.setTime() and system settings.
 * 5. ONLY AFTER the system clock is verified to be >= 2026, safely launch Blokada AdBlocker.
 */
object BlokadaVpnController {
    private const val TAG = "BlokadaVpnController"
    private const val BLOKADA_PKG = "org.blokada.origin.alarm"
    private const val MIN_VALID_YEAR = 2026

    // Baseline fallback epoch: Nov 19, 2026 15:00:00 GMT+5:30 (approx 1763544600000 ms)
    private const val BUILD_TIME_MILLIS = 1763544600000L
    private const val PREF_FILE = "time_guard_prefs"
    private const val KEY_LAST_TIMESTAMP = "last_known_timestamp"

    // Raw Anycast NTP IPs that require ZERO DNS resolution
    private val STATIC_NTP_IPS = listOf(
        "216.239.35.0",   // time.google.com Anycast IP
        "216.239.35.4",   // time.google.com Anycast IP
        "162.159.200.1",  // time.cloudflare.com Anycast IP
        "129.6.15.28"     // time.nist.gov Anycast IP
    )

    @Volatile
    private var isListening = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun isSystemTimeSynchronized(): Boolean {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        return year >= MIN_VALID_YEAR
    }

    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    /**
     * Entry point on STB boot, service connection, or network change.
     */
    fun ensureBlokadaVpnSafely(context: Context) {
        val appContext = context.applicationContext

        Thread {
            try {
                // 1. Prevent Android OS from auto-starting Blokada before time sync
                preventAlwaysOnVpnDeadlock(appContext)

                // 2. Check if time is already valid
                if (isSystemTimeSynchronized()) {
                    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                    Log.i(TAG, "STB clock is valid (year: $currentYear). Saving timestamp and launching Blokada if needed.")
                    saveCurrentTimestamp(appContext, System.currentTimeMillis())
                    launchBlokadaIfInactive(appContext)
                    return@Thread
                }

                // 3. Time is invalid (< 2026, e.g. 2015 after power cycle)
                val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                Log.w(TAG, "STB clock is NOT synchronized (current year: $currentYear < $MIN_VALID_YEAR).")
                Log.w(TAG, "Executing Standalone Boot NTP Guard to prevent DoH SSL deadlock...")

                // Step 3a: Immediately advance clock to last known or build timestamp
                // This breaks the immediate SSL certificate deadlock for any active network requests
                val fallbackTime = getBestFallbackTime(appContext)
                Log.i(TAG, "Immediately advancing system clock to fallback timestamp: $fallbackTime")
                applySystemTime(appContext, fallbackTime)

                // Step 3b: Actively query Anycast NTP servers over UDP (no DNS needed)
                val ntpTime = querySntpDirect()
                if (ntpTime != null && ntpTime > BUILD_TIME_MILLIS) {
                    Log.i(TAG, "Active SNTP sync successful! Exact NTP time: $ntpTime")
                    applySystemTime(appContext, ntpTime)
                    saveCurrentTimestamp(appContext, ntpTime)
                    configureSystemNtpSettings(appContext)

                    // Step 3c: Now safely launch Blokada
                    launchBlokadaIfInactive(appContext)
                    return@Thread
                }

                // Step 3d: If network is not yet available, register NetworkCallback to retry as soon as network is UP
                Log.w(TAG, "Immediate SNTP did not return (Wi-Fi may still be associating). Registering NetworkCallback...")
                registerNetworkListener(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "Error in ensureBlokadaVpnSafely", e)
            }
        }.start()
    }

    private fun preventAlwaysOnVpnDeadlock(context: Context) {
        try {
            val alwaysOn = Settings.Secure.getString(context.contentResolver, "always_on_vpn_app")
            if (!alwaysOn.isNullOrEmpty()) {
                Log.i(TAG, "Clearing always_on_vpn_app ('$alwaysOn') to prevent premature VPN deadlock on boot.")
                Settings.Secure.putString(context.contentResolver, "always_on_vpn_app", null)
                Settings.Secure.putInt(context.contentResolver, "always_on_vpn_lockdown", 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not clear always_on_vpn_app: ${e.message}")
        }
    }

    private fun configureSystemNtpSettings(context: Context) {
        try {
            Settings.Global.putString(context.contentResolver, "ntp_server", "216.239.35.0")
            Settings.Global.putInt(context.contentResolver, "auto_time", 1)
            Settings.Global.putInt(context.contentResolver, "auto_time_zone", 1)
            Log.i(TAG, "Configured system ntp_server to 216.239.35.0 (Anycast IP)")
        } catch (e: Exception) {
            Log.w(TAG, "Could not set Global NTP settings: ${e.message}")
        }
    }

    private fun getBestFallbackTime(context: Context): Long {
        val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val saved = prefs.getLong(KEY_LAST_TIMESTAMP, 0L)
        return if (saved > BUILD_TIME_MILLIS) saved else BUILD_TIME_MILLIS
    }

    private fun saveCurrentTimestamp(context: Context, millis: Long) {
        try {
            val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_LAST_TIMESTAMP, millis).apply()
        } catch (_: Exception) {}
    }

    private fun applySystemTime(context: Context, timeMillis: Long) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            alarmManager?.setTime(timeMillis)
            Log.i(TAG, "System time set via AlarmManager to $timeMillis")
        } catch (e: Exception) {
            Log.w(TAG, "AlarmManager.setTime failed (${e.message}). Trying cmd alarm set-time...")
            try {
                Runtime.getRuntime().exec(arrayOf("cmd", "alarm", "set-time", timeMillis.toString())).waitFor()
            } catch (e2: Exception) {
                Log.w(TAG, "cmd alarm set-time failed: ${e2.message}")
            }
        }
    }

    /**
     * Pure Kotlin SNTP Client (RFC 4330).
     * Sends a 48-byte UDP packet directly to numeric Anycast IPs.
     * Uses ZERO DNS resolution, breaking the circular deadlock!
     */
    private fun querySntpDirect(timeoutMs: Int = 2500): Long? {
        val ntpModeClient = 3
        val ntpVersion = 3
        val offset1900To1970 = 2208988800L
        val transmitTimestampOffset = 40

        for (ip in STATIC_NTP_IPS) {
            try {
                DatagramSocket().use { socket ->
                    socket.soTimeout = timeoutMs
                    val address = InetAddress.getByName(ip)
                    val buffer = ByteArray(48)
                    buffer[0] = (ntpModeClient or (ntpVersion shl 3)).toByte()

                    val packet = DatagramPacket(buffer, buffer.size, address, 123)
                    socket.send(packet)

                    val response = DatagramPacket(buffer, buffer.size)
                    socket.receive(response)

                    var seconds = 0L
                    for (i in 0..3) {
                        val b = buffer[transmitTimestampOffset + i].toLong() and 0xFFL
                        seconds = (seconds shl 8) or b
                    }
                    var fraction = 0L
                    for (i in 4..7) {
                        val b = buffer[transmitTimestampOffset + i].toLong() and 0xFFL
                        fraction = (fraction shl 8) or b
                    }

                    val epochSeconds = seconds - offset1900To1970
                    val millis = (fraction * 1000L) shr 32
                    val epochMillis = (epochSeconds * 1000L) + millis

                    if (epochMillis > BUILD_TIME_MILLIS - 86400000L) { // sanity check
                        Log.i(TAG, "SNTP query succeeded from $ip: epochMillis=$epochMillis")
                        return epochMillis
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "SNTP query to $ip failed (${e.message}), trying next...")
            }
        }
        return null
    }

    @Synchronized
    private fun registerNetworkListener(context: Context) {
        if (isListening) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(TAG, "Network is available. Running active SNTP sync...")
                checkClockAndLaunch(context)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    Log.i(TAG, "Network validated. Checking clock for Blokada...")
                    checkClockAndLaunch(context)
                }
            }

            override fun onLost(network: Network) {
                Log.i(TAG, "Network lost.")
            }
        }

        try {
            cm.registerNetworkCallback(request, networkCallback!!)
            isListening = true
            Log.i(TAG, "Registered NetworkCallback for active NTP sync and safe Blokada launch.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register network callback", e)
        }
    }

    private fun checkClockAndLaunch(context: Context) {
        Thread {
            try {
                var attempts = 0
                while (attempts < 20) {
                    if (isSystemTimeSynchronized()) {
                        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                        Log.i(TAG, "System clock successfully synchronized to year $currentYear! Starting Blokada safely.")
                        saveCurrentTimestamp(context, System.currentTimeMillis())
                        launchBlokadaIfInactive(context)
                        unregisterNetworkListener(context)
                        return@Thread
                    }

                    // Attempt direct active SNTP
                    val ntpTime = querySntpDirect(timeoutMs = 1500)
                    if (ntpTime != null && ntpTime > BUILD_TIME_MILLIS) {
                        applySystemTime(context, ntpTime)
                        saveCurrentTimestamp(context, ntpTime)
                        configureSystemNtpSettings(context)
                        Log.i(TAG, "SNTP synchronized time to $ntpTime. Starting Blokada safely.")
                        launchBlokadaIfInactive(context)
                        unregisterNetworkListener(context)
                        return@Thread
                    }

                    Thread.sleep(1000L)
                    attempts++
                }
                Log.w(TAG, "NTP did not sync clock within 20s. Waiting for next network event.")
            } catch (e: Exception) {
                Log.e(TAG, "Error waiting for NTP sync", e)
            }
        }.start()
    }

    @Synchronized
    private fun unregisterNetworkListener(context: Context) {
        if (!isListening) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            networkCallback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        networkCallback = null
        isListening = false
        Log.i(TAG, "Unregistered NetworkCallback after successful Blokada initialization.")
    }

    private fun launchBlokadaIfInactive(context: Context) {
        if (!isSystemTimeSynchronized()) {
            Log.w(TAG, "ABORT: Refusing to start Blokada because system clock is NOT synchronized (< $MIN_VALID_YEAR)!")
            return
        }

        if (isVpnActive(context)) {
            Log.i(TAG, "Blokada VPN is already active. No launch needed.")
            return
        }

        val pm = context.packageManager
        if (pm.getLaunchIntentForPackage(BLOKADA_PKG) == null) {
            Log.w(TAG, "Blokada package $BLOKADA_PKG is not installed on this device.")
            return
        }

        Log.i(TAG, "Starting Blokada AdBlocker safely now that system clock is valid...")
        val launchIntent = pm.getLaunchIntentForPackage(BLOKADA_PKG)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        if (launchIntent != null) {
            context.startActivity(launchIntent)
            Thread.sleep(1500L)
            PhoneAgentService.instance?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }
}
