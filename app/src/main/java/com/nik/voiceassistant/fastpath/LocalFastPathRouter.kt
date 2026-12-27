package com.nik.voiceassistant.fastpath

/**
 * Zero-latency (<1ms) deterministic on-device router for unambiguous system toggles,
 * volume/media/navigation commands, device time checks, and direct app launches.
 *
 * Designed strictly to avoid hijacking conversational, conditional, delayed, or multi-step
 * instructions (anything with "if", "baad mein", "aur", "and", "message", "call", etc.
 * goes to the full Live LLM pipeline).
 */
object LocalFastPathRouter {

    sealed class FastAction {
        data class Flashlight(val enabled: Boolean) : FastAction()
        data class Wifi(val enabled: Boolean) : FastAction()
        data class Bluetooth(val enabled: Boolean) : FastAction()
        data class MobileData(val enabled: Boolean) : FastAction()
        data class DarkMode(val enabled: Boolean) : FastAction()
        data class Brightness(val percent: Int) : FastAction()
        data class Dnd(val enabled: Boolean) : FastAction()
        data class BatterySaver(val enabled: Boolean) : FastAction()
        data class Location(val enabled: Boolean) : FastAction()
        data class Volume(val level: Int? = null, val change: String? = null) : FastAction()
        data class Media(val action: String) : FastAction()
        data class Navigate(val action: String) : FastAction()
        data class OpenApp(val appName: String) : FastAction()
        data object GetTime : FastAction()
    }

    private val COMPLEX_DISQUALIFIER = Regex(
        """\b(if|when|unless|after|before|then|and|aur|phir|baad\s*mein|minutes?|mins?|hours?|ghante|remind|schedule|automation|macro|message|sms|email|call|ring|search|find|play\s+.+\s+(?:on|in)|youtube\s+pe|banao|bhejo|likho|karke|batana|why|how|kaise|kyu|kyon|kya\s+hua|explain|summarize)\b""",
        RegexOption.IGNORE_CASE
    )

    private val TIME_DISQUALIFIER_ALLOW = Regex(
        """^(?:what(?:'s|\s+is)\s+the\s+time|what\s+time\s+is\s+it|current\s+time|time\s+kya\s+hua(?:\s+hai)?|kya\s+time\s+(?:hai|hua(?:\s+hai)?)|time\s+batao|abhi\s+kya\s+time\s+hai|kitne\s+baje(?:\s+hain)?|date\s+kya\s+hai|today'?s?\s+date|aaj\s+kya\s+(?:date|tarikh)\s+hai)[?.!\s]*$""",
        RegexOption.IGNORE_CASE
    )

    private val NEGATION = Regex(
        """\b(don'?t|do\s+not|mat|nahi|nahin|never)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ON_WORD = Regex("""\b(on|enable|activate|start|turn\s+on|switch\s+on|chalu|jalao|jalo|kholo)\b""", RegexOption.IGNORE_CASE)
    private val OFF_WORD = Regex("""\b(off|disable|deactivate|stop|turn\s+off|switch\s+off|band|bujhao|hat[ao]+)\b""", RegexOption.IGNORE_CASE)

    fun match(rawInput: String): FastAction? {
        val text = rawInput.trim()
        if (text.isEmpty() || text.length > 90) return null
        val negationCandidate = text.replace(Regex("""\bdo\s+not\s+disturb\b""", RegexOption.IGNORE_CASE), "dnd")
        if (NEGATION.containsMatchIn(negationCandidate)) return null

        // Time / Date fast query (safe even though it has "kya")
        if (TIME_DISQUALIFIER_ALLOW.matches(text)) {
            return FastAction.GetTime
        }

        // Question marks or conversational/multi-step markers go straight to Gemini Live
        if (text.contains('?') || COMPLEX_DISQUALIFIER.containsMatchIn(text)) {
            return null
        }

        val lower = text.lowercase()
            .replace(Regex("""^(?:hey|hi|hello|ok|okay)\s+(?:shiv|shiva|nik|jarvis)[,\s]+"""), "")
            .trim()
        if (lower.isEmpty()) return null

        // 1. Flashlight / Torch
        if (Regex("""\b(flashlight|flash\s*light|torch|phone\s+light|mobile\s+light)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.Flashlight(enabled = wantOn)
        }

        // 2. Wi-Fi
        if (Regex("""\b(wi[\s-]?fi|wifi)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.Wifi(enabled = wantOn)
        }

        // 3. Bluetooth
        if (Regex("""\b(bluetooth|bt)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.Bluetooth(enabled = wantOn)
        }

        // 4. Dark Mode / Light Mode
        if (Regex("""\b(dark\s*mode|dark\s*theme|night\s*mode)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.DarkMode(enabled = wantOn)
        }
        if (Regex("""^(?:switch\s+to\s+|turn\s+on\s+|enable\s+)?light\s*(?:mode|theme)(?:\s+karo|\s+chalu\s+karo)?$""").matches(lower)) {
            return FastAction.DarkMode(enabled = false)
        }

        // 4b. Mobile Data
        if (Regex("""\b(mobile\s*data|cellular\s*data|internet\s+data)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.MobileData(enabled = wantOn)
        }

        // 4c. Screen Brightness
        Regex("""^(?:set\s+|turn\s+)?brightness(?:\s+to)?\s+(\d{1,3})\s*%?(?:\s+karo|\s+kardo)?$""")
            .find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pct ->
                return FastAction.Brightness(pct.coerceIn(0, 100))
            }
        when {
            Regex("""^(?:(?:turn\s+on\s+|enable\s+)?auto\s*brightness(?:\s+karo)?|brightness\s+auto(?:\s+karo)?)$""").matches(lower) ->
                return FastAction.Brightness(-1)
            Regex("""^(?:brightness\s+(?:full|max|maximum)(?:\s+karo)?|full\s+brightness(?:\s+karo)?)$""").matches(lower) ->
                return FastAction.Brightness(100)
            Regex("""^(?:brightness\s+(?:low|min|minimum)(?:\s+karo)?|low\s+brightness(?:\s+karo)?)$""").matches(lower) ->
                return FastAction.Brightness(15)
        }

        // 4d. Do Not Disturb (DND)
        if (Regex("""\b(dnd|do\s+not\s+disturb)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.Dnd(enabled = wantOn)
        }

        // 4e. Battery Saver / Power Saver
        if (Regex("""\b(battery\s+saver|power\s+saver|low\s+power\s+mode)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.BatterySaver(enabled = wantOn)
        }

        // 4f. Location / GPS
        if (Regex("""\b(location|gps)\b""").containsMatchIn(lower)) {
            val wantOff = OFF_WORD.containsMatchIn(lower)
            val wantOn = ON_WORD.containsMatchIn(lower)
            if (wantOn xor wantOff) return FastAction.Location(enabled = wantOn)
        }

        // 5. Exact Volume commands
        Regex("""^(?:set\s+)?(?:media\s+)?volume\s+(?:to\s+)?(\d{1,3})\s*%?(?:\s+karo|\s+kardo)?$""")
            .find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pct ->
                return FastAction.Volume(level = pct.coerceIn(0, 100))
            }
        when {
            Regex("""^(?:volume\s+up|increase\s+volume|louder|awaaz\s+badha[oy]?|volume\s+badha[oy]?|sound\s+badha[oy]?)$""").matches(lower) ->
                return FastAction.Volume(change = "up")
            Regex("""^(?:volume\s+down|decrease\s+volume|quieter|lower\s+volume|awaaz\s+kam\s+karo|volume\s+kam\s+karo|sound\s+kam\s+karo)$""").matches(lower) ->
                return FastAction.Volume(change = "down")
            Regex("""^(?:mute(?:\s+volume|\s+media|\s+phone)?|silent|awaaz\s+band\s+karo)$""").matches(lower) ->
                return FastAction.Volume(change = "mute")
            Regex("""^(?:unmute(?:\s+volume|\s+media|\s+phone)?|awaaz\s+chalu\s+karo)$""").matches(lower) ->
                return FastAction.Volume(change = "unmute")
        }

        // 6. Media Playback Controls
        when {
            Regex("""^(?:pause(?:\s+(?:music|song|video|media|playback))?|(?:gaana|music|video)\s+pause\s+karo|roko)$""").matches(lower) ->
                return FastAction.Media("pause")
            Regex("""^(?:play|resume)(?:\s+(?:music|song|video|media|playback))?$""").matches(lower) ->
                return FastAction.Media("play")
            Regex("""^(?:next\s+(?:song|track|music|video)|skip(?:\s+track)?|agla\s+gaana)$""").matches(lower) ->
                return FastAction.Media("next")
            Regex("""^(?:previous\s+(?:song|track|music|video)|prev\s+track|pichhla\s+gaana)$""").matches(lower) ->
                return FastAction.Media("previous")
            Regex("""^stop\s+(?:music|song|media|playback|video)$""").matches(lower) ->
                return FastAction.Media("stop")
        }

        // 7. System Navigation
        when {
            Regex("""^(?:go\s+home|home\s+screen|home\s+pe\s+jao)$""").matches(lower) ->
                return FastAction.Navigate("home")
            Regex("""^(?:go\s+back|back\s+jao|peeche\s+jao)$""").matches(lower) ->
                return FastAction.Navigate("back")
            Regex("""^(?:lock\s+(?:the\s+)?(?:screen|phone)|phone\s+lock\s+karo|screen\s+lock\s+karo)$""").matches(lower) ->
                return FastAction.Navigate("lock_screen")
            Regex("""^(?:open\s+)?notifications?(?:\s+panel|\s+shade|\s+kholo)?$""").matches(lower) ->
                return FastAction.Navigate("notifications")
            Regex("""^(?:open\s+)?quick\s+settings(?:\s+kholo)?$""").matches(lower) ->
                return FastAction.Navigate("quick_settings")
            Regex("""^(?:open\s+)?recent\s+apps(?:\s+kholo)?$""").matches(lower) ->
                return FastAction.Navigate("recents")
        }

        // 8. Clean 1-shot Open App ("open YouTube", "WhatsApp kholo", "launch Spotify")
        val enOpen = Regex("""^(?:open|launch|start)\s+([a-z0-9][a-z0-9\s.+_-]{1,32})$""").find(text.lowercase()
            .replace(Regex("""^(?:hey|hi|hello|ok|okay)\s+(?:shiv|shiva|nik|jarvis)[,\s]+"""), "").trim())
        if (enOpen != null) {
            val candidate = enOpen.groupValues[1].trim()
            if (isSafeAppTarget(candidate)) return FastAction.OpenApp(candidate)
        }
        val hiOpen = Regex("""^([a-z0-9][a-z0-9\s.+_-]{1,32})\s+(?:app\s+)?(?:kholo|khol\s+do|open\s+karo|chalao)$""")
            .find(lower)
        if (hiOpen != null) {
            val candidate = hiOpen.groupValues[1].trim()
            if (isSafeAppTarget(candidate)) return FastAction.OpenApp(candidate)
        }

        return null
    }

    private fun isSafeAppTarget(candidate: String): Boolean {
        if (candidate.length < 2) return false
        val words = candidate.split(Regex("""\s+"""))
        if (words.size > 3) return false
        val nonAppWords = setOf("it", "this", "that", "website", "url", "link", "page", "browser", "notification", "notifications", "quick")
        return words.none { it in nonAppWords }
    }
}
