package com.nik.voiceassistant.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.nik.voiceassistant.tools.JioTvChannels

/**
 * High-performance, multi-platform federated search aggregator for Android TV.
 *
 * Simultaneously queries:
 * 1. Multi-App OTT Catalog via Jio Universal Provider (Disney+ Hotstar, JioCinema, SonyLIV, Zee5, Prime Video, Netflix, Sun NXT)
 * 2. YouTube TV Candidates (Scenes, Songs, Full Videos)
 * 3. Live TV Channels (Instant 6-digit tuning)
 *
 * Results are strictly ranked by fuzzy semantic matching score + continuous learning boost.
 */
object TvSearchRepository {
    private const val TAG = "TvSearchRepository"

    data class TvSearchCard(
        val id: String,
        val title: String,
        val subtitle: String,
        val appBadge: String,
        val badgeColorHex: String,
        val posterUrl: String?,
        val type: String, // "ott", "channel", "youtube"
        val score: Double,
        val onPlay: (Context) -> Unit
    )

    /**
     * Executes federated search across all sources and returns personalized, sorted cards.
     */
    fun searchAll(context: Context, rawQuery: String): List<TvSearchCard> {
        val clean = cleanQuery(rawQuery)
        val alias = TvLearningMemoryEngine.getLearnedAlias(context, clean)
        val effectiveQuery = alias ?: clean

        Log.i(TAG, "Executing unified multi-app search for: '$rawQuery' (effective: '$effectiveQuery')")
        val cards = mutableListOf<TvSearchCard>()

        // 1. Live TV Channels Check
        val channelCards = searchLiveChannels(context, effectiveQuery)
        cards.addAll(channelCards)

        // 2. Multi-App OTT Catalog (Disney+ Hotstar, JioCinema, SonyLIV, Zee5, Prime Video, Netflix, etc.)
        val ottCards = searchJioOttCatalog(context, effectiveQuery)
        cards.addAll(ottCards)

        // 3. YouTube TV Candidates (Scenes, Songs, Full Videos)
        val ytCards = searchYouTube(context, effectiveQuery)
        cards.addAll(ytCards)

        // 4. Calculate Final Composite Score (Match Relevance + Continuous Learning Habit Boost)
        val rankedCards = cards.map { card ->
            val boost = TvLearningMemoryEngine.getPersonalizationBoost(context, card.title, card.appBadge)
            card.copy(score = card.score + boost)
        }.sortedByDescending { it.score }

        // Deduplicate cards with the exact same title & app
        val distinctCards = mutableListOf<TvSearchCard>()
        val seen = mutableSetOf<String>()
        for (c in rankedCards) {
            val key = "${c.title.lowercase().trim()}_${c.appBadge}"
            if (seen.add(key)) {
                distinctCards.add(c)
            }
        }

        Log.i(TAG, "Search completed. Found ${distinctCards.size} distinct cards (Top: '${distinctCards.firstOrNull()?.title}' via ${distinctCards.firstOrNull()?.appBadge}, score=${distinctCards.firstOrNull()?.score})")
        return distinctCards.take(18)
    }

    /**
     * Calculates fuzzy relevance matching score between user query and content title.
     * Scale: 0.0 to 1.0.
     *
     * Ensures exact content and titles always rank higher than long songs, trailers, or peripheral mentions.
     */
    fun calculateRelevanceScore(query: String, rawTitle: String): Double {
        val q = query.trim().lowercase()
        val t = rawTitle.trim().lowercase()

        if (q.isBlank() || t.isBlank()) return 0.0

        val qClean = q.replace(Regex("[^a-z0-9]"), " ").replace(Regex("\\s+"), " ").trim()
        val tClean = t.replace(Regex("[^a-z0-9]"), " ").replace(Regex("\\s+"), " ").trim()

        val qWords = qClean.split(" ").filter { it.isNotBlank() }
        val tWords = tClean.split(" ").filter { it.isNotBlank() }
        val tWordSet = tWords.toSet()

        val qWantsTrailer = qWords.contains("trailer") || qWords.contains("teaser") || qWords.contains("promo")
        val isTrailer = tWordSet.contains("trailer") || tWordSet.contains("teaser") || tWordSet.contains("promo")

        val qWantsSong = qWords.contains("song") || qWords.contains("gana") || qWords.contains("gaana") || qWords.contains("audio")
        val isSong = tWordSet.contains("song") || tWordSet.contains("songs") || tWordSet.contains("gana") || tWordSet.contains("gaana") || tWordSet.contains("audio") || tClean.contains("full video")

        // 1. Exact Match (Cleaned)
        if (tClean == qClean) return 1.0

        // 2. Exact Title Prefix (e.g. "pk: ...", "pk (2014)", "pk movie")
        if (tWords.size >= qWords.size && tWords.take(qWords.size) == qWords) {
            val penalty = when {
                isTrailer && !qWantsTrailer -> 0.20
                isSong && !qWantsSong -> 0.22
                else -> 0.0
            }
            return (0.97 - penalty).coerceAtLeast(0.65)
        }

        // 3. All query words match in title as whole words
        if (qWords.isNotEmpty() && qWords.all { tWordSet.contains(it) }) {
            val lengthPenalty = ((tWords.size - qWords.size) * 0.025).coerceAtMost(0.20)
            val penalty = when {
                isTrailer && !qWantsTrailer -> 0.15
                isSong && !qWantsSong -> 0.18
                else -> 0.0
            }
            return (0.94 - lengthPenalty - penalty).coerceIn(0.55, 0.94)
        }

        // 4. Token Dice overlap
        val matchCount = qWords.intersect(tWordSet).size
        if (matchCount > 0) {
            val dice = (2.0 * matchCount) / (qWords.size + tWords.size)
            val penalty = if (isTrailer && !qWantsTrailer) 0.10 else 0.0
            return (0.50 + dice * 0.35 - penalty).coerceIn(0.40, 0.85)
        }

        // 5. Substring check
        if (tClean.contains(qClean)) return 0.68

        return 0.35
    }

    private fun searchLiveChannels(context: Context, query: String): List<TvSearchCard> {
        val results = mutableListOf<TvSearchCard>()
        val qLower = query.lowercase().trim()

        for ((name, contentId) in JioTvChannels.DEFAULT_CHANNELS) {
            val score = calculateRelevanceScore(qLower, name)

            if (score >= 0.70) {
                val displayTitle = name.split(" ").joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
                results.add(TvSearchCard(
                    id = contentId,
                    title = displayTitle,
                    subtitle = "Live TV Channel",
                    appBadge = "Live TV",
                    badgeColorHex = "#059669", // Emerald green
                    posterUrl = null,
                    type = "channel",
                    score = score,
                    onPlay = { ctx ->
                        TvLearningMemoryEngine.recordWatch(ctx, contentId, displayTitle, "channel")
                        TvLearningMemoryEngine.recordQuerySelection(ctx, query, displayTitle, "Live TV")
                        tuneChannel(ctx, contentId)
                    }
                ))
            }
        }
        return results
    }

    private fun searchJioOttCatalog(context: Context, query: String): List<TvSearchCard> {
        val results = mutableListOf<TvSearchCard>()
        val uri = Uri.parse("content://com.jio.media.jiotvplus")

        val queryVariants = mutableListOf(query.trim())
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size >= 3) {
            queryVariants.add("${words.first()} ${words.last()}")
        }

        for (q in queryVariants) {
            try {
                val cursor = context.contentResolver.query(uri, null, null, arrayOf(q), null)
                cursor?.use { c ->
                    val titleCol = c.getColumnIndex("suggest_text_1")
                    val subtitleCol = c.getColumnIndex("suggest_text_2")
                    val imageCol = c.getColumnIndex("suggest_result_card_image")
                    val actionCol = c.getColumnIndex("suggest_intent_action")
                    val dataCol = c.getColumnIndex("suggest_intent_data")
                    val extraCol = c.getColumnIndex("suggest_intent_extra_data")
                    val queryCol = c.getColumnIndex("search_suggest_query")

                    while (c.moveToNext()) {
                        val title = if (titleCol >= 0) c.getString(titleCol) ?: "" else ""
                        val subtitle = if (subtitleCol >= 0) c.getString(subtitleCol) ?: "" else ""
                        val imageUrl = if (imageCol >= 0) c.getString(imageCol) else null
                        val action = if (actionCol >= 0) c.getString(actionCol) ?: "" else ""
                        val data = if (dataCol >= 0) c.getString(dataCol) ?: "" else ""
                        val extra = if (extraCol >= 0) c.getString(extraCol) ?: "" else ""
                        val suggestQuery = if (queryCol >= 0) c.getString(queryCol) ?: "" else ""

                        if (title.isBlank()) continue

                        // Parse contentId from action, data, or query
                        val contentId = when {
                            action.contains("/") -> action.substringAfterLast("/")
                            suggestQuery.contains("/") -> suggestQuery.substringAfterLast("/")
                            data.contains("/") -> data.substringAfterLast("/")
                            else -> title
                        }

                        // Extract app badge & color from subtitle, action, data, and extra
                        val (badge, colorHex) = parseAppBadge(subtitle, action, data, extra, title)
                        val score = calculateRelevanceScore(query, title)

                        // Avoid adding duplicates
                        if (results.none { it.id == contentId || it.title.equals(title, ignoreCase = true) }) {
                            results.add(TvSearchCard(
                                id = contentId,
                                title = title,
                                subtitle = if (subtitle.isNotBlank()) subtitle else "Movies & TV",
                                appBadge = badge,
                                badgeColorHex = colorHex,
                                posterUrl = imageUrl,
                                type = "ott",
                                score = score,
                                onPlay = { ctx ->
                                    TvLearningMemoryEngine.recordWatch(ctx, contentId, title, "ott")
                                    TvLearningMemoryEngine.recordQuerySelection(ctx, query, title, badge)
                                    playJioOttContent(ctx, contentId, title)
                                }
                            ))
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "JioTV+ catalog query failed: ${e.message}")
            }
            if (results.size >= 6) break
        }
        return results
    }

    private fun searchYouTube(context: Context, query: String): List<TvSearchCard> {
        val results = mutableListOf<TvSearchCard>()
        val candidates = mutableListOf(query.trim())
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size > 2) {
            candidates.add(words.take(2).joinToString(" "))
        }

        for (q in candidates) {
            try {
                val encoded = Uri.encode(q)
                val uri = Uri.parse("content://com.jio.yt.GLOBALSEARCH/search_suggest_query/$encoded")
                val cursor = context.contentResolver.query(uri, null, null, null, null)
                cursor?.use { c ->
                    val videoIdCol = c.getColumnIndex("videoId")
                    val text1Col = c.getColumnIndex("suggest_text_1")
                    val imageCol = c.getColumnIndex("suggest_result_card_image")
                    val intentDataCol = c.getColumnIndex("suggest_intent_data")

                    var count = 0
                    while (c.moveToNext() && count < 8) {
                        val videoId = if (videoIdCol >= 0) c.getString(videoIdCol) else null
                        val title = if (text1Col >= 0) c.getString(text1Col) ?: q else q
                        val image = if (imageCol >= 0) c.getString(imageCol) else null
                        val intentData = if (intentDataCol >= 0) c.getString(intentDataCol) else null

                        val effectiveVid = videoId
                            ?: (if (!intentData.isNullOrBlank()) Uri.parse(intentData).getQueryParameter("videoId") else null)

                        if (!effectiveVid.isNullOrBlank() && results.none { it.id == effectiveVid }) {
                            val thumbUrl = image?.takeIf { it.isNotBlank() } ?: "https://i.ytimg.com/vi/$effectiveVid/hqdefault.jpg"
                            val score = calculateRelevanceScore(query, title)

                            results.add(TvSearchCard(
                                id = effectiveVid,
                                title = title,
                                subtitle = "YouTube Video",
                                appBadge = "YouTube",
                                badgeColorHex = "#DC2626", // Iconic YouTube Red
                                posterUrl = thumbUrl,
                                type = "youtube",
                                score = score,
                                onPlay = { ctx ->
                                    TvLearningMemoryEngine.recordWatch(ctx, effectiveVid, title, "youtube")
                                    TvLearningMemoryEngine.recordQuerySelection(ctx, query, title, "YouTube")
                                    playYouTube(ctx, effectiveVid, title)
                                }
                            ))
                            count++
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "YouTube candidate search for '$q' failed: ${e.message}")
            }
            if (results.size >= 6) break
        }
        return results
    }

    fun parseAppBadge(vararg textCandidates: String?): Pair<String, String> {
        val combined = textCandidates.filterNotNull().joinToString(" ").lowercase()
        return when {
            combined.contains("hotstar") || combined.contains("disney") -> Pair("Hotstar", "#0F52BA") // Royal Blue
            combined.contains("jiocinema") || combined.contains("cinema") -> Pair("JioCinema", "#E11D48") // Rose Magenta
            combined.contains("sony") || combined.contains("liv") -> Pair("SonyLIV", "#4F46E5") // Electric Indigo
            combined.contains("zee") -> Pair("Zee5", "#0D9488") // Deep Teal
            combined.contains("prime") || combined.contains("amazon") -> Pair("Prime Video", "#0284C7") // Sky Blue
            combined.contains("netflix") -> Pair("Netflix", "#E50914") // Netflix Red
            combined.contains("sun") || combined.contains("nxt") -> Pair("Sun NXT", "#EA580C") // Orange
            combined.contains("hoichoi") -> Pair("Hoichoi", "#DC2626") // Red
            combined.contains("discovery") -> Pair("Discovery+", "#10B981") // Green
            combined.contains("apple") -> Pair("Apple TV+", "#6B7280") // Grey
            combined.contains("youtube") -> Pair("YouTube", "#DC2626") // Red
            else -> Pair("JioTV+", "#2563EB") // Blue
        }
    }

    private fun tuneChannel(context: Context, channelId: String) {
        try {
            val uri = Uri.parse("jiotvplus://$channelId?source=VA")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.jio.media.jiotvplus")
                putExtra("APP_NAME", "jiotv+")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to tune channel: ${e.message}")
        }
    }

    private fun playJioOttContent(context: Context, contentId: String, title: String) {
        try {
            val uri = Uri.parse("jiotvplus://$contentId?source=VA")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.jio.media.jiotvplus")
                putExtra("APP_NAME", "jiotv+")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
            TvPlaybackStateManager.saveGlobalContent(context, contentId, title)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to play Jio OTT content: ${e.message}")
        }
    }

    private fun playYouTube(context: Context, videoId: String, title: String) {
        try {
            val playUri = "https://www.youtube.com/watch?v=$videoId"
            val ytPkg = when {
                try { context.packageManager.getPackageInfo("io.gh.reisxd.tizentube.cobalt", 0) != null } catch (_: Exception) { false } -> "io.gh.reisxd.tizentube.cobalt"
                else -> "com.jio.yt"
            }
            val playIntent = Intent(Intent.ACTION_VIEW, Uri.parse(playUri)).apply {
                component = ComponentName(ytPkg, "dev.cobalt.app.MainActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(playIntent)
            TvPlaybackStateManager.saveYouTube(context, videoId, title)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to play YouTube direct: ${e.message}")
        }
    }

    private fun cleanQuery(rawQuery: String): String {
        var q = rawQuery.trim().lowercase()
        // Common speech recognition phonetic fixes
        q = q.replace(Regex("(?i)\\bnine\\s*x\\b"), "9x")
        q = q.replace(Regex("(?i)\\bzee\\s*ciman[a-z]*\\b"), "zee cinema")
        q = q.replace(Regex("(?i)\\bzee\\s*cinam[a-z]*\\b"), "zee cinema")
        q = q.replace(Regex("(?i)\\bchura[li]\\b"), "chudail")
        q = q.replace(Regex("(?i)\\bchude[li]\\b"), "chudail")
        q = q.replace(Regex("(?i)\\bchudi\\b"), "chudail")
        q = q.replace(Regex("(?i)\\bsuriye\\b"), "chali")
        q = q.replace(Regex("(?i)\\bsuriya[n]?\\b"), "chali")
        q = q.replace(Regex("(?i)\\bchale\\b"), "chali")
        // Strip out action verbs & commands
        q = q.replace(Regex("(?i)\\b(chalao|lagao|play|kholo|dikhao|search|dhundo|dekho|dekhna)\\b"), " ")
        // Strip out TV content type qualifiers (serials, natak, movies, etc.)
        q = q.replace(Regex("(?i)\\b(serial|natak|drama|show|shows|episode|episodes|web\\s*series|series|movie|movies|film|films|cinema|picture|video|videos|song|songs|gana|gaana|gaane|channel)\\b"), " ")
        // Strip out prepositions
        q = q.replace(Regex("(?i)\\b(pe|par|me|mein|ke|ka|ki|ko)\\b"), " ")
        return q.replace(Regex("\\s+"), " ").trim().ifBlank { rawQuery.trim() }
    }
}
