package com.nik.voiceassistant.service

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Singleton manager to track and manage recent running applications on Android TV.
 */
object TvRecentAppsManager {
    private const val TAG = "TvRecentAppsManager"

    // Set of ignored system packages
    private val IGNORED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.droidlogic.overlay",
        "com.nik.voiceassistant",
        "com.android.tv.settings",
        "com.android.settings",
        "com.rjil.jiostbsetting",
        "com.google.android.apps.mediashell",
        "org.blokada.origin.alarm"
    )

    private val recentPackageStack = LinkedHashSet<String>()

    fun recordAppOpened(packageName: String) {
        if (packageName.isBlank()) return
        if (IGNORED_PACKAGES.contains(packageName)) return
        if (packageName.startsWith("com.android.internal")) return

        synchronized(recentPackageStack) {
            recentPackageStack.remove(packageName)
            recentPackageStack.add(packageName) // Newest at the end
            while (recentPackageStack.size > 25) {
                val oldest = recentPackageStack.first()
                recentPackageStack.remove(oldest)
            }
        }
        Log.d(TAG, "Recorded active app: $packageName (stack size: ${recentPackageStack.size})")
    }

    fun getRecentPackages(context: Context): List<String> {
        val result = mutableListOf<String>()
        val pm = context.packageManager

        // 1. Gather from in-memory tracking stack (most recent first)
        synchronized(recentPackageStack) {
            for (pkg in recentPackageStack.reversed()) {
                if (!result.contains(pkg) && pm.getLaunchIntentForPackage(pkg) != null) {
                    result.add(pkg)
                }
            }
        }

        // 2. Augment from UsageStatsManager (last 24 hours)
        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            if (usm != null) {
                val now = System.currentTimeMillis()
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, now - 1000L * 60 * 60 * 24, now)
                val sorted = stats.filter {
                    it.lastTimeUsed > 0 &&
                    !IGNORED_PACKAGES.contains(it.packageName) &&
                    it.packageName != context.packageName &&
                    !it.packageName.startsWith("com.android.systemui") &&
                    !it.packageName.startsWith("com.droidlogic.overlay") &&
                    pm.getLaunchIntentForPackage(it.packageName) != null
                }.sortedByDescending { it.lastTimeUsed }

                for (s in sorted) {
                    if (!result.contains(s.packageName)) {
                        result.add(s.packageName)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error querying UsageStats: ${e.message}")
        }

        // 3. Augment from running app processes
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val running = am?.runningAppProcesses
            if (running != null) {
                for (proc in running) {
                    for (pkg in proc.pkgList) {
                        if (!result.contains(pkg) && !IGNORED_PACKAGES.contains(pkg) && pm.getLaunchIntentForPackage(pkg) != null) {
                            result.add(pkg)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error querying RunningAppProcesses: ${e.message}")
        }

        return result
    }

    fun removeRecentApp(context: Context, packageName: String) {
        synchronized(recentPackageStack) {
            recentPackageStack.remove(packageName)
        }
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.killBackgroundProcesses(packageName)
            Log.i(TAG, "Killed background process for: $packageName")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to kill background process for $packageName: ${e.message}")
        }
    }

    fun clearAll(context: Context) {
        val pkgs = synchronized(recentPackageStack) {
            val list = recentPackageStack.toList()
            recentPackageStack.clear()
            list
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        for (pkg in pkgs) {
            try {
                am.killBackgroundProcesses(pkg)
            } catch (_: Exception) {}
        }
        Log.i(TAG, "Cleared all recent apps (${pkgs.size} apps)")
    }
}
