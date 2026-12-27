package com.nik.voiceassistant.data.memory

import android.content.Context
import com.nik.voiceassistant.security.EncryptedFileVault
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class MemoryFact(
    val id: String = UUID.randomUUID().toString(),
    val key: String,
    val value: String,
    val category: String = "general",
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Pure Kotlin logic for long-term memory normalization, secret rejection, upserting,
 * relevance search, and prompt formatting (no Android dependencies -> JVM unit-tested).
 */
object MemoryLogic {

    const val MAX_FACTS = 80
    private const val MAX_KEY_LEN = 80
    private const val MAX_VAL_LEN = 300
    private const val MAX_CAT_LEN = 32

    private val SENSITIVE_SECRET = Regex(
        """(?i)\b(otp|one[\s-]?time[\s-]?password|cvv|mpin|upi\s+pin|atm\s+pin|passcode|password|api[\s_-]?key|secret[\s_-]?key|private[\s_-]?key|seed\s+phrase|recovery\s+phrase|bearer\s+token)\b|\bsk-[a-zA-Z0-9_-]{12,}|\bAIza[0-9A-Za-z_-]{20,}|(?<![\d])(?:\d[ -]?){12,18}\d(?![\d])"""
    )

    fun containsSensitiveSecret(key: String, value: String): Boolean {
        val combined = "$key $value"
        return SENSITIVE_SECRET.containsMatchIn(combined)
    }

    fun normalizeCategory(raw: String?): String =
        raw?.trim()?.lowercase()?.replace(Regex("""[^a-z0-9_\s-]"""), "")?.take(MAX_CAT_LEN)?.ifBlank { "general" }
            ?: "general"

    fun upsertFact(
        existing: List<MemoryFact>,
        rawKey: String,
        rawValue: String,
        rawCategory: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        maxFacts: Int = MAX_FACTS
    ): Pair<List<MemoryFact>, MemoryFact> {
        val cleanKey = rawKey.trim().replace(Regex("""\s+"""), " ").take(MAX_KEY_LEN)
        val cleanVal = rawValue.trim().replace(Regex("""\s+"""), " ").take(MAX_VAL_LEN)
        val cleanCat = normalizeCategory(rawCategory)
        val normKey = cleanKey.lowercase()

        val currentMatch = existing.firstOrNull { it.key.trim().lowercase() == normKey }
        val saved = MemoryFact(
            id = currentMatch?.id ?: UUID.randomUUID().toString(),
            key = cleanKey,
            value = cleanVal,
            category = cleanCat,
            updatedAt = nowMs
        )
        val remaining = existing.filterNot { it.id == saved.id }
        val combined = (listOf(saved) + remaining)
            .sortedByDescending { it.updatedAt }
            .take(maxFacts.coerceAtLeast(1))
        return combined to saved
    }

    fun removeFact(existing: List<MemoryFact>, keyOrId: String): Pair<List<MemoryFact>, MemoryFact?> {
        val target = keyOrId.trim().lowercase()
        if (target.isEmpty()) return existing to null
        val matched = existing.firstOrNull { it.id.lowercase() == target || it.key.trim().lowercase() == target }
            ?: existing.firstOrNull { it.key.trim().lowercase().contains(target) }
            ?: return existing to null
        return existing.filterNot { it.id == matched.id } to matched
    }

    fun searchFacts(facts: List<MemoryFact>, query: String, limit: Int = 8): List<MemoryFact> {
        val cleanQuery = query.trim().lowercase()
        if (cleanQuery.isEmpty()) {
            return facts.sortedByDescending { it.updatedAt }.take(limit)
        }
        val tokens = cleanQuery.split(Regex("""\s+""")).filter { it.length >= 2 }.ifEmpty { listOf(cleanQuery) }
        return facts.mapNotNull { fact ->
            val k = fact.key.lowercase()
            val v = fact.value.lowercase()
            val c = fact.category.lowercase()
            var score = 0
            if (k == cleanQuery) score += 100
            if (k.contains(cleanQuery)) score += 40
            if (v.contains(cleanQuery)) score += 25
            for (t in tokens) {
                if (k.contains(t)) score += 18
                if (c.contains(t)) score += 12
                if (v.contains(t)) score += 10
            }
            if (score <= 0) null else fact to score
        }
            .sortedWith(compareByDescending<Pair<MemoryFact, Int>> { it.second }.thenByDescending { it.first.updatedAt })
            .take(limit)
            .map { it.first }
    }

    fun formatPromptContext(facts: List<MemoryFact>, maxChars: Int = 650): String {
        if (facts.isEmpty()) return ""
        val sb = StringBuilder()
        for (fact in facts.sortedByDescending { it.updatedAt }) {
            val line = "- ${fact.key}: ${fact.value}\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString().trim()
    }
}

/**
 * Hardware-backed Keystore AES-256-GCM encrypted semantic memory store for persistent user facts,
 * preferences, contact aliases, and standing rules across conversations.
 * Stored privately in `filesDir/memory/semantic_memory.json.enc` and NEVER injected into
 * external phone call prompts.
 */
object MemoryStore {

    private const val DIR_NAME = "memory"
    private const val FILE_NAME = "semantic_memory.json.enc"
    private val lock = Any()

    private val _factCount = MutableStateFlow(0)
    val factCount: StateFlow<Int> = _factCount.asStateFlow()

    private fun memoryFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun refreshCount(context: Context): Int = getAll(context).size

    fun getAll(context: Context): List<MemoryFact> = synchronized(lock) {
        val file = memoryFile(context)
        if (!file.exists()) {
            _factCount.value = 0
            return emptyList()
        }
        val raw = EncryptedFileVault.readText(context, file) ?: run {
            _factCount.value = 0
            return emptyList()
        }
        val list = parseJson(raw)
        _factCount.value = list.size
        list
    }

    fun remember(
        context: Context,
        key: String,
        value: String,
        category: String = "general"
    ): Result<MemoryFact> = synchronized(lock) {
        val cleanKey = Redactor.forStorage(key.trim())
        val cleanVal = Redactor.forStorage(value.trim())
        if (cleanKey.isBlank() || cleanVal.isBlank()) {
            return Result.failure(IllegalArgumentException("Give both key and value to remember."))
        }
        if (MemoryLogic.containsSensitiveSecret(cleanKey, cleanVal)) {
            return Result.failure(
                SecurityException("Refused to store OTPs, PINs, passwords, card numbers, or API keys in semantic memory.")
            )
        }
        val current = getAll(context)
        val (updated, saved) = MemoryLogic.upsertFact(current, cleanKey, cleanVal, category)
        saveListLocked(context, updated)
        return Result.success(saved)
    }

    fun recall(context: Context, query: String, limit: Int = 8): List<MemoryFact> {
        return MemoryLogic.searchFacts(getAll(context), query, limit)
    }

    fun forget(context: Context, keyOrId: String): MemoryFact? = synchronized(lock) {
        val current = getAll(context)
        val (updated, removed) = MemoryLogic.removeFact(current, keyOrId)
        if (removed != null) {
            saveListLocked(context, updated)
        }
        removed
    }

    fun clearAll(context: Context) = synchronized(lock) {
        val file = memoryFile(context)
        if (file.exists()) runCatching { file.delete() }
        _factCount.value = 0
    }

    fun topFactsSummary(context: Context, maxChars: Int = 650): String {
        val facts = getAll(context)
        return MemoryLogic.formatPromptContext(facts, maxChars)
    }

    private fun saveListLocked(context: Context, list: List<MemoryFact>) {
        val file = memoryFile(context)
        val arr = JSONArray()
        for (fact in list) {
            arr.put(
                JSONObject().apply {
                    put("id", fact.id)
                    put("key", fact.key)
                    put("value", fact.value)
                    put("category", fact.category)
                    put("updatedAt", fact.updatedAt)
                }
            )
        }
        EncryptedFileVault.writeEncryptedText(context, file, arr.toString())
        _factCount.value = list.size
    }

    internal fun parseJson(raw: String): List<MemoryFact> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("key").trim()
                val value = obj.optString("value").trim()
                if (key.isEmpty() || value.isEmpty()) continue
                add(
                    MemoryFact(
                        id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                        key = key,
                        value = value,
                        category = MemoryLogic.normalizeCategory(obj.optString("category")),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}
