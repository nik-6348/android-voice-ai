package com.nik.voiceassistant.data.dialer

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.BlockedNumberContract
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
    val t9Signature: String,
    val starred: Boolean = false
)

data class RecentCallLogEntry(
    val id: String,
    val displayName: String,
    val number: String,
    val type: Int,
    val timestampMs: Long,
    val durationSec: Int
)

data class GroupedRecentCall(
    val latest: RecentCallLogEntry,
    val count: Int,
    val dateBucket: String,
    val entryIds: List<String> = listOf(latest.id)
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

    /**
     * True if [label] is empty, "Unknown", or just repeats the raw digits of [number]
     * (so Telecom/CallLog raw-number placeholders don't shadow a saved Contact display name).
     */
    fun isNumericLabel(label: String?, number: String?): Boolean {
        val clean = label?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("Unknown", ignoreCase = true)) return true
        val lDigits = normalizeDigits(clean)
        if (lDigits.isEmpty()) return false
        val nDigits = normalizeDigits(number.orEmpty())
        if (nDigits.isEmpty()) return clean.all { it.isDigit() || it in "+-() " }
        if (lDigits == nDigits) return true
        return lDigits.length >= 7 && nDigits.length >= 7 && lDigits.takeLast(10) == nDigits.takeLast(10)
    }

    /** Generates normalized lookup variants for India / E.164 / local numbers (exact, 10-digit, +91, 0). */
    fun buildPhoneLookupCandidates(rawNumber: String?): List<String> {
        val clean = rawNumber?.trim().orEmpty()
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        out.add(clean)
        val digits = normalizeDigits(clean)
        if (digits.isNotEmpty()) out.add(digits)
        if (digits.length >= 10) {
            val last10 = digits.takeLast(10)
            out.add(last10)
            out.add("+91$last10")
            out.add("0$last10")
        }
        return out.toList()
    }

    /**
     * Resolves a saved Contact display name for [rawNumber], handling `+91`, `0`, formatted spaces,
     * and raw 10-digit variations reliably on any device.
     */
    fun resolveContactName(context: Context, rawNumber: String?): String? {
        if (rawNumber.isNullOrBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val candidates = buildPhoneLookupCandidates(rawNumber)
        for (candidate in candidates) {
            val hit = runCatching {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(candidate))
                context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.trim()?.takeIf { it.isNotBlank() } else null
                }
            }.getOrNull()
            if (!hit.isNullOrBlank() && !isNumericLabel(hit, rawNumber)) return hit
        }
        // Fallback: normalized suffix comparison across ContactsContract Phone table
        val targetDigits = normalizeDigits(rawNumber)
        if (targetDigits.length < 4) return null
        return runCatching {
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)?.use { c ->
                val iName = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val iNum = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val name = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    val num = if (iNum >= 0) c.getString(iNum)?.trim().orEmpty() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    if (lastDigitsMatch(targetDigits, num, minDigits = 10) ||
                        (targetDigits.length < 10 && normalizeDigits(num) == targetDigits)
                    ) {
                        return@runCatching name
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun buildPhoneToNameIndex(context: Context): Map<String, String> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyMap()
        }
        val exact = HashMap<String, String>()
        val suffix10 = HashMap<String, String>()
        runCatching {
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)?.use { c ->
                val iName = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val iNum = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val name = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    val num = if (iNum >= 0) c.getString(iNum)?.trim().orEmpty() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    val digits = normalizeDigits(num)
                    if (digits.isNotEmpty()) {
                        exact.putIfAbsent(digits, name)
                        if (digits.length >= 10) {
                            suffix10.putIfAbsent(digits.takeLast(10), name)
                        }
                    }
                }
            }
        }
        if (suffix10.isEmpty()) return exact
        return HashMap<String, String>(suffix10.size + exact.size).apply {
            putAll(suffix10)
            putAll(exact)
        }
    }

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
        val qTerms = qLower.split(Regex("\\s+")).filter { it.isNotBlank() }
        val qDigits = normalizeDigits(q)
        val digitsOnlyQuery = q.all { it.isDigit() || it in "+*#-() " }

        return contacts.mapNotNull { c ->
            val nameLower = c.name.lowercase(Locale.ENGLISH)
            val allTermsHit = qTerms.size > 1 && qTerms.all { nameLower.contains(it) }
            val score = when {
                nameLower.startsWith(qLower) -> 100
                digitsOnlyQuery && qDigits.isNotEmpty() && c.t9Signature.startsWith(qDigits) -> 95
                digitsOnlyQuery && qDigits.isNotEmpty() && c.normalizedDigits.startsWith(qDigits) -> 90
                nameLower.contains(qLower) -> 78
                allTermsHit -> 72
                digitsOnlyQuery && qDigits.isNotEmpty() && c.t9Signature.contains(qDigits) -> 70
                qDigits.isNotEmpty() && c.normalizedDigits.contains(qDigits) -> 65
                qDigits.length >= 4 && c.normalizedDigits.takeLast(10).contains(qDigits) -> 62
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

    /** Groups consecutive calls to/from the same number within the same day bucket like Google Phone. */
    fun groupRecentCalls(logs: List<RecentCallLogEntry>, nowMs: Long = System.currentTimeMillis()): List<GroupedRecentCall> {
        if (logs.isEmpty()) return emptyList()
        val calNow = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayYear = calNow.get(java.util.Calendar.YEAR)
        val todayDay = calNow.get(java.util.Calendar.DAY_OF_YEAR)

        fun bucketFor(ts: Long): String {
            val c = java.util.Calendar.getInstance().apply { timeInMillis = ts }
            val y = c.get(java.util.Calendar.YEAR)
            val d = c.get(java.util.Calendar.DAY_OF_YEAR)
            return when {
                y == todayYear && d == todayDay -> "Today"
                y == todayYear && d == todayDay - 1 -> "Yesterday"
                else -> "Earlier"
            }
        }

        val out = mutableListOf<GroupedRecentCall>()
        for (entry in logs) {
            val bucket = bucketFor(entry.timestampMs)
            val last = out.lastOrNull()
            if (last != null && last.dateBucket == bucket &&
                lastDigitsMatch(last.latest.number, entry.number) &&
                last.latest.type == entry.type
            ) {
                out[out.lastIndex] = last.copy(
                    count = last.count + 1,
                    entryIds = last.entryIds + entry.id
                )
            } else {
                out.add(GroupedRecentCall(latest = entry, count = 1, dateBucket = bucket, entryIds = listOf(entry.id)))
            }
        }
        return out
    }

    fun formatDurationShort(durationSec: Int): String {
        if (durationSec <= 0) return "0s"
        val hrs = durationSec / 3600
        val mins = (durationSec % 3600) / 60
        val secs = durationSec % 60
        return when {
            hrs > 0 -> "${hrs}h ${mins}m"
            mins > 0 -> if (secs > 0) "${mins}m ${secs}s" else "${mins}m"
            else -> "${secs}s"
        }
    }

    fun hasWriteCallLogPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** Deletes specific CallLog rows by `_id`, returning deleted row count. */
    fun deleteCallLogsByIds(context: Context, ids: List<String>): Int {
        if (ids.isEmpty() || !hasWriteCallLogPermission(context)) return -1
        var total = 0
        runCatching {
            val resolver = context.contentResolver
            for (chunk in ids.distinct().chunked(200)) {
                val placeholders = chunk.joinToString(",") { "?" }
                total += resolver.delete(
                    CallLog.Calls.CONTENT_URI,
                    "${CallLog.Calls._ID} IN ($placeholders)",
                    chunk.toTypedArray()
                )
            }
        }
        return total
    }

    /** Deletes every CallLog entry matching [rawNumber] safely using normalized suffix matching. */
    fun deleteCallLogsForNumber(context: Context, rawNumber: String, allLogs: List<RecentCallLogEntry>): Int {
        val matchingIds = allLogs
            .filter { lastDigitsMatch(it.number, rawNumber) }
            .map { it.id }
        return deleteCallLogsByIds(context, matchingIds)
    }

    /** Clears the entire device CallLog table (requires user confirmation in UI first). */
    fun clearAllCallLogs(context: Context): Int {
        if (!hasWriteCallLogPermission(context)) return -1
        return runCatching {
            context.contentResolver.delete(CallLog.Calls.CONTENT_URI, null, null)
        }.getOrDefault(0)
    }

    fun isNumberBlockedOnDevice(context: Context, rawNumber: String): Boolean {
        if (rawNumber.isBlank()) return false
        return runCatching {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(context)) return false
            BlockedNumberContract.isBlocked(context, rawNumber)
        }.getOrDefault(false)
    }

    fun setNumberBlockedOnDevice(context: Context, rawNumber: String, block: Boolean): Boolean {
        if (rawNumber.isBlank()) return false
        return runCatching {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(context)) return false
            if (block) {
                val values = ContentValues().apply {
                    put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, rawNumber)
                }
                context.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, values) != null
            } else {
                BlockedNumberContract.unblock(context, rawNumber) > 0
            }
        }.getOrDefault(false)
    }

    fun loadDeviceContacts(context: Context, maxRows: Int = 5000): List<DialerContact> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val out = mutableListOf<DialerContact>()
        val seen = HashSet<String>()
        runCatching {
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.STARRED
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
                val iStar = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
                while (c.moveToNext() && out.size < maxRows) {
                    val name = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    val num = if (iNum >= 0) c.getString(iNum)?.trim().orEmpty() else ""
                    if (name.isBlank() || num.isBlank()) continue
                    val digits = normalizeDigits(num)
                    val dedupe = "${name.lowercase(Locale.ENGLISH)}|${digits.takeLast(10)}"
                    if (!seen.add(dedupe)) continue
                    val id = if (iId >= 0) c.getString(iId) ?: dedupe else dedupe
                    val starred = iStar >= 0 && c.getInt(iStar) == 1
                    out.add(
                        DialerContact(
                            id = id,
                            name = name,
                            phoneNumber = num,
                            normalizedDigits = digits,
                            t9Signature = toT9Digits(name),
                            starred = starred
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
        val contactByDigits = buildPhoneToNameIndex(context)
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
                    val cachedName = if (iName >= 0) c.getString(iName)?.trim().orEmpty() else ""
                    val digits = normalizeDigits(number)
                    val liveContactName = if (digits.isNotEmpty()) {
                        contactByDigits[digits] ?: if (digits.length >= 10) contactByDigits[digits.takeLast(10)] else null
                    } else null
                    val resolvedName = when {
                        !liveContactName.isNullOrBlank() && isNumericLabel(cachedName, number) -> liveContactName
                        !isNumericLabel(cachedName, number) -> cachedName
                        !liveContactName.isNullOrBlank() -> liveContactName
                        else -> number
                    }
                    out.add(
                        RecentCallLogEntry(
                            id = if (iId >= 0) c.getString(iId) ?: "${out.size}" else "${out.size}",
                            displayName = resolvedName.ifBlank { number },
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
