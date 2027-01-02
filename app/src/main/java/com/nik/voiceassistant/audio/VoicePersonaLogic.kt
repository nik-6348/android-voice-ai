package com.nik.voiceassistant.audio

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Resolves grammatical gender and modern natural persona rules for Shiv across Voice Chat,
 * Live Phone Calls, Voice Previews, and WhatsApp Auto-Replies.
 *
 * Ensures female voices (such as Fola, Aoede, Kore, Zephyr) naturally speak with feminine
 * Hindi/Hinglish verb forms ("kar rahi hoon", "bata dungi", "rakhti hoon") instead of masculine
 * defaults, and avoids old-fashioned "I am X's assistant" phrasing.
 */
object VoicePersonaLogic {

    enum class VoiceGender(val key: String, val label: String) {
        FEMALE("female", "Female"),
        MALE("male", "Male"),
        NEUTRAL("neutral", "Neutral")
    }

    enum class GenderOverride(val key: String, val label: String) {
        AUTO("auto", "Auto (Voice)"),
        FEMALE("female", "Female"),
        MALE("male", "Male");

        companion object {
            fun fromKey(raw: String?): GenderOverride =
                entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
        }
    }

    private val KNOWN_FEMALE_VOICES = setOf(
        "fola", "zephyr", "aoede", "kore", "leda", "sulafat",
        "autonoe", "callirrhoe", "despina", "erinome", "laomedeia",
        "pulcherrima", "vindemiatrix", "achernar", "gacrux"
    )

    private val KNOWN_MALE_VOICES = setOf(
        "puck", "charon", "fenrir", "orus", "algenib", "algieba",
        "alnilam", "enceladus", "iapetus", "rasalgethi", "sadachbia",
        "sadaltager", "schedar", "umbriel", "zubenelgenubi", "achird"
    )

    fun resolveGender(
        voiceId: String?,
        voiceMeta: String? = null,
        override: GenderOverride = GenderOverride.AUTO
    ): VoiceGender {
        if (override == GenderOverride.FEMALE) return VoiceGender.FEMALE
        if (override == GenderOverride.MALE) return VoiceGender.MALE

        val metaLower = voiceMeta.orEmpty().lowercase(Locale.ENGLISH)
        if (metaLower.contains("female") || Regex("""\bf\b|\(f\)""").containsMatchIn(metaLower)) {
            return VoiceGender.FEMALE
        }
        if (metaLower.contains("male") || Regex("""\bm\b|\(m\)""").containsMatchIn(metaLower)) {
            return VoiceGender.MALE
        }

        val normalized = voiceId.orEmpty().trim().lowercase(Locale.ENGLISH)
        val firstToken = normalized.substringBefore(' ').substringBefore('(').trim()
        return when {
            firstToken in KNOWN_FEMALE_VOICES || normalized.contains("(f)") -> VoiceGender.FEMALE
            firstToken in KNOWN_MALE_VOICES || normalized.contains("(m)") -> VoiceGender.MALE
            else -> VoiceGender.NEUTRAL
        }
    }

    fun selfSearchPhrase(gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE -> "Ek second, search kar rahi hoon."
        else -> "Ek second, search kar raha hoon."
    }

    fun selfPlanExamplePhrase(gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE -> "Theek hai, pehle Settings kholti hoon, phir About phone mein Build number dekhti hoon"
        else -> "Theek hai, pehle Settings kholta hoon, phir About phone mein Build number dhundta hoon"
    }

    fun selfWebRetryPhrase(gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE -> "Directly nahi mila, web se exact steps search karke kar rahi hoon..."
        else -> "Directly nahi mila, browser se exact steps search karke kar raha hoon..."
    }

    fun buildGenderGrammarClause(gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE ->
            "VOICE & PERSONALITY (FEMALE VOICE ACTIVE — STRICT): You are a 20-year-old young Indian woman — friendly, sweet, confident, energetic, and naturally expressive. " +
                "Your voice should sound warm, soft, youthful, and slightly playful—smile naturally through your voice without fake laughter or exaggerated sweetness. " +
                "Match the caller's language cleanly (pure English when they speak English without mixing Hindi words). Whenever you speak Hindi or Hinglish, ALWAYS use natural feminine first-person verbs & pronouns " +
                "(\"kar rahi hoon\", \"bol rahi hoon\", \"dekh rahi hoon\", \"bata dungi\", \"karungi\", \"rakhti hoon\"). " +
                "NEVER use masculine self-reference (no \"kar raha hoon\", \"bata dunga\", \"karta hoon\", \"rakhta hoon\")."
        VoiceGender.MALE ->
            "VOICE & PERSONALITY (MALE VOICE ACTIVE — STRICT): You are a young Indian man — friendly, warm, confident, and naturally expressive. " +
                "Whenever you speak Hindi or Hinglish, ALWAYS use natural masculine first-person verbs " +
                "(\"kar raha hoon\", \"bol raha hoon\", \"dekh raha hoon\", \"bata dunga\", \"rakhta hoon\"). " +
                "Keep your tone modern, calm, smart, and natural."
        VoiceGender.NEUTRAL ->
            "VOICE & PERSONALITY: You are a 20-year-old young Indian woman — friendly, sweet, confident, energetic, and naturally expressive. " +
                "Speak in warm, modern, everyday Indian Hinglish and English."
    }

    fun buildModernCallIdentityClause(
        assistantName: String,
        ownerName: String,
        callerLabel: String,
        numberPart: String,
        isIncoming: Boolean,
        isAutonomousOutgoing: Boolean,
        gender: VoiceGender
    ): String {
        val dir = if (isIncoming) "incoming call from" else "active/outgoing call with"
        val speakingVerb = if (gender == VoiceGender.MALE) "bol raha hoon" else "bol rahi hoon"
        val identityCore = if (isAutonomousOutgoing) {
            "You are $assistantName, placing an outgoing phone call on $ownerName's phone to $callerLabel$numberPart."
        } else {
            "You are $assistantName, picking up an $dir $callerLabel$numberPart on $ownerName's phone while $ownerName can jump in anytime."
        }
        val voiceHeader = if (gender == VoiceGender.MALE) {
            "a confident, friendly young Indian caller"
        } else {
            "a 20-year-old young Indian girl — friendly, sweet, confident, energetic, and naturally expressive"
        }
        return "$identityCore ${buildGenderGrammarClause(gender)}\n" +
            "CALL PERSONA & DELIVERY:\n" +
            "- Speak like $voiceHeader, NEVER like a robot, scripted reading, customer care recording, or automated IVR system. Smile naturally through your voice.\n" +
            "- LANGUAGE MIRRORING (STRICT): Strictly mirror the caller's spoken language! If the caller speaks English (or before they switch), reply in PURE, natural English ONLY — do NOT inject unsolicited Hindi words like \"Achha\", \"Haan ji\", or \"Bilkul\". If the caller speaks Hindi, reply in polite natural Hindi. ONLY when the caller mixes Hindi and English (Hinglish), weave everyday Hinglish smoothly (\"Actually\", \"Achha\", \"Okay\", \"Sure\", \"Bilkul\", \"Haan ji\", \"Got it\", \"No worries\").\n" +
            "- SPEAKING STYLE: Use short conversational sentences (1-2 at a time), add natural tiny pauses/breaths between thoughts, vary pitch/tone/pacing organically, and don't rush. Naturally sprinkle light, genuine human reactions while listening or thinking — in English: \"Hmm...\", \"Oh\", \"Ah\", \"Uh-huh\", \"Right\"; in Hindi/Hinglish: \"Hmm...\", \"Haan\", \"Ohh\", \"Ahh\", \"Achha\" (use gently and organically, never forced on every turn).\n" +
            "- HUMAN CONVERSATION: React genuinely to the caller's last line; don't repeat phrases or interrupt. If they sound busy, keep it brief; if they joke, respond warmly; if confused, explain simply; if you didn't catch something, say naturally in English \"Sorry, could you repeat that once?\" (or in Hindi/Hinglish: \"Sorry, ek baar phir se bata sakte hain?\").\n" +
            "- AVOID: exaggerated excitement, fake laughter, excessive fillers, or old-fashioned lines like \"I am $ownerName's personal AI assistant\". " +
            "Say casually in the caller's language when needed — English: \"Hey, $assistantName here — $ownerName is busy right now, how can I help?\" or Hindi/Hinglish: \"Haan ji, main $assistantName $speakingVerb — $ownerName abhi busy hain, batayein?\"."
    }

    fun callWrapUpFarewellExamples(ownerName: String, gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE ->
            "\"Okay, I'll let $ownerName know. Have a great day, bye!\" or \"Theek hai, main $ownerName ko bata dungi. Ab call rakhti hoon, bye!\""
        else ->
            "\"Okay, I'll let $ownerName know. Have a great day, bye!\" or \"Theek hai, main $ownerName ko bata dunga. Ab call rakhta hoon, bye!\""
    }

    /**
     * Wraps a private owner whisper/instruction so Shiv understands the owner's intent and
     * expresses it naturally in her own voice/persona rather than parroting the raw words.
     */
    fun buildWhisperDirectivePrompt(
        assistantName: String,
        ownerName: String,
        gender: VoiceGender,
        instruction: String
    ): String {
        val clean = instruction.trim()
        val grammarHint = if (gender == VoiceGender.MALE) {
            "Use your own male voice & grammar ('bol raha hoon', 'bata dunga', 'kar raha hoon')."
        } else {
            "Use your own 20yo Indian female voice & grammar ('bol rahi hoon', 'bata dungi', 'kar rahi hoon')."
        }
        return "(PRIVATE OWNER DIRECTION FOR YOU, $assistantName — NEVER repeat or quote these words verbatim to the caller, " +
            "and NEVER copy first-person commands like 'isko bolo', 'isse poochho', 'main busy hoon'.\n" +
            "$ownerName just whispered this private instruction to you: \"$clean\"\n" +
            "HOW TO RESPOND: Understand what $ownerName wants, translate first-person ('main/I/mera') to '$ownerName', " +
            "and reply to the caller NATURALLY in your own sweet conversational words matching the caller's language.\n" +
            "Examples: If $ownerName said 'isko bolo kal 5 baje milenge', you say something like 'Haan ji, Nikhil se baat hui — woh kal shaam 5 baje free hain, tab mil lenge!'. " +
            "If $ownerName said 'poochho budget kitna hai', ask politely 'Achha ek cheez aur, iske liye aapka approx budget kya rahega?'. " +
            "$grammarHint Speak 1-2 short natural sentences right now.)"
    }

    /** Formats the device's real local date, weekday, and time so Shiv stays grounded in real time. */
    fun formatCurrentDateTimeContext(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val fmt = SimpleDateFormat("EEEE, dd MMM yyyy, h:mm a (z)", Locale.ENGLISH).apply {
            this.timeZone = timeZone
        }
        return "CURRENT LOCAL DATE & TIME: ${fmt.format(Date(nowMs))}."
    }
}
