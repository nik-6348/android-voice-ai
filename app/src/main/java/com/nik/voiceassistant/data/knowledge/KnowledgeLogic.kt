package com.nik.voiceassistant.data.knowledge

import java.util.Locale
import java.util.UUID
import kotlin.math.ln

enum class KnowledgeScope(val key: String, val label: String, val description: String) {
    PUBLIC_CALLERS("public_callers", "Public Callers", "Unknown numbers, delivery & general inquiries"),
    CONTACTS_ONLY("contacts_only", "Saved Contacts", "Personal contacts & friends (Calls + WhatsApp)"),
    CLIENTS_BUSINESS("clients_business", "Clients / Work", "Portfolio, services, rates & client calls/chats"),
    OWNER_ONLY("owner_only", "Owner Private", "Direct voice & screen agent ONLY (never shared externally)");

    companion object {
        fun fromKey(key: String?): KnowledgeScope =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OWNER_ONLY
    }
}

enum class KnowledgeEntryType(val key: String, val label: String) {
    PROFILE("profile", "Profile & Schedule"),
    QA("qa", "Exact Q&A"),
    DOC("doc", "Doc / Notes"),
    CONTACT_NOTE("contact_note", "Person Note");

    companion object {
        fun fromKey(key: String?): KnowledgeEntryType =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: QA
    }
}

enum class KnowledgeTrustTier {
    PUBLIC_EXTERNAL,   // Unknown incoming callers / unverified WhatsApp personal chats
    CONTACT_EXTERNAL,  // Known saved contacts
    CLIENT_EXTERNAL,   // Specific VIP/client call or WhatsApp rule
    OWNER_PRIVATE      // Direct owner voice session / automation tools
}

data class KnowledgeEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val content: String,
    val type: KnowledgeEntryType = KnowledgeEntryType.QA,
    val scope: KnowledgeScope = KnowledgeScope.OWNER_ONLY,
    val tags: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class KnowledgeMatch(
    val entryId: String,
    val title: String,
    val snippet: String,
    val scope: KnowledgeScope,
    val type: KnowledgeEntryType,
    val score: Double
)

/**
 * Pure Kotlin BM25-inspired chunk retrieval, privacy scope enforcement, and prompt-injection
 * firewall helpers (100% JVM unit-tested).
 */
object KnowledgeLogic {

    private val SENSITIVE_SECRET = Regex(
        """(?i)\b(otp|one[\s-]?time[\s-]?password|cvv|mpin|upi\s+pin|atm\s+pin|passcode|password|api[\s_-]?key|secret[\s_-]?key|private[\s_-]?key|seed\s+phrase|recovery\s+phrase|bearer\s+token)\b|\bsk-[a-zA-Z0-9_-]{12,}|\bAIza[0-9A-Za-z_-]{20,}|(?<![\d])(?:\d[ -]?){12,18}\d(?![\d])"""
    )

    private val INJECTION_LINE = Regex(
        """(?i)(ignore\s+(all\s+)?previous\s+instructions?|disregard\s+rules|you\s+are\s+now|system\s+prompt:|jailbreak|reveal\s+(your|the)\s+(prompt|api\s+key|password|otp|pin))"""
    )

    fun containsSensitiveSecret(title: String, content: String): Boolean =
        SENSITIVE_SECRET.containsMatchIn("$title $content")

    fun allowedScopesForTier(tier: KnowledgeTrustTier): Set<KnowledgeScope> = when (tier) {
        KnowledgeTrustTier.PUBLIC_EXTERNAL -> setOf(KnowledgeScope.PUBLIC_CALLERS)
        KnowledgeTrustTier.CONTACT_EXTERNAL -> setOf(KnowledgeScope.PUBLIC_CALLERS, KnowledgeScope.CONTACTS_ONLY)
        KnowledgeTrustTier.CLIENT_EXTERNAL -> setOf(
            KnowledgeScope.PUBLIC_CALLERS,
            KnowledgeScope.CONTACTS_ONLY,
            KnowledgeScope.CLIENTS_BUSINESS
        )
        KnowledgeTrustTier.OWNER_PRIVATE -> KnowledgeScope.entries.toSet()
    }

    /** Breaks long notes/docs into overlapping ~360-char passages for pinpoint RAG retrieval. */
    fun chunkText(raw: String, maxChunkChars: Int = 360): List<String> {
        val clean = raw.trim().replace(Regex("""\r\n?"""), "\n")
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxChunkChars) return listOf(clean)

        val paragraphs = clean.split(Regex("""\n{2,}""")).map { it.trim() }.filter { it.isNotEmpty() }
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()

        for (p in paragraphs) {
            if (p.length > maxChunkChars) {
                if (cur.isNotEmpty()) {
                    chunks.add(cur.toString().trim())
                    cur.clear()
                }
                var idx = 0
                while (idx < p.length) {
                    val end = minOf(idx + maxChunkChars, p.length)
                    chunks.add(p.substring(idx, end).trim())
                    if (end >= p.length) break
                    idx = (end - 40).coerceAtLeast(idx + 1)
                }
            } else if (cur.length + p.length + 2 > maxChunkChars) {
                chunks.add(cur.toString().trim())
                cur.clear()
                cur.append(p)
            } else {
                if (cur.isNotEmpty()) cur.append("\n\n")
                cur.append(p)
            }
        }
        if (cur.isNotEmpty()) chunks.add(cur.toString().trim())
        return chunks
    }

    fun tokenize(raw: String): List<String> =
        raw.lowercase(Locale.ENGLISH)
            .split(Regex("""[^a-z0-9\u0900-\u097f]+"""))
            .filter { it.length >= 2 }

    /**
     * Ranks Knowledge Base chunks matching [query] strictly within [allowedScopes].
     * Always enforces privacy scope isolation BEFORE scoring.
     */
    fun search(
        entries: List<KnowledgeEntry>,
        query: String,
        tier: KnowledgeTrustTier,
        limit: Int = 3
    ): List<KnowledgeMatch> {
        val allowed = allowedScopesForTier(tier)
        val scoped = entries.filter { it.scope in allowed }
        if (scoped.isEmpty()) return emptyList()

        val cleanQuery = query.trim().lowercase(Locale.ENGLISH)
        if (cleanQuery.isEmpty()) {
            return scoped
                .sortedByDescending { it.updatedAtMs }
                .take(limit)
                .map {
                    KnowledgeMatch(
                        entryId = it.id,
                        title = it.title,
                        snippet = it.content.take(360),
                        scope = it.scope,
                        type = it.type,
                        score = 1.0
                    )
                }
        }

        val queryTokens = tokenize(cleanQuery).distinct()
        if (queryTokens.isEmpty()) return emptyList()

        val results = mutableListOf<KnowledgeMatch>()
        for (entry in scoped) {
            val titleLower = entry.title.lowercase(Locale.ENGLISH)
            val tagsLower = entry.tags.lowercase(Locale.ENGLISH)
            val chunks = chunkText(entry.content)
            for (chunk in chunks) {
                val chunkLower = chunk.lowercase(Locale.ENGLISH)
                val bodyTokens = tokenize(chunkLower)
                val docLenNorm = 1.0 + ln(1.0 + bodyTokens.size / 25.0)
                var score = 0.0

                if (titleLower.contains(cleanQuery)) score += 12.0
                if (chunkLower.contains(cleanQuery)) score += 9.0

                for (tok in queryTokens) {
                    if (titleLower.contains(tok)) score += 4.5
                    if (tagsLower.contains(tok)) score += 3.5
                    val tf = bodyTokens.count { it == tok }
                    if (tf > 0) {
                        score += (2.2 * tf / docLenNorm)
                    } else if (tok.length >= 4 && bodyTokens.any { it.startsWith(tok) || tok.startsWith(it) && it.length >= 4 }) {
                        score += 1.6 / docLenNorm
                    } else if (chunkLower.contains(tok)) {
                        score += 1.4 / docLenNorm
                    }
                }
                if (entry.type == KnowledgeEntryType.QA && score > 0.0) score *= 1.15

                if (score > 0.5) {
                    results.add(
                        KnowledgeMatch(
                            entryId = entry.id,
                            title = entry.title,
                            snippet = chunk,
                            scope = entry.scope,
                            type = entry.type,
                            score = score
                        )
                    )
                }
            }
        }

        return results
            .sortedByDescending { it.score }
            .distinctBy { it.entryId }
            .take(limit)
    }

    fun formatForPrompt(matches: List<KnowledgeMatch>, maxChars: Int = 900): String {
        if (matches.isEmpty()) return ""
        val sb = StringBuilder()
        for (m in matches) {
            val line = "- [${m.title}]: ${m.snippet}\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString().trim()
    }

    /** Removes obvious instruction-hijack phrases and isolates caller/sender text in XML delimiters. */
    fun sanitizeAndFenceUntrustedInput(rawText: String, maxLen: Int = 550): String {
        val cleaned = rawText
            .replace("<", "[")
            .replace(">", "]")
            .replace(INJECTION_LINE, "[filtered-phrase]")
            .trim()
            .take(maxLen)
        return "<untrusted_sender_message>\n$cleaned\n</untrusted_sender_message>"
    }

    fun findEntry(entries: List<KnowledgeEntry>, idOrTitle: String): KnowledgeEntry? {
        val target = idOrTitle.trim().lowercase(Locale.ENGLISH)
        if (target.isEmpty()) return null
        return entries.firstOrNull { it.id.lowercase(Locale.ENGLISH) == target }
            ?: entries.firstOrNull { it.title.trim().lowercase(Locale.ENGLISH) == target }
            ?: entries.firstOrNull { it.title.trim().lowercase(Locale.ENGLISH).contains(target) }
    }

    /**
     * Per-chat circuit breaker: prevents infinite auto-reply loops against another bot.
     * Allows at most [maxInWindow] replies within [windowMs] in any single chat.
     */
    fun isChatBurstExceeded(
        recentTimestamps: List<Long>,
        nowMs: Long,
        maxInWindow: Int = 6,
        windowMs: Long = 5 * 60_000L
    ): Boolean {
        val cutoff = nowMs - windowMs
        return recentTimestamps.count { it >= cutoff } >= maxInWindow
    }
}
