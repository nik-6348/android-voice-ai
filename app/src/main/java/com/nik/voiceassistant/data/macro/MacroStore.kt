package com.nik.voiceassistant.data.macro

import android.content.Context
import android.util.Log
import com.nik.voiceassistant.SecurePrefs
import com.nik.voiceassistant.security.EncryptedFileVault
import java.io.File

/**
 * Saved macros stored encrypted at rest (`macros.json.enc` via Keystore AES-256-GCM). Webhook
 * shared secrets are vaulted separately in [SecurePrefs] and stripped from the JSON file so
 * secrets live exclusively in Keystore-backed EncryptedSharedPreferences.
 */
object MacroStore {
    private const val TAG = "MacroStore"
    private const val ENC_FILE_NAME = "macros.json.enc"
    private const val LEGACY_FILE_NAME = "macros.json"
    private const val OLD_FILE_NAME = "automations.json" // pre-macro format; migrated once, then left alone
    private const val VAULT_SENTINEL = "__vault__"
    private val gson = MacroGson.gson

    private fun encFile(context: Context) = File(context.filesDir, ENC_FILE_NAME)
    private fun legacyFile(context: Context) = File(context.filesDir, LEGACY_FILE_NAME)

    @Synchronized
    fun getAll(context: Context): List<Macro> {
        migrateOldAutomationsIfNeeded(context)
        val f = encFile(context).takeIf { it.exists() } ?: legacyFile(context).takeIf { it.exists() } ?: return emptyList()
        return try {
            val raw = EncryptedFileVault.readText(context, f) ?: return emptyList()
            val list = (gson.fromJson(raw, Array<Macro>::class.java)?.toList() ?: emptyList()).mapNotNull(::sanitize)
            var migratedSecrets = false
            val resolved = list.map { macro ->
                val newTriggers = macro.triggers.map { trig ->
                    if (trig is Trigger.Webhook) {
                        val stored = trig.secret
                        if (!stored.isNullOrBlank() && stored != VAULT_SENTINEL) {
                            SecurePrefs.setWebhookSecret(context, trig.path, stored)
                            migratedSecrets = true
                            trig.copy(secret = VAULT_SENTINEL)
                        } else {
                            trig
                        }
                    } else trig
                }
                macro.copy(triggers = newTriggers)
            }
            if (migratedSecrets || f.name == LEGACY_FILE_NAME) {
                writeAll(context, resolved)
            }
            resolved
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load macros: ${e.javaClass.simpleName}")
            emptyList() // the write path never overwrites on a load failure (see save())
        }
    }

    /** Resolves the live webhook secret from SecurePrefs (falling back to inline for un-migrated callers). */
    fun resolveWebhookSecret(context: Context, trigger: Trigger.Webhook): String? {
        SecurePrefs.webhookSecret(context, trigger.path)?.let { return it }
        return trigger.secret?.takeIf { it.isNotBlank() && it != VAULT_SENTINEL }
    }

    /**
     * Gson builds objects by reflection, so a field missing from an older or hand-edited file comes
     * back null in the JVM even though Macro's own type says it can't be — the same way a plain
     * `Macro(...)` constructor call never could. Never trust a loaded one without this.
     */
    @Suppress("SENSELESS_COMPARISON")
    private fun sanitize(m: Macro?): Macro? {
        if (m == null || m.id == null) return null
        return m.copy(
            title = m.title ?: "Automation",
            description = m.description ?: "",
            triggers = m.triggers?.filterNotNull()?.ifEmpty { null } ?: listOf(Trigger.Manual),
            constraints = m.constraints?.filterNotNull() ?: emptyList(),
            instruction = m.instruction ?: "",
            action = m.action ?: Action.AlwaysAsk
        )
    }

    @Synchronized
    fun save(context: Context, macro: Macro) {
        val current = loadRawOrNull(context)?.toMutableList() ?: return
        val i = current.indexOfFirst { it.id == macro.id }
        if (i >= 0) current[i] = macro else current.add(0, macro)
        writeAll(context, current)
    }

    @Synchronized
    fun delete(context: Context, id: String) {
        val current = loadRawOrNull(context) ?: return
        writeAll(context, current.filterNot { it.id == id })
    }

    @Synchronized
    fun update(context: Context, id: String, transform: (Macro) -> Macro) {
        val current = loadRawOrNull(context)?.toMutableList() ?: return
        val i = current.indexOfFirst { it.id == id }
        if (i >= 0) {
            current[i] = transform(current[i])
            writeAll(context, current)
        }
    }

    /** The file's actual contents, or null if it exists but can't be parsed (never overwrite then). */
    private fun loadRawOrNull(context: Context): List<Macro>? {
        val f = encFile(context).takeIf { it.exists() } ?: legacyFile(context).takeIf { it.exists() } ?: return emptyList()
        return try {
            val raw = EncryptedFileVault.readText(context, f) ?: return null
            (gson.fromJson(raw, Array<Macro>::class.java)?.toList() ?: emptyList()).mapNotNull(::sanitize)
        } catch (e: Exception) {
            Log.e(TAG, "Macros file unreadable, not touching it: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun vaultWebhookSecrets(context: Context, macros: List<Macro>): List<Macro> =
        macros.map { m ->
            val updatedTriggers = m.triggers.map { t ->
                if (t is Trigger.Webhook && !t.secret.isNullOrBlank()) {
                    if (t.secret != VAULT_SENTINEL) {
                        SecurePrefs.setWebhookSecret(context, t.path, t.secret)
                    }
                    t.copy(secret = VAULT_SENTINEL)
                } else {
                    t
                }
            }
            m.copy(triggers = updatedTriggers)
        }

    private fun writeAll(context: Context, macros: List<Macro>) {
        try {
            val redacted = vaultWebhookSecrets(context, macros)
            val json = gson.toJson(redacted)
            val enc = encFile(context)
            val leg = legacyFile(context)
            if (EncryptedFileVault.writeEncryptedText(context, enc, json)) {
                if (leg.exists()) runCatching { leg.delete() }
            } else {
                val tmp = File(context.filesDir, "$LEGACY_FILE_NAME.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(leg)) {
                    leg.writeText(json)
                    tmp.delete()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save macros: ${e.javaClass.simpleName}")
        }
    }

    /** The old (pre-macro) automations.json, once, turned into Phrase-triggered Replay macros. */
    private fun migrateOldAutomationsIfNeeded(context: Context) {
        val old = File(context.filesDir, OLD_FILE_NAME)
        if (!old.exists()) return
        try {
            data class OldStep(val toolName: String = "", val args: Map<String, Any?> = emptyMap(), val description: String = "", val delayMs: Long = 600L)
            data class OldTask(
                val id: String = "", val title: String = "", val description: String = "", val triggerPhrase: String = "",
                val createdAt: Long = System.currentTimeMillis(), var isFavorite: Boolean = false, val steps: List<OldStep> = emptyList()
            )
            val plain = com.google.gson.Gson()
            val old2 = plain.fromJson(old.readText(), Array<OldTask>::class.java)?.toList().orEmpty()
                // Built-in examples from older versions: dropped, not migrated
                .filterNot { it.id.startsWith("default_") }
            val existing = loadRawOrNull(context).orEmpty()
            val migrated = old2.map { t ->
                Macro(
                    id = t.id.ifBlank { java.util.UUID.randomUUID().toString() },
                    title = t.title,
                    description = t.description,
                    triggers = listOfNotNull(t.triggerPhrase.takeIf { it.isNotBlank() }?.let { Trigger.Phrase(it) } ?: Trigger.Manual),
                    instruction = t.description,
                    action = Action.Replay(t.steps.map { RecordedStep(toolName = it.toolName, args = it.args, description = it.description, delayMs = it.delayMs) }),
                    createdAt = t.createdAt,
                    isFavorite = t.isFavorite
                )
            }
            if (migrated.isNotEmpty()) writeAll(context, existing + migrated)
            old.delete()
            Log.i(TAG, "Migrated ${migrated.size} automation(s) to the new macro format")
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't migrate old automations, leaving the old file alone: ${e.javaClass.simpleName}")
        }
    }
}
