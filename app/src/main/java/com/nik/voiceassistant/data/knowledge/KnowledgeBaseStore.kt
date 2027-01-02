package com.nik.voiceassistant.data.knowledge

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nik.voiceassistant.security.EncryptedFileVault
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Hardware-backed Keystore AES-256-GCM encrypted Personal Knowledge Base store.
 * Powers scoped RAG across Direct Voice Chat, Live Phone Calls, and WhatsApp Auto-Replies.
 */
object KnowledgeBaseStore {
    private const val TAG = "KnowledgeBaseStore"
    private const val DIR_NAME = "knowledge"
    private const val FILE_NAME = "knowledge_base.json.enc"
    private val gson = Gson()
    private val lock = Any()

    private val _entries = MutableStateFlow<List<KnowledgeEntry>>(emptyList())
    val entries: StateFlow<List<KnowledgeEntry>> = _entries.asStateFlow()

    @Volatile private var loaded = false

    private fun storeFile(context: Context): File {
        val d = File(context.applicationContext.filesDir, DIR_NAME)
        if (!d.exists()) d.mkdirs()
        return File(d, FILE_NAME)
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val file = storeFile(context)
            if (file.exists()) {
                val raw = EncryptedFileVault.readText(context, file)
                if (!raw.isNullOrBlank()) {
                    val listType = object : TypeToken<List<KnowledgeEntry>>() {}.type
                    val parsed = runCatching { gson.fromJson<List<KnowledgeEntry>>(raw, listType) }
                        .onFailure { Log.w(TAG, "Failed parsing KB: ${it.message}") }
                        .getOrNull()
                        .orEmpty()
                    _entries.value = parsed.sortedByDescending { it.updatedAtMs }
                }
            }
            loaded = true
        }
    }

    fun getAll(context: Context): List<KnowledgeEntry> {
        ensureLoaded(context)
        return _entries.value
    }

    fun upsert(context: Context, entry: KnowledgeEntry): Result<KnowledgeEntry> = synchronized(lock) {
        ensureLoaded(context)
        val cleanTitle = Redactor.forStorage(entry.title.trim()).take(120)
        val cleanContent = Redactor.forStorage(entry.content.trim()).take(4000)
        if (cleanTitle.isBlank() || cleanContent.isBlank()) {
            return@synchronized Result.failure(IllegalArgumentException("Title and content are required"))
        }
        if (KnowledgeLogic.containsSensitiveSecret(cleanTitle, cleanContent)) {
            return@synchronized Result.failure(
                SecurityException("Blocked: OTPs, PINs, passwords, cards, and API keys cannot be stored in Knowledge Base.")
            )
        }
        val saved = entry.copy(
            title = cleanTitle,
            content = cleanContent,
            tags = entry.tags.trim().take(200),
            updatedAtMs = System.currentTimeMillis()
        )
        val updated = (_entries.value.filterNot { it.id == saved.id } + saved)
            .sortedByDescending { it.updatedAtMs }
        _entries.value = updated
        persistLocked(context, updated)
        Result.success(saved)
    }

    fun delete(context: Context, id: String) = synchronized(lock) {
        ensureLoaded(context)
        val updated = _entries.value.filterNot { it.id == id }
        _entries.value = updated
        persistLocked(context, updated)
    }

    fun findByIdOrTitle(context: Context, idOrTitle: String): KnowledgeEntry? {
        ensureLoaded(context)
        return KnowledgeLogic.findEntry(_entries.value, idOrTitle)
    }

    fun deleteByIdOrTitle(context: Context, idOrTitle: String): KnowledgeEntry? = synchronized(lock) {
        ensureLoaded(context)
        val match = KnowledgeLogic.findEntry(_entries.value, idOrTitle) ?: return@synchronized null
        val updated = _entries.value.filterNot { it.id == match.id }
        _entries.value = updated
        persistLocked(context, updated)
        match
    }

    fun search(
        context: Context,
        query: String,
        tier: KnowledgeTrustTier,
        limit: Int = 3
    ): List<KnowledgeMatch> {
        ensureLoaded(context)
        return KnowledgeLogic.search(_entries.value, query, tier, limit)
    }

    fun promptContextFor(
        context: Context,
        query: String,
        tier: KnowledgeTrustTier,
        limit: Int = 3,
        maxChars: Int = 900
    ): String {
        val matches = search(context, query, tier, limit)
        return KnowledgeLogic.formatForPrompt(matches, maxChars)
    }

    private fun persistLocked(context: Context, list: List<KnowledgeEntry>) {
        runCatching {
            EncryptedFileVault.writeEncryptedText(context, storeFile(context), gson.toJson(list))
        }.onFailure {
            Log.e(TAG, "Failed persisting knowledge base: ${it.message}")
        }
    }
}
