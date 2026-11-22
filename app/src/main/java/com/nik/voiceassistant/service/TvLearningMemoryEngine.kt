package com.nik.voiceassistant.service

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * Autonomous, continuous self-learning engine for Android TV.
 *
 * Automatically learns without manual configuration:
 * 1. User TV habits & watch frequency: Ranks user's preferred channels & apps higher.
 * 2. Slang / Colloquial Query Aliases: Learns custom family nicknames (e.g., "taarak mehta channel" -> Sony SAB).
 * 3. Card Click Reinforcement (CTR): Learns which OTT platforms (Hotstar, JioCinema, YouTube) user prefers for movies/series.
 * 4. Time-of-Day Contextual Patterns: Learns Morning (News/Devotional) vs Prime Time (Dramas/Cricket/Movies) preferences.
 *
 * 100% Local, zero cloud dependency, <1ms instant lookup, survives STB reboots.
 */
object TvLearningMemoryEngine {
    private const val TAG = "TvLearningMemory"
    private const val MEMORY_FILE_NAME = "tv_user_learning_memory.json"

    // --- State Models ---
    data class ContentHabit(
        val targetId: String,
        val title: String,
        val type: String, // "channel", "ott", "youtube"
        var watchCount: Int = 1,
        var lastWatchedMs: Long = System.currentTimeMillis(),
        val timeBucketCounts: MutableMap<String, Int> = mutableMapOf() // "morning", "afternoon", "prime", "night"
    )

    // In-memory thread-safe caches
    private val contentHabits = ConcurrentHashMap<String, ContentHabit>() // key: normalized targetId or title
    private val queryAliases = ConcurrentHashMap<String, String>() // normalized query -> target title/channelId
    private val appPreferences = ConcurrentHashMap<String, Int>() // "hotstar" -> 12, "jiocinema" -> 8, "youtube" -> 20

    @Volatile
    private var isLoaded = false
    private val lock = Any()

    fun init(context: Context) {
        if (isLoaded) return
        synchronized(lock) {
            if (isLoaded) return
            loadFromFile(context)
            isLoaded = true
        }
    }

    /**
     * Determines current time-of-day bucket.
     */
    private fun currentTimeBucket(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 6..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..22 -> "prime"
            else -> "night"
        }
    }

    /**
     * Records that the user tuned to or watched a specific channel or video.
     */
    fun recordWatch(context: Context, targetId: String, title: String, type: String) {
        init(context)
        val key = title.trim().lowercase()
        val bucket = currentTimeBucket()
        val now = System.currentTimeMillis()

        val habit = contentHabits.getOrPut(key) {
            ContentHabit(targetId = targetId, title = title, type = type, watchCount = 0, lastWatchedMs = now)
        }
        habit.watchCount += 1
        habit.lastWatchedMs = now
        habit.timeBucketCounts[bucket] = (habit.timeBucketCounts[bucket] ?: 0) + 1

        Log.i(TAG, "Recorded watch: '$title' ($type). Total watches: ${habit.watchCount}, bucket: $bucket")
        saveToFileAsync(context)
    }

    /**
     * Learns an alias mapping when a user query results in playing a specific target.
     * E.g. Query "taarak mehta channel" -> "Sony SAB"
     */
    fun recordQuerySelection(context: Context, rawQuery: String, selectedTitle: String, appName: String) {
        init(context)
        val cleanQuery = rawQuery.trim().lowercase()
            .replace(Regex("(?i)\\b(chalao|lagao|play|kholo|dikhao|channel|search|dekhna|movie|film)\\b"), "")
            .trim()

        if (cleanQuery.length >= 3 && !selectedTitle.equals(cleanQuery, ignoreCase = true)) {
            queryAliases[cleanQuery] = selectedTitle
            Log.i(TAG, "Learned alias: '$cleanQuery' -> '$selectedTitle'")
        }

        // Increment app preference (e.g. YouTube vs Hotstar)
        val appKey = appName.trim().lowercase()
        if (appKey.isNotBlank()) {
            val count = (appPreferences[appKey] ?: 0) + 1
            appPreferences[appKey] = count
            Log.i(TAG, "Incremented app preference for '$appKey': $count")
        }

        saveToFileAsync(context)
    }

    /**
     * Checks if the user has an existing learned alias for this query.
     */
    fun getLearnedAlias(context: Context, rawQuery: String): String? {
        init(context)
        val cleanQuery = rawQuery.trim().lowercase()
            .replace(Regex("(?i)\\b(chalao|lagao|play|kholo|dikhao|channel|search|dekhna|movie|film)\\b"), "")
            .trim()

        return queryAliases[cleanQuery] ?: queryAliases.entries.firstOrNull { (k, _) ->
            cleanQuery.contains(k) || k.contains(cleanQuery)
        }?.value
    }

    /**
     * Calculates a personalization boost score for a candidate card based on:
     * 1. Frequency (how often watched)
     * 2. Recency (recent watches boosted)
     * 3. Time-of-day alignment (morning vs prime)
     * 4. App preference (Hotstar vs YouTube)
     */
    fun getPersonalizationBoost(context: Context, title: String, appName: String): Double {
        init(context)
        var boost = 0.0
        val key = title.trim().lowercase()
        val habit = contentHabits[key]

        if (habit != null) {
            // Frequency boost (up to +0.30 for 10+ watches)
            val freqBoost = (habit.watchCount * 0.03).coerceAtMost(0.30)
            boost += freqBoost

            // Time-of-day boost (if watched during this bucket before)
            val currentBucket = currentTimeBucket()
            val bucketCount = habit.timeBucketCounts[currentBucket] ?: 0
            if (bucketCount > 0) {
                boost += 0.15
            }

            // Recency boost: watched in last 48 hours
            val ageHours = (System.currentTimeMillis() - habit.lastWatchedMs) / (1000 * 3600)
            if (ageHours < 48) {
                boost += 0.10
            }
        }

        // App preference boost (e.g. user watches Hotstar 80% of the time)
        val appCount = appPreferences[appName.trim().lowercase()] ?: 0
        if (appCount > 5) {
            boost += 0.10
        }

        return boost
    }

    /**
     * Returns the user's top-watched Live TV channels for generic queries like "news" or "cricket".
     */
    fun getTopFrequentChannels(context: Context, limit: Int = 5): List<String> {
        init(context)
        return contentHabits.values
            .filter { it.type == "channel" }
            .sortedByDescending { it.watchCount }
            .take(limit)
            .map { it.title }
    }

    // --- Persistence (Local JSON) ---

    private fun loadFromFile(context: Context) {
        val file = File(context.filesDir, MEMORY_FILE_NAME)
        if (!file.exists()) return

        try {
            val jsonStr = file.readText()
            val root = JSONObject(jsonStr)

            // 1. Habits
            val habitsObj = root.optJSONObject("habits")
            if (habitsObj != null) {
                val keys = habitsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val hObj = habitsObj.getJSONObject(k)
                    val habit = ContentHabit(
                        targetId = hObj.optString("targetId", ""),
                        title = hObj.optString("title", k),
                        type = hObj.optString("type", "content"),
                        watchCount = hObj.optInt("watchCount", 1),
                        lastWatchedMs = hObj.optLong("lastWatchedMs", System.currentTimeMillis())
                    )
                    val bObj = hObj.optJSONObject("buckets")
                    if (bObj != null) {
                        val bKeys = bObj.keys()
                        while (bKeys.hasNext()) {
                            val bKey = bKeys.next()
                            habit.timeBucketCounts[bKey] = bObj.getInt(bKey)
                        }
                    }
                    contentHabits[k] = habit
                }
            }

            // 2. Aliases
            val aliasesObj = root.optJSONObject("aliases")
            if (aliasesObj != null) {
                val aKeys = aliasesObj.keys()
                while (aKeys.hasNext()) {
                    val ak = aKeys.next()
                    queryAliases[ak] = aliasesObj.getString(ak)
                }
            }

            // 3. App preferences
            val appsObj = root.optJSONObject("apps")
            if (appsObj != null) {
                val appKeys = appsObj.keys()
                while (appKeys.hasNext()) {
                    val apk = appKeys.next()
                    appPreferences[apk] = appsObj.getInt(apk)
                }
            }

            Log.i(TAG, "Loaded learning memory: ${contentHabits.size} habits, ${queryAliases.size} aliases, ${appPreferences.size} app prefs")
        } catch (e: Exception) {
            Log.w(TAG, "Error loading learning memory: ${e.message}")
        }
    }

    private fun saveToFileAsync(context: Context) {
        Thread {
            synchronized(lock) {
                try {
                    val root = JSONObject()

                    // Habits
                    val habitsObj = JSONObject()
                    for ((k, habit) in contentHabits) {
                        val hObj = JSONObject().apply {
                            put("targetId", habit.targetId)
                            put("title", habit.title)
                            put("type", habit.type)
                            put("watchCount", habit.watchCount)
                            put("lastWatchedMs", habit.lastWatchedMs)
                            val bObj = JSONObject()
                            for ((bKey, bCount) in habit.timeBucketCounts) {
                                bObj.put(bKey, bCount)
                            }
                            put("buckets", bObj)
                        }
                        habitsObj.put(k, hObj)
                    }
                    root.put("habits", habitsObj)

                    // Aliases
                    val aliasesObj = JSONObject()
                    for ((ak, target) in queryAliases) {
                        aliasesObj.put(ak, target)
                    }
                    root.put("aliases", aliasesObj)

                    // Apps
                    val appsObj = JSONObject()
                    for ((apk, count) in appPreferences) {
                        appsObj.put(apk, count)
                    }
                    root.put("apps", appsObj)

                    val file = File(context.filesDir, MEMORY_FILE_NAME)
                    file.writeText(root.toString())
                } catch (e: Exception) {
                    Log.w(TAG, "Error saving learning memory: ${e.message}")
                }
            }
        }.start()
    }
}
