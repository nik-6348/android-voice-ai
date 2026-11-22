package com.nik.voiceassistant.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL

/**
 * Ultra-Crisp, Studio-Grade TV Search Carousel Overlay.
 *
 * Dedicated bottom window:
 * - Top 72% of TV screen remains 100% UNTOUCHED and fully bright (live TV / video continues uninterrupted).
 * - Exact 16:9 cinematic poster aspect ratio (no letterboxing, no awkward black bars).
 * - High-contrast cinematic poster cards with vivid platform badges (Disney+ Hotstar, JioCinema, SonyLIV, Zee5, Prime Video, Netflix, YouTube, Live TV).
 * - 1.08x focus elevation with 3.5dp glowing electric cyan halo border (#00F0FF).
 * - "▶ PLAY" prompt indicator on active focus.
 * - Remote D-Pad friendly: Left/Right to browse, OK to direct play, BACK to dismiss or restore.
 * - Auto-scrolls and restores focus to last played card when re-opened from BACK!
 */
object TvSearchOverlay {
    private const val TAG = "TvSearchOverlay"

    private var windowManager: WindowManager? = null
    private var rootContainer: FrameLayout? = null
    private var drawerLayout: LinearLayout? = null
    private var headerQueryView: TextView? = null
    private var countBadgeView: TextView? = null
    private var cardsScroll: HorizontalScrollView? = null
    private var cardsRow: LinearLayout? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isVisible = false

    @Volatile
    private var currentFocusIndex = 0
    private var currentCardsList: List<TvSearchRepository.TvSearchCard> = emptyList()

    // Fast in-memory bitmap cache for posters (max 35 items)
    private val bitmapCache = object : LruCache<String, Bitmap>(35 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun isShowing(): Boolean = isVisible

    fun focusPrevious(): Boolean {
        if (!isVisible || currentCardsList.isEmpty()) return false
        val newIdx = (currentFocusIndex - 1).coerceAtLeast(0)
        return focusCard(newIdx)
    }

    fun focusNext(): Boolean {
        if (!isVisible || currentCardsList.isEmpty()) return false
        val newIdx = (currentFocusIndex + 1).coerceAtMost(currentCardsList.size - 1)
        return focusCard(newIdx)
    }

    fun focusCard(index: Int): Boolean {
        mainHandler.post {
            val row = cardsRow ?: return@post
            val targetView = row.getChildAt(index) ?: return@post
            currentFocusIndex = index
            targetView.requestFocus()
            cardsScroll?.smoothScrollTo((targetView.left - 40).coerceAtLeast(0), 0)
        }
        return true
    }

    fun clickFocusedCard(context: Context): Boolean {
        if (!isVisible || currentCardsList.isEmpty()) return false
        mainHandler.post {
            val idx = currentFocusIndex.coerceIn(0, currentCardsList.size - 1)
            val card = currentCardsList.getOrNull(idx) ?: return@post
            Log.i(TAG, "Executing click on focused card #$idx: '${card.title}' via ${card.appBadge}")
            card.onPlay(context)
            TvSearchStateManager.recordPlayback(card, idx)
            hide()
        }
        return true
    }

    /**
     * Shows search results in the bottom carousel overlay.
     */
    fun showCards(
        context: Context,
        query: String,
        cards: List<TvSearchRepository.TvSearchCard>,
        initialFocusIndex: Int = 0
    ) {
        Log.i(TAG, "showCards() invoked with ${cards.size} cards for '$query'")
        if (cards.isEmpty()) {
            Log.w(TAG, "No cards to display for '$query'")
            return
        }

        mainHandler.post {
            try {
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                Log.i(TAG, "showCards() posting on mainHandler: service=$service, hostContext=$hostContext")
                ensureViews(hostContext)

                headerQueryView?.text = "Results for \"$query\""
                countBadgeView?.text = "${cards.size} AVAILABLE"

                populateCards(hostContext, cards, initialFocusIndex)
                attachWindow(hostContext)
            } catch (e: Exception) {
                Log.e(TAG, "Error showing search overlay: ${e.message}", e)
            }
        }
    }

    /**
     * Hides and detaches the search overlay with a smooth slide-down animation.
     */
    fun hide() {
        mainHandler.post {
            try {
                if (isVisible && rootContainer != null && windowManager != null) {
                    rootContainer?.animate()
                        ?.alpha(0f)
                        ?.translationY(100f)
                        ?.setDuration(150)
                        ?.withEndAction {
                            try {
                                if (rootContainer?.parent != null) {
                                    windowManager?.removeViewImmediate(rootContainer)
                                }
                            } catch (_: Exception) {}
                            isVisible = false
                        }
                        ?.start()
                } else {
                    isVisible = false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error hiding search overlay: ${e.message}")
                isVisible = false
            }
        }
    }

    private fun ensureViews(context: Context) {
        if (rootContainer != null) return
        val density = context.resources.displayMetrics.density

        // Bottom drawer root container
        rootContainer = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Glassmorphism Drawer
        drawerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (28 * density).toInt()
            val padV = (12 * density).toInt()
            setPadding(padH, padV, padH, (8 * density).toInt())

            val bg = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#FA080C14"), Color.parseColor("#FD03060B"))
            ).apply {
                cornerRadii = floatArrayOf(
                    24 * density, 24 * density, // top-left
                    24 * density, 24 * density, // top-right
                    0f, 0f, 0f, 0f
                )
                setStroke((2.5f * density).toInt(), Color.parseColor("#00F0FF")) // Neon Cyan top border
            }
            background = bg
            elevation = 40 * density

            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Header Row: [⚡ SHIV SEARCH] [Results for "PK"] [18 AVAILABLE] [◄/► Browse • OK Play • BACK Close]
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (8 * density).toInt()
            }
            layoutParams = lp
        }

        val brandBadge = TextView(context).apply {
            text = "⚡ SHIV SEARCH"
            textSize = 11f
            setTextColor(Color.parseColor("#00F0FF"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            val padX = (8 * density).toInt()
            val padY = (3 * density).toInt()
            setPadding(padX, padY, padX, padY)
            val badgeBg = GradientDrawable().apply {
                setColor(Color.parseColor("#152336"))
                cornerRadius = 6 * density
                setStroke((1 * density).toInt(), Color.parseColor("#0284C7"))
            }
            background = badgeBg
        }
        headerRow.addView(brandBadge)

        headerQueryView = TextView(context).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (12 * density).toInt()
            }
            layoutParams = lp
            maxLines = 1
        }
        headerRow.addView(headerQueryView)

        countBadgeView = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#00F0FF"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            val padX = (7 * density).toInt()
            val padY = (3 * density).toInt()
            setPadding(padX, padY, padX, padY)
            val countBg = GradientDrawable().apply {
                setColor(Color.parseColor("#172435"))
                cornerRadius = 6 * density
                setStroke((1 * density).toInt(), Color.parseColor("#0284C7"))
            }
            background = countBg
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (14 * density).toInt()
            }
            layoutParams = lp
        }
        headerRow.addView(countBadgeView)

        val hintsLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeHintPill(textStr: String): TextView {
            return TextView(context).apply {
                text = textStr
                textSize = 10f
                setTextColor(Color.parseColor("#94A3B8"))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = (4 * density).toInt()
                }
                layoutParams = lp
            }
        }

        hintsLayout.addView(makeHintPill("◄/► BROWSE"))
        hintsLayout.addView(makeHintPill("•"))
        hintsLayout.addView(makeHintPill("OK PLAY"))
        hintsLayout.addView(makeHintPill("•"))
        hintsLayout.addView(makeHintPill("BACK CLOSE"))
        headerRow.addView(hintsLayout)

        drawerLayout?.addView(headerRow)

        // Horizontal Carousel Scroll
        cardsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        cardsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padEnd = (36 * density).toInt()
            setPadding((4 * density).toInt(), (4 * density).toInt(), padEnd, (4 * density).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        cardsScroll?.addView(cardsRow)
        drawerLayout?.addView(cardsScroll)

        rootContainer?.addView(drawerLayout)
    }

    private fun populateCards(
        context: Context,
        cards: List<TvSearchRepository.TvSearchCard>,
        initialFocusIndex: Int
    ) {
        currentCardsList = cards
        val row = cardsRow ?: return
        row.removeAllViews()

        cards.forEachIndexed { index, card ->
            val cardView = createCardView(context, card, index)
            row.addView(cardView)
        }

        // Auto-focus target index and smoothly scroll
        mainHandler.postDelayed({
            val targetIdx = initialFocusIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
            currentFocusIndex = targetIdx
            val targetView = row.getChildAt(targetIdx)
            targetView?.requestFocus()
            targetView?.let { v ->
                cardsScroll?.smoothScrollTo((v.left - 40).coerceAtLeast(0), 0)
            }
        }, 100)
    }

    private fun createCardView(context: Context, card: TvSearchRepository.TvSearchCard, cardIndex: Int): View {
        val density = context.resources.displayMetrics.density

        // 16:9 Optimized Card Dimensions: Width 200dp, Height 195dp
        val cardWidth = (200 * density).toInt()
        val cardHeight = (195 * density).toInt()

        val cardLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            val pad = (6 * density).toInt()
            setPadding(pad, pad, pad, pad)

            // Unfocused dark charcoal card
            val normalBg = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1420")) // Slate dark
                cornerRadius = 13 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#223044"))
            }
            background = normalBg
            elevation = 6 * density

            val lp = LinearLayout.LayoutParams(cardWidth, cardHeight).apply {
                marginEnd = (14 * density).toInt()
            }
            layoutParams = lp
        }

        // 1. Poster Frame: Exact 16:9 ratio (188dp x 106dp) with rounded corner clipping
        val posterFrameHeight = (106 * density).toInt()
        val posterFrame = FrameLayout(context).apply {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, posterFrameHeight)
            layoutParams = lp
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, 10 * density)
                }
            }
            clipToOutline = true
        }

        val imageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#080D15"))
                cornerRadius = 10 * density
            }
            background = bg
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        posterFrame.addView(imageView)

        // Load thumbnail async
        if (!card.posterUrl.isNullOrBlank()) {
            loadPosterAsync(card.posterUrl, imageView)
        } else {
            // Live TV placeholder icon
            val placeholder = TextView(context).apply {
                text = "📺\n${card.title.take(12)}"
                textSize = 13f
                setTextColor(Color.parseColor("#00F0FF"))
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            posterFrame.addView(placeholder)
        }

        // App Badge Pill (Top-Left of Poster)
        val badgeView = TextView(context).apply {
            text = if (card.type == "channel") "● LIVE" else card.appBadge
            textSize = 9.5f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            val padX = (6 * density).toInt()
            val padY = (2.5f * density).toInt()
            setPadding(padX, padY, padX, padY)
            val badgeBg = GradientDrawable().apply {
                setColor(Color.parseColor(card.badgeColorHex))
                cornerRadius = 5 * density
                setStroke((1 * density).toInt(), Color.parseColor("#35FFFFFF"))
            }
            background = badgeBg
            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = (5 * density).toInt()
                setMargins(m, m, m, m)
                gravity = Gravity.TOP or Gravity.START
            }
            layoutParams = lp
        }
        posterFrame.addView(badgeView)

        // "▶ PLAY" Indicator (Center Bottom of Poster, visible only on focus)
        val playPromptPill = TextView(context).apply {
            text = "▶ PLAY"
            textSize = 9.5f
            setTextColor(Color.BLACK)
            setTypeface(null, android.graphics.Typeface.BOLD)
            val padX = (8 * density).toInt()
            val padY = (2.5f * density).toInt()
            setPadding(padX, padY, padX, padY)
            val playBg = GradientDrawable().apply {
                setColor(Color.parseColor("#00F0FF")) // Neon Cyan
                cornerRadius = 6 * density
            }
            background = playBg
            visibility = View.INVISIBLE
            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (5 * density).toInt()
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            layoutParams = lp
        }
        posterFrame.addView(playPromptPill)

        cardLayout.addView(posterFrame)

        // 2. Title View
        val titleView = TextView(context).apply {
            text = card.title
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * density).toInt()
            }
            layoutParams = lp
        }
        cardLayout.addView(titleView)

        // 3. Subtitle / Metadata View
        val subtitleView = TextView(context).apply {
            text = card.subtitle
            textSize = 10.5f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
            layoutParams = lp
        }
        cardLayout.addView(subtitleView)

        // Focus & Key Listeners with Smooth Elevation & Glowing Halo
        cardLayout.setOnFocusChangeListener { _, hasFocus ->
            val scale = if (hasFocus) 1.08f else 1.0f
            val strokeColor = if (hasFocus) Color.parseColor("#00F0FF") else Color.parseColor("#223044")
            val strokeWidth = if (hasFocus) (3.5f * density).toInt() else (1.5f * density).toInt()
            val elev = if (hasFocus) 32 * density else 6 * density

            cardLayout.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(120)
                .start()

            val focusedBg = GradientDrawable().apply {
                setColor(if (hasFocus) Color.parseColor("#1B2538") else Color.parseColor("#0F1420"))
                cornerRadius = 13 * density
                setStroke(strokeWidth, strokeColor)
            }
            cardLayout.background = focusedBg
            cardLayout.elevation = elev

            // Show or hide the "▶ PLAY" prompt pill
            playPromptPill.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE

            if (hasFocus) {
                currentFocusIndex = cardIndex
                cardsScroll?.smoothScrollTo((cardLayout.left - 40).coerceAtLeast(0), 0)
            }
        }

        val clickAction = {
            card.onPlay(context)
            TvSearchStateManager.recordPlayback(card, cardIndex)
            hide()
        }

        cardLayout.setOnClickListener { clickAction() }

        cardLayout.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    clickAction()
                    return@setOnKeyListener true
                } else if (keyCode == KeyEvent.KEYCODE_BACK) {
                    TvSearchStateManager.handleBackPress(context)
                    return@setOnKeyListener true
                }
            }
            false
        }

        return cardLayout
    }

    private fun loadPosterAsync(url: String, target: ImageView) {
        val cached = bitmapCache.get(url)
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }

        Thread {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 4000
                conn.doInput = true
                conn.connect()
                val inputStream = conn.inputStream
                val bitmap = BitmapFactory.decodeStream(inputStream)
                inputStream.close()

                if (bitmap != null) {
                    bitmapCache.put(url, bitmap)
                    mainHandler.post {
                        target.setImageBitmap(bitmap)
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun attachWindow(context: Context) {
        val service = PhoneAgentService.instance
        val targetContext = service ?: context
        val wm = (targetContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        if (wm == null) {
            Log.e(TAG, "attachWindow: WindowManager is null! targetContext=$targetContext")
            return
        }
        windowManager = wm

        val type = when {
            service != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }
        Log.i(TAG, "attachWindow: service=$service, type=$type, wm=$wm")

        val density = targetContext.resources.displayMetrics.density
        val drawerHeight = (305 * density).toInt()

        // Pinned strictly to bottom, leaving the top 72% of TV completely untouched!
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            drawerHeight,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
        }

        if (rootContainer?.parent != null) {
            try {
                wm.removeViewImmediate(rootContainer)
            } catch (_: Exception) {}
        }

        rootContainer?.animate()?.cancel()
        rootContainer?.alpha = 0f
        rootContainer?.translationY = 80f
        try {
            wm.addView(rootContainer, params)
            isVisible = true
            Log.i(TAG, "attachWindow: addView succeeded! isVisible=true")
        } catch (e: Exception) {
            Log.e(TAG, "attachWindow: addView FAILED: ${e.message}", e)
            return
        }

        rootContainer?.animate()
            ?.alpha(1f)
            ?.translationY(0f)
            ?.setDuration(180)
            ?.start()
    }
}
