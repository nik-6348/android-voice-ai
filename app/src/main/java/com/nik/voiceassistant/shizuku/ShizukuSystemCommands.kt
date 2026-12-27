package com.nik.voiceassistant.shizuku

import kotlin.math.roundToInt

/**
 * Pure Kotlin validation and command builders for Shizuku UID-2000 system controls and input
 * injection. Never executes strings through `sh -c`; produces explicit argv arrays for
 * ProcessBuilder and validates all coordinates/strings before execution.
 */
object ShizukuSystemCommands {

    private const val MAX_COORD = 10_000
    private const val MAX_INPUT_TEXT_LEN = 200

    fun brightnessLevelFromPercent(percent: Int): Int {
        val clamped = percent.coerceIn(0, 100)
        return ((clamped / 100.0) * 245.0 + 10.0).roundToInt().coerceIn(10, 255)
    }

    /**
     * Returns an explicit argv list for `svc` / `cmd` / `settings` to toggle system state,
     * along with an optional fallback command if the primary CLI fails on some OEM ROMs.
     */
    fun buildToggleCommands(feature: String?, enabled: Boolean): Pair<List<String>, List<String>?>? {
        return when (feature?.trim()?.lowercase()) {
            "wifi" -> listOf("svc", "wifi", if (enabled) "enable" else "disable") to null
            "bluetooth" -> listOf("cmd", "bluetooth_manager", if (enabled) "enable" else "disable") to
                listOf("svc", "bluetooth", if (enabled) "enable" else "disable")
            "mobile_data" -> listOf("svc", "data", if (enabled) "enable" else "disable") to null
            "dark_mode" -> listOf("cmd", "uimode", "night", if (enabled) "yes" else "no") to null
            "dnd" -> listOf("cmd", "notification", "set_dnd", if (enabled) "priority" else "off") to
                listOf("settings", "put", "global", "zen_mode", if (enabled) "1" else "0")
            "battery_saver" -> listOf("cmd", "power", "set-mode", if (enabled) "1" else "0") to
                listOf("settings", "put", "global", "low_power", if (enabled) "1" else "0")
            "location" -> listOf("cmd", "location", "set-location-enabled", if (enabled) "true" else "false") to
                listOf("settings", "put", "secure", "location_mode", if (enabled) "3" else "0")
            "statusbar" -> listOf("cmd", "statusbar", if (enabled) "expand-notifications" else "collapse") to null
            else -> null
        }
    }

    /**
     * Validates and constructs safe argv arrays for `input tap/swipe/text`.
     * Rejects negative/out-of-bounds coordinates and control/non-ASCII characters.
     */
    fun buildInputCommand(
        action: String?,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        text: String?
    ): List<String>? {
        return when (action?.trim()?.lowercase()) {
            "tap" -> {
                if (x1 !in 0..MAX_COORD || y1 !in 0..MAX_COORD) return null
                listOf("input", "tap", x1.toString(), y1.toString())
            }
            "long_press" -> {
                if (x1 !in 0..MAX_COORD || y1 !in 0..MAX_COORD) return null
                listOf("input", "swipe", x1.toString(), y1.toString(), x1.toString(), y1.toString(), "650")
            }
            "swipe" -> {
                if (x1 !in 0..MAX_COORD || y1 !in 0..MAX_COORD || x2 !in 0..MAX_COORD || y2 !in 0..MAX_COORD) return null
                listOf("input", "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), "280")
            }
            "text" -> {
                val raw = text ?: return null
                if (raw.isEmpty() || raw.length > MAX_INPUT_TEXT_LEN) return null
                // Printable ASCII only (no control chars, newlines, or non-ASCII that `input text` mangles)
                if (raw.any { it.code !in 0x20..0x7E }) return null
                // Android's `input text` uses `%s` as space delimiter when invoked via exec argv
                val encoded = raw.replace("%", "\\%").replace(" ", "%s")
                listOf("input", "text", encoded)
            }
            else -> null
        }
    }
}
