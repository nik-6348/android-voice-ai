package com.nik.voiceassistant.data.dialer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import java.util.Locale

data class DialerContact(
    val id: String,
    val name: String,
    val phoneNumber: String,
    val normalizedDigits: String,
    val t9Signature: String
)

data class RecentCallLogEntry(
    val id: String,
    val displayName: String,
    val number: String,
    val type: Int,
    val timestampMs: Long,
    val durationSec: Int
)

data class SimAccountOption(
    val handle: PhoneAccountHandle,
    val label: String,
    val slotHint: String
)

sealed class TimelineEvent(val timestampMs: Long) {
    data class CallSummaryEvent(val meta: CallSummaryMeta) : TimelineEvent(meta.endedAt)
    data class WhatsAppEvent(val log: WhatsAppReplyLog) : TimelineEvent(log.timestampMs)
    data class PhoneLogEvent(val log: RecentCallLogEntry) : TimelineEvent(log.timestampMs)
}

/**
 * Pure T9 keypad matcher + Unified Contact Timeline builder + safe device Contacts/CallLog/SIM readers.
 */
object T9DialerLogic {

    fun toT9Digits(text: String): String = buildString {
        for (ch in text.lowercase(Locale.ENGLISH)) {
            when (ch) {
                'a', 'b', 'c' -> append('2')
                'd', 'e', 'f' -> append('3')
                'g', 'h', 'i' -> append('4')
                'j', 'k', 'l' -> append('5')
                'm', 'n', 'o' -> append('6')
                'p', 'q', 'r', 's' -> append('7')
                't', 'u', 'v' -> append('8')
                'w', 'x', 'y', 'z' -> append('9')
                in '0'..'9' -> append(ch)
            }
        }
    }

    fun normalizeDigits(number: String): String =
        number.filter { it.isDigit() }

    fun lastDigitsMatch(a: String, b: String, minDigits: Int = 7): Boolean {
        val da = normalizeDigits(a)
        val db = normalizeDigits(b)
        if (da.length < minDigits || db.length < minDigits) return da.isNotEmpty() && da == db
        return da.takeLast(minDigits) == db.takeLast(minDigits)
    }

    /**
     * Ranks contacts matching either raw name/number substrings OR numeric T9 dialpad sequences
     * (e.g., "645" matches "Nikhil" AND any number containing "645").
     */
    fun matchContacts(
        contacts: List<DialerContact>,
        rawQuery: String,
        limit: Int = 30
    ): List<DialerContact> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return contacts.take(limit)
        val qLower = q.lowercase(Locale.ENGLISH)
        val qDigits = normalizeDigits(q)
        val digitsOnlyQuery = q.all { it.isDigit() || it == '+' || it == '*' || it == '#' }

        return contacts.mapNotNull { c ->
            val nameLower = c.name.lowercase(Locale.ENGLISH)
            val score = when {
                nameLower.startsWith(qLower) -> 100
                digitsOnlyQuery && qDigits.isNotEmpty() && c.t9Signature.startsWith(qDigits) -> 95
                digitsOnlyQuery && qDigits.isNotEmpty() && c.normalizedDigits.startsWith(qDigits) -> 90
                nameLower.contains(qLower) -> 75
                digitsOnlyQuery && qDigits.isNotEmpty() && c.t9Signature.contains(qDigits) -> 70
                qDigits.isNotEmpty() && c.normalizedDigits.contains(qDigits) -> 60
                else -> 0
            }
            if (score > 0) c to score else null
        }
            .sortedWith(compareByDescending<Pair<DialerContact, Int>> { it.second }.thenBy { it.first.name.lowercase(Locale.ENGLISH) })
            .map { it.first }
            .distinctBy { "${it.name.lowercase(Locale.ENGLISH)}|${it.normalizedDigits.takeLast(10)}" }
            .take(limit)
    }

    /** Merges AI call summaries, recent device call logs, and WhatsApp auto-replies for a contact. */
    fun buildUnifiedTimeline(
        contactName: String,
        contactNumber: String,
        callSummaries: List<CallSummaryMeta>,
        waLogs: List<WhatsAppReplyLog>,
        recentLogs: List<RecentCallLogEntry>
    ): List<TimelineEvent> {
        val cleanName = contactName.trim()
        val matchedSummaries = callSummaries.filter { meta ->
            (contactNumber.isNotBlank() && !meta.callerNumber.isNullOrBlank() &&
                lastDigitsMatch(contactNumber, meta.callerNumber)) ||
                (cleanName.isNotBlank() && meta.callerLabel.equals(cleanName, ignoreCase = true))
        }
        val matchedWa = waLogs.filter { log ->
            (cleanName.isNotBlank() && (
                log.chatTitle.equals(cleanName, ignoreCase = true) ||
                    log.sender.equals(cleanName, ignoreCase = true)
                )) ||
                (contactNumber.isNotBlank() && (
                    lastDigitsMatch(contactNumber, log.chatTitle) ||
                        lastDigitsMatch(contactNumber, log.sender)
                    ))
        }
        val matchedPhoneLogs = recentLogs.filter { log ->
            (contactNumber.isNotBlank() && lastDigitsMatch(contactNumber, log.number)) ||
                (cleanName.isNotBlank() && log.displayName.equals(cleanName, ignoreCase = true))
        }
        return buildList {
            matchedSummaries.forEach { add(TimelineEvent.CallSummaryEvent(it)) }
            matchedWa.forEach { add(TimelineEvent.WhatsAppEvent(it)) }
            matchedPhoneLogs.forEach { add(TimelineEvent.PhoneLogEvent(it)) }
        }.sortedByDescending { it.timestampMs }
    }

    fun loadDeviceContacts(context: Context, maxRows: Int = 600): List<DialerContact> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val out = mutableListOf<DialerContact>()
        val seen = HashSet<String>()
        runCatching {
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                proj,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                val iId = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val iName = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val iNum = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext() && out.size < maxRows) {
                    val name = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    val num = if (iNum >= 0) c.getString(iNum)?.trim().orEmpty() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    val digits = normalizeDigits(num)
                    val dedupe = "${name.lowercase(Locale.ENGLISH)}|${digits.takeLast(10)}"
                    if (!seen.add(dedupe)) continue
                    val id = if (iId >= 0) c.getString(iId) ?: dedupe else dedupe
                    out.add(
                        DialerContact(
                            id = id,
                            name = name,
                            phoneNumber = num,
                            normalizedDigits = digits,
                            t9Signature = toT9Digits(name)
                        )
                    )
                }
            }
        }
        return out
    }

    fun loadRecentCallLogs(context: Context, limit: Int = 60): List<RecentCallLogEntry> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val out = mutableListOf<RecentCallLogEntry>()
        runCatching {
            val proj = arrayOf(
                CallLog.Calls._ID,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                proj,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                val iId = c.getColumnIndex(CallLog.Calls._ID)
                val iName = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val iNum = c.getColumnIndex(CallLog.Calls.NUMBER)
                val iType = c.getColumnIndex(CallLog.Calls.TYPE)
                val iDate = c.getColumnIndex(CallLog.Calls.DATE)
                val iDur = c.getColumnIndex(CallLog.Calls.DURATION)
                while (c.moveToNext() && out.size < limit) {
                    val number = if (iNum >= 0) c.getString(iNum)?.trim().orEmpty() else ""
                    if (number.isBlank()) continue
                    val name = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    out.add(
                        RecentCallLogEntry(
                            id = if (iId >= 0) c.getString(iId) ?: "${out.size}" else "${out.size}",
                            displayName = name.ifBlank { number },
                            number = number,
                            type = if (iType >= 0) c.getInt(iType) else CallLog.Calls.INCOMING_TYPE,
                            timestampMs = if (iDate >= 0) c.getLong(iDate) else 0L,
                            durationSec = if (iDur >= 0) c.getInt(iDur) else 0
                        )
                    )
                }
            }
        }
        return out
    }

    @SuppressLint("MissingPermission")
    fun listSimAccounts(context: Context): List<SimAccountOption> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        return runCatching {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return@runCatching emptyList()
            val accounts = tm.callCapablePhoneAccounts
            accounts.mapIndexed { idx, handle ->
                val acct = runCatching { tm.getPhoneAccount(handle) }.getOrNull()
                val label = acct?.label?.toString()?.takeIf { it.isNotBlank() } ?: "SIM ${idx + 1}"
                SimAccountOption(
                    handle = handle,
                    label = label,
                    slotHint = "SIM ${idx + 1}"
                )
            }
        }.getOrDefault(emptyList())
    }
}
