package com.nik.voiceassistant.data.context

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight, privacy-safe Android Calendar reader.
 * Reads ONLY ongoing / upcoming non-all-day events within the next 6 hours (when `READ_CALENDAR`
 * is granted) so Shiv knows when the owner is busy in a meeting without storing event history.
 */
object CalendarContextProvider {

    data class CalendarEventSummary(
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val isOngoing: Boolean
    )

    data class AvailabilitySnapshot(
        val hasPermission: Boolean = false,
        val activeEvent: CalendarEventSummary? = null,
        val nextEvent: CalendarEventSummary? = null,
        val upcomingToday: List<CalendarEventSummary> = emptyList()
    )

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun readSnapshot(context: Context, nowMs: Long = System.currentTimeMillis()): AvailabilitySnapshot {
        if (!hasPermission(context)) return AvailabilitySnapshot(hasPermission = false)
        val windowStart = nowMs - 60_000L
        val windowEnd = nowMs + 12L * 60 * 60_000L
        val events = mutableListOf<CalendarEventSummary>()

        runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, windowStart)
            ContentUris.appendId(builder, windowEnd)
            val projection = arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY
            )
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                val iTitle = c.getColumnIndex(CalendarContract.Instances.TITLE)
                val iBegin = c.getColumnIndex(CalendarContract.Instances.BEGIN)
                val iEnd = c.getColumnIndex(CalendarContract.Instances.END)
                val iAllDay = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                while (c.moveToNext() && events.size < 12) {
                    val allDay = iAllDay >= 0 && c.getInt(iAllDay) == 1
                    if (allDay) continue
                    val title = if (iTitle >= 0) c.getString(iTitle)?.trim().orEmpty() else ""
                    if (title.isBlank()) continue
                    val begin = if (iBegin >= 0) c.getLong(iBegin) else 0L
                    val end = if (iEnd >= 0) c.getLong(iEnd) else 0L
                    if (end <= nowMs) continue
                    val ongoing = begin <= nowMs && end > nowMs
                    events.add(
                        CalendarEventSummary(
                            title = title.take(80),
                            startMs = begin,
                            endMs = end,
                            isOngoing = ongoing
                        )
                    )
                }
            }
        }

        val active = events.firstOrNull { it.isOngoing }
        val next = events.firstOrNull { !it.isOngoing && it.startMs > nowMs }
        return AvailabilitySnapshot(
            hasPermission = true,
            activeEvent = active,
            nextEvent = next,
            upcomingToday = events.take(5)
        )
    }

    /** Formats a single-line availability hint for Call / WhatsApp system prompts. */
    fun formatPromptContext(snapshot: AvailabilitySnapshot, nowMs: Long = System.currentTimeMillis()): String {
        if (!snapshot.hasPermission) return ""
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        snapshot.activeEvent?.let { active ->
            return "LIVE CALENDAR STATUS: Owner is currently in a meeting (\"${active.title}\") until ${fmt.format(Date(active.endMs))}."
        }
        val next = snapshot.nextEvent
        if (next != null && next.startMs - nowMs <= 90 * 60_000L) {
            return "LIVE CALENDAR STATUS: Owner is free right now; next event \"${next.title}\" starts at ${fmt.format(Date(next.startMs))}."
        }
        return ""
    }

    fun currentPromptContext(context: Context): String =
        formatPromptContext(readSnapshot(context))
}
