package com.nik.voiceassistant.data.call

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.security.EncryptedFileVault
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class CallActionItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val done: Boolean = false
)

data class CallSummaryMeta(
    val id: String,
    val callerLabel: String,
    val callerNumber: String? = null,
    val isIncoming: Boolean = true,
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val durationSec: Int = 0,
    val category: String = "General",
    val tags: List<String> = emptyList(),
    val summarySnippet: String = "",
    val openActionCount: Int = 0,
    val totalActionCount: Int = 0,
    val hasRecording: Boolean = false
)

data class CallSummaryRecord(
    val id: String = UUID.randomUUID().toString(),
    val callerLabel: String,
    val callerNumber: String? = null,
    val isIncoming: Boolean = true,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long = System.currentTimeMillis(),
    val durationSec: Int = 0,
    val category: String = "General",
    val tags: List<String> = emptyList(),
    val summary: String = "",
    val actionItems: List<CallActionItem> = emptyList(),
    val transcript: List<TranscriptItem> = emptyList(),
    val recordingPath: String? = null,
    val isGenerating: Boolean = false
)

/**
 * Persists post-call AI summaries, categories, tags, action items, transcripts, and links to local
 * call recordings under `filesDir/call_summaries/`.
 */
object CallSummaryStore {
    private const val TAG = "CallSummaryStore"
    private const val DIR_NAME = "call_summaries"
    private const val INDEX_FILE = "index.json.enc"
    private val gson = Gson()
    @Volatile private var cachedMeta: List<CallSummaryMeta>? = null

    private val _latestRecord = MutableStateFlow<CallSummaryRecord?>(null)
    val latestRecord: StateFlow<CallSummaryRecord?> = _latestRecord.asStateFlow()

    private val _recordsVersion = MutableStateFlow(0L)
    val recordsVersion: StateFlow<Long> = _recordsVersion.asStateFlow()

    private fun dir(context: Context): File {
        val d = File(context.applicationContext.filesDir, DIR_NAME)
        if (!d.exists()) d.mkdirs()
        return d
    }

    @Synchronized
    fun save(context: Context, record: CallSummaryRecord) {
        try {
            // Ensure OTPs and card numbers spoken on calls are masked before encrypting & persisting to disk
            val sanitized = record.copy(
                summary = Redactor.forStorage(record.summary),
                actionItems = record.actionItems.map {
                    it.copy(text = Redactor.forStorage(it.text))
                },
                transcript = record.transcript.map {
                    it.copy(text = Redactor.forStorage(it.text))
                }
            )
            val targetDir = dir(context)
            val encDest = File(targetDir, "${sanitized.id}.json.enc")
            val legacyDest = File(targetDir, "${sanitized.id}.json")
            if (EncryptedFileVault.writeEncryptedText(context, encDest, gson.toJson(sanitized))) {
                if (legacyDest.exists()) runCatching { legacyDest.delete() }
            } else {
                val tmp = File(targetDir, "${sanitized.id}.json.tmp")
                tmp.writeText(gson.toJson(sanitized))
                if (!tmp.renameTo(legacyDest)) {
                    legacyDest.writeText(gson.toJson(sanitized))
                    tmp.delete()
                }
            }
            upsertIndexMeta(context, sanitized.toMeta())
            if (_latestRecord.value == null || _latestRecord.value?.id == sanitized.id ||
                sanitized.endedAt >= (_latestRecord.value?.endedAt ?: 0L)
            ) {
                _latestRecord.value = sanitized
            }
            _recordsVersion.value = System.currentTimeMillis()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save call summary ${record.id}: ${e.message}")
        }
    }

    private fun CallSummaryRecord.toMeta(): CallSummaryMeta = CallSummaryMeta(
        id = id,
        callerLabel = callerLabel,
        callerNumber = callerNumber,
        isIncoming = isIncoming,
        startedAt = startedAt,
        endedAt = endedAt,
        durationSec = durationSec,
        category = category,
        tags = tags,
        summarySnippet = summary.take(160),
        openActionCount = actionItems.count { !it.done },
        totalActionCount = actionItems.size,
        hasRecording = !recordingPath.isNullOrBlank()
    )

    @Synchronized
    fun getAllMetadata(context: Context): List<CallSummaryMeta> {
        cachedMeta?.let { return it }
        val indexFile = File(dir(context), INDEX_FILE)
        if (indexFile.exists()) {
            val loaded = runCatching {
                val txt = EncryptedFileVault.readText(context, indexFile) ?: return@runCatching null
                val type = object : TypeToken<List<CallSummaryMeta>>() {}.type
                gson.fromJson<List<CallSummaryMeta>>(txt, type)
            }.getOrNull()
            if (loaded != null) {
                cachedMeta = loaded
                return loaded
            }
        }
        val rebuilt = getAll(context).map { it.toMeta() }
        persistIndex(context, rebuilt)
        return rebuilt
    }

    private fun upsertIndexMeta(context: Context, meta: CallSummaryMeta) {
        val cur = getAllMetadata(context)
        val updated = (listOf(meta) + cur.filterNot { it.id == meta.id }).sortedByDescending { it.endedAt }
        persistIndex(context, updated)
    }

    private fun removeIndexIds(context: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        val cur = getAllMetadata(context)
        persistIndex(context, cur.filterNot { it.id in ids })
    }

    private fun persistIndex(context: Context, list: List<CallSummaryMeta>) {
        cachedMeta = list
        runCatching {
            EncryptedFileVault.writeEncryptedText(context, File(dir(context), INDEX_FILE), gson.toJson(list))
        }
    }

    @Synchronized
    fun getById(context: Context, id: String): CallSummaryRecord? {
        if (id.isBlank()) return null
        val targetDir = dir(context)
        val encFile = File(targetDir, "$id.json.enc")
        val legacyFile = File(targetDir, "$id.json")
        val file = when {
            encFile.exists() -> encFile
            legacyFile.exists() -> legacyFile
            else -> return null
        }
        return try {
            val text = EncryptedFileVault.readText(context, file) ?: return null
            gson.fromJson(text, CallSummaryRecord::class.java)
        } catch (e: Exception) {
            Log.w(TAG, "Unreadable call summary ${file.name}: ${e.message}")
            null
        }
    }

    @Synchronized
    fun getAll(context: Context): List<CallSummaryRecord> {
        val files = dir(context).listFiles { _, name ->
            name != INDEX_FILE && (name.endsWith(".json.enc") || name.endsWith(".json"))
        }.orEmpty()
        val byId = linkedMapOf<String, CallSummaryRecord>()
        // Prefer .json.enc when both encrypted and legacy filenames briefly exist
        for (file in files.sortedByDescending { it.name.endsWith(".json.enc") }) {
            val rec = runCatching {
                EncryptedFileVault.readText(context, file)?.let { gson.fromJson(it, CallSummaryRecord::class.java) }
            }.getOrNull() ?: continue
            byId.putIfAbsent(rec.id, rec)
        }
        return byId.values.sortedByDescending { it.endedAt }
    }

    @Synchronized
    fun updateActionItemDone(
        context: Context,
        recordId: String,
        itemId: String,
        done: Boolean
    ): CallSummaryRecord? {
        val cur = getById(context, recordId) ?: return null
        val updated = cur.copy(
            actionItems = cur.actionItems.map { item ->
                if (item.id == itemId) item.copy(done = done) else item
            }
        )
        save(context, updated)
        return updated
    }

    @Synchronized
    fun delete(context: Context, id: String): Boolean {
        val existing = getById(context, id)
        existing?.recordingPath?.let { path ->
            runCatching { File(path).delete() }
        }
        val deletedEnc = File(dir(context), "$id.json.enc").delete()
        val deletedLegacy = File(dir(context), "$id.json").delete()
        val deleted = deletedEnc || deletedLegacy
        removeIndexIds(context, setOf(id))
        if (_latestRecord.value?.id == id) {
            _latestRecord.value = getAll(context).firstOrNull()
        }
        _recordsVersion.value = System.currentTimeMillis()
        return deleted
    }

    @Synchronized
    fun deleteRecordingOnly(context: Context, id: String): CallSummaryRecord? {
        val cur = getById(context, id) ?: return null
        cur.recordingPath?.let { path ->
            runCatching { File(path).delete() }
        }
        val updated = cur.copy(recordingPath = null)
        save(context, updated)
        return updated
    }

    @Synchronized
    fun deleteMany(context: Context, ids: Collection<String>): Int {
        var count = 0
        for (id in ids) {
            if (delete(context, id)) count++
        }
        return count
    }

    @Synchronized
    fun deleteAll(context: Context): Int {
        val all = getAll(context)
        var count = 0
        for (rec in all) {
            rec.recordingPath?.let { path -> runCatching { File(path).delete() } }
            val delEnc = File(dir(context), "${rec.id}.json.enc").delete()
            val delLeg = File(dir(context), "${rec.id}.json").delete()
            if (delEnc || delLeg) count++
        }
        // Clean up any orphaned recording files too
        val recDir = File(context.applicationContext.filesDir, "call_recordings")
        recDir.listFiles()?.forEach { runCatching { it.delete() } }
        persistIndex(context, emptyList())
        _latestRecord.value = null
        _recordsVersion.value = System.currentTimeMillis()
        return count
    }

    /** Deletes call summaries & WAV recordings older than [retentionDays] (0 = keep all). */
    @Synchronized
    fun pruneOlderThan(context: Context, retentionDays: Int): Int {
        if (retentionDays <= 0) return 0
        val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60L * 60L * 1000L
        val all = getAll(context)
        var deleted = 0
        for (rec in all) {
            if (rec.endedAt < cutoff) {
                rec.recordingPath?.let { path -> runCatching { File(path).delete() } }
                val delEnc = File(dir(context), "${rec.id}.json.enc").delete()
                val delLeg = File(dir(context), "${rec.id}.json").delete()
                if (delEnc || delLeg) deleted++
            }
        }
        // Remove orphaned temp/old wav files older than cutoff
        val recDir = File(context.applicationContext.filesDir, "call_recordings")
        recDir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoff || f.name.startsWith(".tmp_")) {
                runCatching { f.delete() }
            }
        }
        if (deleted > 0) {
            persistIndex(context, getAll(context).map { it.toMeta() })
            _latestRecord.value = getAll(context).firstOrNull()
            _recordsVersion.value = System.currentTimeMillis()
            Log.i(TAG, "Pruned $deleted call record(s) older than $retentionDays days")
        }
        return deleted
    }

    @Synchronized
    fun totalStorageBytes(context: Context): Long {
        val summaryBytes = dir(context).listFiles()?.sumOf { it.length() } ?: 0L
        val recDir = File(context.applicationContext.filesDir, "call_recordings")
        val recBytes = recDir.listFiles()?.sumOf { it.length() } ?: 0L
        return summaryBytes + recBytes
    }
}
