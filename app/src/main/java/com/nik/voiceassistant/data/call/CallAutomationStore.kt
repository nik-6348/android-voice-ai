package com.nik.voiceassistant.data.call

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
 * Encrypted persistent store for Incoming Call Rules (`incoming_rules.json.enc`) and
 * Scheduled Outgoing AI Calls (`scheduled_calls.json.enc`) under `filesDir/call_automation/`.
 */
object CallAutomationStore {
    private const val TAG = "CallAutomationStore"
    private const val DIR_NAME = "call_automation"
    private const val RULES_FILE = "incoming_rules.json.enc"
    private const val SCHEDULED_FILE = "scheduled_calls.json.enc"
    private val gson = Gson()

    private val _incomingRules = MutableStateFlow<List<IncomingCallRule>>(emptyList())
    val incomingRules: StateFlow<List<IncomingCallRule>> = _incomingRules.asStateFlow()

    private val _scheduledCalls = MutableStateFlow<List<ScheduledOutgoingCall>>(emptyList())
    val scheduledCalls: StateFlow<List<ScheduledOutgoingCall>> = _scheduledCalls.asStateFlow()

    @Volatile private var loaded = false

    private fun dir(context: Context): File {
        val d = File(context.applicationContext.filesDir, DIR_NAME)
        if (!d.exists()) d.mkdirs()
        return d
    }

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        _incomingRules.value = loadIncomingRulesFromDisk(context)
        _scheduledCalls.value = loadScheduledCallsFromDisk(context)
        loaded = true
    }

    @Synchronized
    fun getIncomingRules(context: Context): List<IncomingCallRule> {
        ensureLoaded(context)
        return _incomingRules.value
    }

    @Synchronized
    fun upsertIncomingRule(context: Context, rule: IncomingCallRule): IncomingCallRule {
        ensureLoaded(context)
        val cleanTargets = rule.resolvedTargets().map {
            CallContactTarget(
                name = Redactor.forStorage(it.name.trim()),
                number = it.number.trim()
            )
        }
        val clean = rule.copy(
            title = Redactor.forStorage(rule.title.trim()).ifBlank { "Call Rule" },
            contactFilter = rule.contactFilter.trim().ifBlank { cleanTargets.firstOrNull()?.number.orEmpty() },
            contactLabel = Redactor.forStorage(rule.contactLabel.trim()).ifBlank { cleanTargets.firstOrNull()?.name.orEmpty() },
            contactTargets = cleanTargets,
            customInstruction = Redactor.forStorage(rule.customInstruction.trim())
        )
        val updated = listOf(clean) + _incomingRules.value.filterNot { it.id == clean.id }
        saveIncomingRulesToDisk(context, updated)
        _incomingRules.value = updated
        return clean
    }

    @Synchronized
    fun toggleIncomingRule(context: Context, id: String, enabled: Boolean): IncomingCallRule? {
        ensureLoaded(context)
        val cur = _incomingRules.value.firstOrNull { it.id == id } ?: return null
        return upsertIncomingRule(context, cur.copy(enabled = enabled))
    }

    @Synchronized
    fun deleteIncomingRule(context: Context, id: String): Boolean {
        ensureLoaded(context)
        val prev = _incomingRules.value
        val updated = prev.filterNot { it.id == id }
        if (updated.size == prev.size) return false
        saveIncomingRulesToDisk(context, updated)
        _incomingRules.value = updated
        return true
    }

    fun findMatchingIncomingRule(
        context: Context,
        number: String?,
        contactName: String?
    ): IncomingCallRule? =
        CallAutomationLogic.matchBestIncomingRule(getIncomingRules(context), number, contactName)

    @Synchronized
    fun getScheduledCalls(context: Context): List<ScheduledOutgoingCall> {
        ensureLoaded(context)
        return _scheduledCalls.value
    }

    @Synchronized
    fun getScheduledCallById(context: Context, id: String): ScheduledOutgoingCall? {
        ensureLoaded(context)
        return _scheduledCalls.value.firstOrNull { it.id == id }
    }

    @Synchronized
    fun upsertScheduledCall(context: Context, call: ScheduledOutgoingCall): ScheduledOutgoingCall {
        ensureLoaded(context)
        val clean = call.copy(
            contactName = Redactor.forStorage(call.contactName.trim()).ifBlank { call.phoneNumber.trim() },
            phoneNumber = call.phoneNumber.trim(),
            customInstruction = Redactor.forStorage(call.customInstruction.trim())
        )
        val updated = (_scheduledCalls.value.filterNot { it.id == clean.id } + clean)
            .sortedWith(compareByDescending<ScheduledOutgoingCall> { it.enabled }.thenBy { it.triggerAtMs })
        saveScheduledCallsToDisk(context, updated)
        _scheduledCalls.value = updated
        return clean
    }

    @Synchronized
    fun toggleScheduledCall(context: Context, id: String, enabled: Boolean): ScheduledOutgoingCall? {
        ensureLoaded(context)
        val cur = _scheduledCalls.value.firstOrNull { it.id == id } ?: return null
        return upsertScheduledCall(context, cur.copy(enabled = enabled))
    }

    @Synchronized
    fun deleteScheduledCall(context: Context, id: String): Boolean {
        ensureLoaded(context)
        val prev = _scheduledCalls.value
        val updated = prev.filterNot { it.id == id }
        if (updated.size == prev.size) return false
        saveScheduledCallsToDisk(context, updated)
        _scheduledCalls.value = updated
        return true
    }

    private fun loadIncomingRulesFromDisk(context: Context): List<IncomingCallRule> {
        val file = File(dir(context), RULES_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = EncryptedFileVault.readText(context, file) ?: return emptyList()
            val type = object : TypeToken<List<IncomingCallRule>>() {}.type
            gson.fromJson<List<IncomingCallRule>>(raw, type).orEmpty().filterNotNull()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to read incoming call rules: ${e.message}")
            emptyList()
        }
    }

    private fun saveIncomingRulesToDisk(context: Context, list: List<IncomingCallRule>) {
        val file = File(dir(context), RULES_FILE)
        if (!EncryptedFileVault.writeEncryptedText(context, file, gson.toJson(list))) {
            Log.e(TAG, "Failed to encrypt incoming call rules")
        }
    }

    private fun loadScheduledCallsFromDisk(context: Context): List<ScheduledOutgoingCall> {
        val file = File(dir(context), SCHEDULED_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = EncryptedFileVault.readText(context, file) ?: return emptyList()
            val type = object : TypeToken<List<ScheduledOutgoingCall>>() {}.type
            gson.fromJson<List<ScheduledOutgoingCall>>(raw, type).orEmpty().filterNotNull()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to read scheduled calls: ${e.message}")
            emptyList()
        }
    }

    private fun saveScheduledCallsToDisk(context: Context, list: List<ScheduledOutgoingCall>) {
        val file = File(dir(context), SCHEDULED_FILE)
        if (!EncryptedFileVault.writeEncryptedText(context, file, gson.toJson(list))) {
            Log.e(TAG, "Failed to encrypt scheduled calls")
        }
    }
}
