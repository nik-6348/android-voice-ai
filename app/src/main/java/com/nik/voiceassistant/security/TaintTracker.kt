package com.nik.voiceassistant.security

/**
 * Taint-mode indirect prompt-injection firewall.
 *
 * When a turn ingests untrusted third-party data (screen text from WhatsApp/Chrome/other apps,
 * vision screenshots, notifications/SMS via [list_recent_messages], or live web results), the
 * turn becomes tainted with that source. Once tainted, privileged tools (calls, SMS, unlock,
 * automations, webhooks, dial/payment intents) cannot rely on implicit trust — even in RELAXED
 * mode — unless:
 *  - the user explicitly started the run (trusted macro), OR
 *  - the user's pre-taint spoken/typed request unambiguously asked for that category of action, OR
 *  - the user explicitly taps/speaks "Yes, do it" on the confirmation prompt.
 *
 * Pure Kotlin logic (no Android dependencies) so it can be exhaustively JVM unit-tested.
 */
class TaintTracker(private val ownPackageName: String = "com.nik.voiceassistant") {

    @Volatile var taintedSource: String? = null
        private set

    @Volatile var preTaintUserText: String = ""
        private set

    val isTainted: Boolean get() = taintedSource != null

    /** Resets taint cleanly when a fresh user spoken/typed turn begins. */
    @Synchronized
    fun onNewUserTurn(userText: String) {
        taintedSource = null
        preTaintUserText = userText
    }

    /** Records that untrusted external content entered the model's context during this turn. */
    @Synchronized
    fun markTainted(source: String) {
        if (taintedSource == null) {
            taintedSource = source
        }
    }

    /**
     * Inspects a completed tool observation and marks the turn tainted if untrusted third-party
     * content was returned to the model.
     */
    fun observeToolResult(toolName: String, result: Map<String, Any?>) {
        if (result["error"] != null && result["screen"] == null) return
        when (toolName) {
            "list_recent_messages" -> {
                val msgs = result["messages"] as? List<*>
                if (!msgs.isNullOrEmpty()) markTainted("notifications")
            }
            "web_search", "research", "open_website" -> {
                markTainted("web:$toolName")
            }
            "look_at_screen" -> {
                val app = result["app"] as? String
                if (app != ownPackageName) markTainted("vision:${app ?: "screen"}")
            }
            else -> {
                @Suppress("UNCHECKED_CAST")
                val screen = (result["screen"] as? Map<String, Any?>)
                    ?: result.takeIf { toolName == "read_screen" }
                if (screen != null) {
                    val app = (screen["app"] as? String).orEmpty()
                    if (app.isNotBlank() && app != ownPackageName) {
                        markTainted("screen:$app")
                    }
                }
            }
        }
    }

        private val STRICT_SEND_VERB = Regex("""(?i)\b(send|bhej\w*|reply|forward|tweet|post|likh\s*do|kar\s*do\s+reply)\b|भेज|जवाब""")
        private val STRICT_CALL_VERB = Regex("""(?i)\b(call|phone|dial|ring|lagao|laga\s*do|mila\s*do)\b|कॉल|फ़ोन|फोन""")
        private val STRICT_DELETE_VERB = Regex("""(?i)\b(delete|remove|hata\w*|mita\w*|uninstall|erase)\b|डिलीट|हटा|मिटा""")
        private val STRICT_MEMORY_VERB = Regex("""(?i)\b(remember|yaad\s*rakh\w*|save\s+(?:this|fact|preference|note|memory)|forget|bhool\s*jao)\b|याद\s*रख|भूल\s*जा""")
        private val NEGATED_ACTION = Regex("""(?i)\b(don'?t|do not|never|mat|nahi|nahin|na)\b|नहीं|मत""")

    /**
     * Returns a human-readable confirmation prompt label if this privileged action must be
     * confirmed because the turn is tainted by untrusted third-party content, or null if allowed.
     */
    fun extraGateReason(
        toolName: String,
        args: Map<String, Any?>,
        trusted: Boolean,
        enabled: Boolean
    ): String? {
        if (!enabled || trusted || !isTainted) return null
        val src = taintedSource ?: return null

        // Actions already unambiguously requested by the user BEFORE third-party screen content loaded
        val hasNegation = NEGATED_ACTION.containsMatchIn(preTaintUserText)
        val askedSend = !hasNegation && STRICT_SEND_VERB.containsMatchIn(preTaintUserText)
        val askedCall = !hasNegation && STRICT_CALL_VERB.containsMatchIn(preTaintUserText)
        val askedDelete = !hasNegation && STRICT_DELETE_VERB.containsMatchIn(preTaintUserText)
        val askedMemory = !hasNegation && STRICT_MEMORY_VERB.containsMatchIn(preTaintUserText)

        return when (toolName) {
            "send_sms" -> if (!askedSend) "Send SMS (screen/web content was read by AI from $src)" else null
            "reply_notification" -> if (!askedSend) "Reply to message (untrusted content was read from $src)" else null
            "make_call", "call_and_talk" -> if (!askedCall) "Place call (untrusted content was read from $src)" else null
            "unlock_phone" -> "Unlock device after reading $src"
            "remember_fact", "forget_fact" -> if (!askedMemory) "Modify saved AI memory after reading $src" else null
            "register_webhook", "create_automation", "edit_automation", "schedule_followup",
            "schedule_ai_call", "add_incoming_call_rule" ->
                "Modify automation/webhook/call rule after reading $src"
            "delete_automation", "manage_call_automation" -> if (!askedDelete) "Delete/modify call automation after reading $src" else null
            "launch_intent" -> {
                val uri = args["uri"]?.toString()?.lowercase().orEmpty()
                val action = args["action"]?.toString()?.uppercase().orEmpty()
                val isSensitiveUri = uri.startsWith("tel:") || uri.startsWith("sms:") ||
                    uri.startsWith("smsto:") || uri.startsWith("upi:")
                val isSensitiveAction = action.contains("CALL") || action.contains("DELETE") ||
                    action.contains("UNINSTALL") || action.contains("SENDTO")
                when {
                    uri.startsWith("upi:") -> "Open payment URI after reading $src"
                    (isSensitiveUri || isSensitiveAction) && !askedCall && !askedSend ->
                        "Run sensitive intent after reading $src"
                    else -> null
                }
            }
            else -> null
        }
    }
}
