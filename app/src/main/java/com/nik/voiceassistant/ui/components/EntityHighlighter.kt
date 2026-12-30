package com.nik.voiceassistant.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.nik.voiceassistant.data.call.CallSummaryGenerator
import com.nik.voiceassistant.data.call.CallSummaryGenerator.EntityType

/**
 * Highlights money amounts, dates/times, phone numbers, and security risk cues inline inside
 * summaries and call/chat transcripts without altering the underlying text.
 */
fun highlightEntities(text: String): AnnotatedString {
    val spans = CallSummaryGenerator.extractEntities(text)
    if (spans.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (span in spans) {
            val style = when (span.type) {
                EntityType.RISK -> SpanStyle(
                    color = Color(0xFFFF6B6B),
                    background = Color(0x33FF6B6B),
                    fontWeight = FontWeight.Bold
                )
                EntityType.AMOUNT -> SpanStyle(
                    color = Color(0xFFFFD700),
                    fontWeight = FontWeight.SemiBold
                )
                EntityType.DATE_TIME -> SpanStyle(
                    color = Color(0xFF00E5FF),
                    fontWeight = FontWeight.Medium
                )
                EntityType.PHONE -> SpanStyle(
                    color = Color(0xFFA5B4FC),
                    textDecoration = TextDecoration.Underline
                )
            }
            addStyle(style, span.start, span.endExclusive)
        }
    }
}
