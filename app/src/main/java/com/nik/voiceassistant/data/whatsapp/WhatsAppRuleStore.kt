package com.nik.voiceassistant.data.whatsapp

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
 * Hardware-backed Keystore AES-256-GCM persistent store for WhatsApp auto-reply rules,
 * seen group names (titles only, never message contents), and recent auto-reply logs.
 */
object WhatsAppRuleStore {
    private const val TAG = "WhatsAppRuleStore"
    private const val DIR_NAME = "whatsapp_rules"
    private const val RULES_FILE = "rules.json.enc"
    private const val GROUPS_FILE = "seen_groups.json.enc"
    private const val LOGS_FILE = "reply_logs.json.enc"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_MASTER_ENABLED = "wa_auto_reply_enabled"
    private const val MAX_LOGS = 60
    private const val MAX_SEEN_GROUPS = 80
    private val gson = Gson()

    private val _masterEnabled = MutableStateFlow(false)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    private val _rules = MutableStateFlow<List<WhatsAppReplyRule>>(emptyList())
    val rules: StateFlow<List<WhatsAppReplyRule>> = _rules.asStateFlow()

    private val _seenGroups = MutableStateFlow<List<String>>(emptyList())
    val seenGroups: StateFlow<List<String>> = _seenGroups.asStateFlow()

    private val _logs = MutableStateFlow<List<WhatsAppReplyLog>>(emptyList())
    val logs: StateFlow<List<WhatsAppReplyLog>> = _logs.asStateFlow()

    @Volatile private var loaded = false

    private fun dir(context: Context): File {
        val d = File(context.applicationContext.filesDir, DIR_NAME)
        if (!d.exists()) d.mkdirs()
        return d
    }

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        _masterEnabled.value = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_MASTER_ENABLED, false)
        _rules.value = loadList(app, RULES_FILE, object : TypeToken<List<WhatsAppReplyRule>>() {})
        _seenGroups.value = loadList(app, GROUPS_FILE, object : TypeToken<List<String>>() {})
        _logs.value = loadList(app, LOGS_FILE, object : TypeToken<List<WhatsAppReplyLog>>() {})
        loaded = true
    }

    fun isMasterEnabled(context: Context): Boolean {
        ensureLoaded(context)
        return _masterEnabled.value
    }

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_MASTER_ENABLED, enabled).apply()
        _masterEnabled.value = enabled
    }

    @Synchronized
    fun getRules(context: Context): List<WhatsAppReplyRule> {
        ensureLoaded(context)
        return _rules.value
    }

    @Synchronized
    fun upsertRule(context: Context, rule: WhatsAppReplyRule): WhatsAppReplyRule {
        ensureLoaded(context)
        val clean = rule.copy(
            title = Redactor.forStorage(rule.title.trim()).ifBlank { "WhatsApp Rule" },
            keywordContains = rule.keywordContains.trim(),
            targets = rule.targets.map {
                WhatsAppTarget(
                    name = Redactor.forStorage(it.name.trim()),
                    number = it.number.trim()
                )
            }.filter { it.name.isNotBlank() || it.number.isNotBlank() },
            customInstruction = Redactor.forStorage(rule.customInstruction.trim()),
            cooldownSeconds = rule.cooldownSeconds.coerceIn(0, 3600)
        )
        val updated = listOf(clean) + _rules.value.filterNot { it.id == clean.id }
        saveList(context, RULES_FILE, updated)
        _rules.value = updated
        return clean
    }

    @Synchronized
    fun toggleRule(context: Context, id: String, enabled: Boolean): WhatsAppReplyRule? {
        ensureLoaded(context)
        val cur = _rules.value.firstOrNull { it.id == id } ?: return null
        return upsertRule(context, cur.copy(enabled = enabled))
    }

    @Synchronized
    fun deleteRule(context: Context, id: String): Boolean {
        ensureLoaded(context)
        val prev = _rules.value
        val updated = prev.filterNot { it.id == id }
        if (updated.size == prev.size) return false
        saveList(context, RULES_FILE, updated)
        _rules.value = updated
        return true
    }

    /** Records a WhatsApp group title seen in notifications so users can pick it in the UI. */
    @Synchronized
    fun recordSeenGroup(context: Context, groupTitle: String) {
        val clean = groupTitle.trim()
        if (clean.isEmpty()) return
        ensureLoaded(context)
        if (_seenGroups.value.any { it.equals(clean, ignoreCase = true) }) return
        val updated = (listOf(clean) + _seenGroups.value).take(MAX_SEEN_GROUPS)
        saveList(context, GROUPS_FILE, updated)
        _seenGroups.value = updated
    }

    @Synchronized
    fun appendLog(context: Context, entry: WhatsAppReplyLog) {
        ensureLoaded(context)
        val sanitized = entry.copy(
            chatTitle = Redactor.forStorage(entry.chatTitle),
            sender = Redactor.forStorage(entry.sender),
            incomingPreview = Redactor.forStorage(entry.incomingPreview).take(120),
            replyPreview = Redactor.forStorage(entry.replyPreview).take(160)
        )
        val updated = (listOf(sanitized) + _logs.value).take(MAX_LOGS)
        saveList(context, LOGS_FILE, updated)
        _logs.value = updated
    }

    @Synchronized
    fun clearLogs(context: Context) {
        ensureLoaded(context)
        saveList(context, LOGS_FILE, emptyList<WhatsAppReplyLog>())
        _logs.value = emptyList()
    }

    private fun <T> loadList(context: Context, fileName: String, typeToken: TypeToken<List<T>>): List<T> {
        val file = File(dir(context), fileName)
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = EncryptedFileVault.readText(context, file) ?: return emptyList()
            gson.fromJson<List<T>>(raw, typeToken.type).orEmpty().filterNotNull()
        }.getOrElse { e ->
            Log.w(TAG, "Failed reading $fileName: ${e.message}")
            emptyList()
        }
    }

    private fun <T> saveList(context: Context, fileName: String, list: List<T>) {
        val file = File(dir(context), fileName)
        if (!EncryptedFileVault.writeEncryptedText(context, file, gson.toJson(list))) {
            Log.e(TAG, "Failed writing $fileName")
        }
    }
}
