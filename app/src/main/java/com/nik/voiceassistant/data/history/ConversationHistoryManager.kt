package com.nik.voiceassistant.data.history

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.security.EncryptedFileVault
import com.nik.voiceassistant.security.Redactor
import java.io.File
import java.util.UUID

data class ConversationSessionMeta(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messageCount: Int,
    val preview: String = ""
)

data class ConversationSession(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New Conversation",
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    val messages: MutableList<TranscriptItem> = mutableListOf(),
    var resumeHandle: String? = null,
    var resumeAt: Long = 0L
)

/**
 * Saved conversations stored encrypted at rest (`.json.enc` via Keystore AES-256-GCM) with OTPs,
 * card numbers, and secrets redacted. Every call does disk I/O: call off the main thread.
 */
object ConversationHistoryManager {
    private const val TAG = "HistoryManager"
    private const val DIR_NAME = "conversation_history"
    private const val INDEX_FILE = "index.json.enc"
    // Oldest lines of a very long conversation are dropped from its file
    const val MAX_MESSAGES = 1000
    private val gson = Gson()
    @Volatile private var cachedMeta: List<ConversationSessionMeta>? = null

    private fun getHistoryDir(context: Context): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @Synchronized
    fun getAllSessions(context: Context): List<ConversationSession> {
        val files = getHistoryDir(context).listFiles { _, name ->
            name != INDEX_FILE && (name.endsWith(".json.enc") || name.endsWith(".json"))
        }.orEmpty()
        val byId = linkedMapOf<String, ConversationSession>()
        for (file in files.sortedByDescending { it.name.endsWith(".json.enc") }) {
            val s = read(context, file) ?: continue
            byId.putIfAbsent(s.id, s)
        }
        return byId.values
            // Only sessions with actual conversation content (user or assistant speech)
            .filter { it.messages.any { m -> m.sender == "user" || m.sender == "assistant" } }
            .sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun getSession(context: Context, id: String): ConversationSession? {
        val dir = getHistoryDir(context)
        val encFile = File(dir, "$id.json.enc")
        val legacyFile = File(dir, "$id.json")
        val file = when {
            encFile.exists() -> encFile
            legacyFile.exists() -> legacyFile
            else -> return null
        }
        return read(context, file)
    }

    /** A file as a session, with fields Gson may have left null (old or hand-edited files) filled in. */
    private fun read(context: Context, file: File): ConversationSession? {
        return try {
            val text = EncryptedFileVault.readText(context, file) ?: return null
            @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
            gson.fromJson(text, ConversationSession::class.java)?.let { s ->
                if (s.id == null) return null
                val messages = (s.messages ?: mutableListOf()).filter { it != null && it.text != null && it.sender != null }
                ConversationSession(
                    id = s.id,
                    title = s.title ?: "New Conversation",
                    createdAt = s.createdAt,
                    updatedAt = s.updatedAt,
                    messages = messages.map { if (it.id == null || it.timeFormatted == null) TranscriptItem(sender = it.sender, text = it.text) else it }.toMutableList(),
                    resumeHandle = s.resumeHandle,
                    resumeAt = s.resumeAt
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unreadable history file ${file.name}: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Saves a snapshot of a session encrypted at rest with sensitive data redacted. */
    @Synchronized
    fun saveSession(context: Context, session: ConversationSession) {
        if (session.messages.isEmpty()) return
        try {
            val sanitizedMessages = session.messages.takeLast(MAX_MESSAGES).map { item ->
                item.copy(text = Redactor.forStorage(item.text))
            }.toMutableList()
            val trimmed = session.copy(
                title = Redactor.forStorage(session.title),
                messages = sanitizedMessages
            )
            val dir = getHistoryDir(context)
            val encFile = File(dir, "${session.id}.json.enc")
            val legacyFile = File(dir, "${session.id}.json")
            if (EncryptedFileVault.writeEncryptedText(context, encFile, gson.toJson(trimmed))) {
                if (legacyFile.exists()) runCatching { legacyFile.delete() }
            } else {
                val tmp = File(dir, "${session.id}.json.tmp")
                tmp.writeText(gson.toJson(trimmed))
                if (!tmp.renameTo(legacyFile)) {
                    legacyFile.writeText(gson.toJson(trimmed))
                    tmp.delete()
                }
            }
            if (trimmed.messages.any { it.sender == "user" || it.sender == "assistant" }) {
                val cur = getAllMetadata(context)
                val updated = (listOf(trimmed.toMeta()) + cur.filterNot { it.id == trimmed.id })
                    .sortedByDescending { it.updatedAt }
                persistIndex(context, updated)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save session ${session.id}: ${e.javaClass.simpleName}")
        }
    }

    private fun ConversationSession.toMeta(): ConversationSessionMeta {
        val previewMsg = messages.lastOrNull { it.sender == "user" || it.sender == "assistant" }?.text.orEmpty()
        return ConversationSessionMeta(
            id = id,
            title = title,
            createdAt = createdAt,
            updatedAt = updatedAt,
            messageCount = messages.size,
            preview = previewMsg.take(120)
        )
    }

    @Synchronized
    fun getAllMetadata(context: Context): List<ConversationSessionMeta> {
        cachedMeta?.let { return it }
        val indexFile = File(getHistoryDir(context), INDEX_FILE)
        if (indexFile.exists()) {
            val loaded = runCatching {
                val txt = EncryptedFileVault.readText(context, indexFile) ?: return@runCatching null
                val type = object : TypeToken<List<ConversationSessionMeta>>() {}.type
                gson.fromJson<List<ConversationSessionMeta>>(txt, type)
            }.getOrNull()
            if (loaded != null) {
                cachedMeta = loaded
                return loaded
            }
        }
        val rebuilt = getAllSessions(context).map { it.toMeta() }
        persistIndex(context, rebuilt)
        return rebuilt
    }

    private fun persistIndex(context: Context, list: List<ConversationSessionMeta>) {
        cachedMeta = list
        runCatching {
            EncryptedFileVault.writeEncryptedText(context, File(getHistoryDir(context), INDEX_FILE), gson.toJson(list))
        }
    }

    /** The title for a session still called "New Conversation": its first request. */
    fun autoTitle(session: ConversationSession): String {
        if (session.title != "New Conversation" && session.title.isNotBlank()) return session.title
        val firstUserMsg = session.messages.firstOrNull { it.sender == "user" }?.text?.trim()
        if (firstUserMsg.isNullOrBlank()) return session.title
        val cleanTitle = firstUserMsg.replace(Regex("^(?i)(hi|hey|hello)?\\s*(shiv|nik|assistant)[,\\s]*"), "").trim()
        val candidate = cleanTitle.ifBlank { firstUserMsg }
        return if (candidate.length > 36) candidate.take(36) + "…" else candidate
    }

    @Synchronized
    fun deleteSession(context: Context, id: String): Boolean {
        val dir = getHistoryDir(context)
        val enc = File(dir, "$id.json.enc").delete()
        val leg = File(dir, "$id.json").delete()
        persistIndex(context, getAllMetadata(context).filterNot { it.id == id })
        return enc || leg
    }

    @Synchronized
    fun clearAll(context: Context) {
        getHistoryDir(context).listFiles()?.forEach { it.delete() }
        cachedMeta = emptyList()
    }

    /** Deletes conversations not touched for this many days (0 = keep all), and stray temp files. */
    @Synchronized
    fun prune(context: Context, days: Int) {
        val dir = getHistoryDir(context)
        dir.listFiles { _, name -> name.endsWith(".tmp") }?.forEach { it.delete() }
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000
        var removed = false
        dir.listFiles { _, name -> name != INDEX_FILE && (name.endsWith(".json.enc") || name.endsWith(".json")) }
            ?.filter { it.lastModified() < cutoff }
            ?.forEach {
                if (it.delete()) removed = true
            }
        if (removed) {
            persistIndex(context, getAllSessions(context).map { it.toMeta() })
        }
    }

    fun createSession(initialTitle: String = "New Conversation"): ConversationSession =
        ConversationSession(id = UUID.randomUUID().toString(), title = initialTitle)
}
