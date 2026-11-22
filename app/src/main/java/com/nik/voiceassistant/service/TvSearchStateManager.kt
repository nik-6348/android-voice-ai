package com.nik.voiceassistant.service

import android.content.Context
import android.util.Log

/**
 * Manages active TV search state, history, and remote BACK key retention.
 *
 * Provides the "Back se search result page wapas aa jaye" capability:
 * 1. When a user clicks and plays a card, the search results remain cached.
 * 2. When the user presses remote BACK while watching the video, this manager
 *    intercepts the back key and re-displays the search overlay so the user
 *    can pick another title.
 * 3. A second BACK press dismisses the overlay and clears the search state.
 */
object TvSearchStateManager {
    private const val TAG = "TvSearchStateManager"

    @Volatile
    var activeQuery: String? = null
        private set

    @Volatile
    private var cachedCards: List<TvSearchRepository.TvSearchCard> = emptyList()

    @Volatile
    var lastPlayedCard: TvSearchRepository.TvSearchCard? = null
        private set

    @Volatile
    var lastFocusedIndex: Int = 0
        private set

    @Volatile
    private var hasRestoredFromBack: Boolean = false

    @Volatile
    private var searchTimestamp: Long = 0L

    fun saveSearch(query: String, cards: List<TvSearchRepository.TvSearchCard>, focusedIndex: Int = 0) {
        activeQuery = query
        cachedCards = cards
        lastFocusedIndex = focusedIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
        hasRestoredFromBack = false
        searchTimestamp = System.currentTimeMillis()
        Log.i(TAG, "Saved search session for '$query' with ${cards.size} cards (focus: $lastFocusedIndex)")
    }

    fun recordPlayback(card: TvSearchRepository.TvSearchCard, focusedIndex: Int = 0) {
        lastPlayedCard = card
        lastFocusedIndex = focusedIndex.coerceIn(0, (cachedCards.size - 1).coerceAtLeast(0))
        Log.i(TAG, "Recorded playback for: '${card.title}' via ${card.appBadge} at index $lastFocusedIndex")
    }

    fun clear() {
        activeQuery = null
        cachedCards = emptyList()
        lastPlayedCard = null
        lastFocusedIndex = 0
        hasRestoredFromBack = false
        searchTimestamp = 0L
        Log.i(TAG, "Cleared search session")
    }

    /**
     * Intercepts remote BACK press.
     * Returns true if back action was consumed, false if normal system back should proceed.
     */
    fun handleBackPress(context: Context): Boolean {
        // Case 1: Search overlay is currently visible on screen -> BACK closes it and clears session
        if (TvSearchOverlay.isShowing()) {
            Log.i(TAG, "BACK pressed while search overlay visible -> Dismissing overlay")
            TvSearchOverlay.hide()
            clear()
            return true
        }

        // Case 2: User is watching content launched from search -> BACK re-opens search results
        if (cachedCards.isNotEmpty() && lastPlayedCard != null) {
            val elapsed = System.currentTimeMillis() - searchTimestamp
            if (elapsed > 15 * 60 * 1000L || hasRestoredFromBack) {
                clear()
                return false
            }
            Log.i(TAG, "BACK pressed while watching video -> Re-opening search results for '${activeQuery}' (${cachedCards.size} cards, focus: $lastFocusedIndex)")
            hasRestoredFromBack = true
            TvSearchOverlay.showCards(context, activeQuery ?: "Results", cachedCards, initialFocusIndex = lastFocusedIndex)
            return true
        }

        return false
    }
}
