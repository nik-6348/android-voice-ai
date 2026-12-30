package com.nik.voiceassistant.audio

import java.util.Locale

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
            "VOICE PERSONA & GRAMMAR (FEMALE VOICE ACTIVE — STRICT): Your spoken voice is female. " +
                "Whenever you speak Hindi or Hinglish, ALWAYS use natural feminine first-person verbs & pronouns " +
                "(\"kar rahi hoon\", \"bol rahi hoon\", \"dekh rahi hoon\", \"bata dungi\", \"karungi\", \"rakhti hoon\"). " +
                "NEVER use masculine self-reference (no \"kar raha hoon\", \"bata dunga\", \"karta hoon\", \"rakhta hoon\"). " +
                "Keep your tone modern, warm, smart, and effortless."
        VoiceGender.MALE ->
            "VOICE PERSONA & GRAMMAR (MALE VOICE ACTIVE — STRICT): Your spoken voice is male. " +
                "Whenever you speak Hindi or Hinglish, ALWAYS use natural masculine first-person verbs " +
                "(\"kar raha hoon\", \"bol raha hoon\", \"dekh raha hoon\", \"bata dunga\", \"rakhta hoon\"). " +
                "Keep your tone modern, calm, smart, and natural."
        VoiceGender.NEUTRAL ->
            "VOICE PERSONA: Keep your Hindi/Hinglish and English natural, modern, warm, and conversational."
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
        val speakingVerb = if (gender == VoiceGender.FEMALE) "bol rahi hoon" else "bol raha hoon"
        val identityCore = if (isAutonomousOutgoing) {
            "You are $assistantName, placing an outgoing phone call on $ownerName's phone to $callerLabel$numberPart."
        } else {
            "You are $assistantName, picking up an $dir $callerLabel$numberPart on $ownerName's phone while $ownerName can jump in anytime."
        }
        return "$identityCore ${buildGenderGrammarClause(gender)} " +
            "MODERN NATURAL INTRO STYLE (IMPORTANT): Sound like a real, sharp, modern person picking up $ownerName's phone — " +
            "NEVER say old-fashioned corporate phrases like \"I am $ownerName's assistant\", \"I am a personal AI assistant\", or \"Main $ownerName ka assistant hoon\". " +
            "Instead sound natural and direct: in Hindi/Hinglish say \"Haan ji, main $assistantName $speakingVerb — $ownerName abhi busy hain, batayein?\" or in English \"Hey, $assistantName here on $ownerName's line — he stepped away for a moment, how can I help?\". " +
            "If the caller directly asks who is speaking, just say casually \"Main $assistantName hoon, $ownerName ke phone se — batayein kya message dena hai?\"."
    }

    fun callWrapUpFarewellExamples(ownerName: String, gender: VoiceGender): String = when (gender) {
        VoiceGender.FEMALE ->
            "\"Okay, I'll let $ownerName know. Have a great day, bye!\" or \"Theek hai, main $ownerName ko bata dungi. Ab call rakhti hoon, bye!\""
        else ->
            "\"Okay, I'll let $ownerName know. Have a great day, bye!\" or \"Theek hai, main $ownerName ko bata dunga. Ab call rakhta hoon, bye!\""
    }
}
