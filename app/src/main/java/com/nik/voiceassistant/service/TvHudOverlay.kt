package com.nik.voiceassistant.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * High-definition, engaging HUD overlay for Android TV.
 * Uses TYPE_ACCESSIBILITY_OVERLAY via PhoneAgentService so no extra permissions are required.
 *
 * Supports two distinct presentation modes:
 * 1. Full-Screen Immersion Mode (Listening & Informational Answers):
 *    - Completely covers the screen (masking native Jio Voice Assist UI)
 *    - Dynamic glowing mic waveform bars reacting to speech
 *    - User question display ("AAPNE POOCHHA")
 *    - Agent answer card ("SHIV KA JAWAAB") for Q&A without opening any app
 * 2. Compact Bottom Action HUD:
 *    - Automatically collapses to a sleek bottom floating pill during tool execution
 *      (e.g. Live TV tuning, YouTube card playback) so content plays completely unblocked!
 */
object TvHudOverlay {
    private const val TAG = "TvHudOverlay"

    private var windowManager: WindowManager? = null
    private var rootContainer: FrameLayout? = null

    // 1. Full-Screen Immersion UI
    private var fullScreenLayout: LinearLayout? = null
    private var statusBadgeView: TextView? = null
    private var listeningSpeechView: TextView? = null
    private var answerCardContainer: LinearLayout? = null
    private var agentAnswerView: TextView? = null
    private val waveBars = ArrayList<View>()
    private val waveAnimators = ArrayList<ValueAnimator>()

    // 2. Compact Bottom Action HUD UI
    private var compactLayout: LinearLayout? = null
    private var compactDotView: ImageView? = null
    private var compactTitleView: TextView? = null
    private var compactSubtitleView: TextView? = null

    private var pulseAnimator: ObjectAnimator? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var dismissRunnable: Runnable? = null

    @Volatile
    var isOverlayEnabled = true

    @Volatile
    private var isVisible = false

    @Volatile
    private var isFullScreenMode = false

    @Volatile
    var isActionRunningOrCompleted = false

    val isListening: Boolean
        get() = isOverlayEnabled && isVisible && !isActionRunningOrCompleted

    fun isListeningOrActive(): Boolean = isOverlayEnabled && isVisible

    fun hideForAction() {
        mainHandler.post {
            isActionRunningOrCompleted = true
            hide()
        }
    }

    /**
     * Shows the sleek compact Bottom Pill HUD when remote mic is triggered.
     * Content on TV stays 100% visible and unblocked.
     * Auto-dismisses in 2.0s if user speaks nothing.
     */
    fun showListening(context: Context) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                if (isVisible && isFullScreenMode) {
                    // Already actively showing full screen listening HUD
                    return@post
                }
                isActionRunningOrCompleted = false
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                isFullScreenMode = true
                fullScreenLayout?.visibility = View.VISIBLE
                compactLayout?.visibility = View.GONE

                statusBadgeView?.text = "● SUN RAHA HOON"
                statusBadgeView?.setTextColor(Color.parseColor("#10B981"))
                listeningSpeechView?.text = "Boliye, kya dekhna ya chalana hai?"
                listeningSpeechView?.setTextColor(Color.parseColor("#94A3B8"))
                answerCardContainer?.visibility = View.GONE

                attachOrUpdateWindow(hostContext, isFullScreen = true)
                startWaveAnimation()

                // 4.0s auto-dismiss if user says nothing!
                scheduleDismiss(4000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show listening HUD: ${e.message}")
            }
        }
    }

    /**
     * Updates recognized speech in real time in Shiv's listening overlay.
     */
    fun updateSpeech(speechText: String) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            if (!isVisible) return@post
            val formatted = "\"$speechText\""
            listeningSpeechView?.text = formatted
            listeningSpeechView?.setTextColor(Color.WHITE)
            statusBadgeView?.text = "● SUNA GAYA"
            statusBadgeView?.setTextColor(Color.parseColor("#00F0FF"))
            compactTitleView?.text = formatted
            compactSubtitleView?.visibility = View.GONE
            scheduleDismiss(3000L)
        }
    }

    /**
     * Shows the searching progress state so the user never experiences blank screen or flicker.
     */
    fun showSearching(context: Context, query: String) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                isActionRunningOrCompleted = false
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                isFullScreenMode = true
                fullScreenLayout?.visibility = View.VISIBLE
                compactLayout?.visibility = View.GONE

                statusBadgeView?.text = "⚡ DHUNDH RAHA HOON..."
                statusBadgeView?.setTextColor(Color.parseColor("#00F0FF"))
                listeningSpeechView?.text = "\"$query\""
                listeningSpeechView?.setTextColor(Color.WHITE)
                answerCardContainer?.visibility = View.GONE

                attachOrUpdateWindow(hostContext, isFullScreen = true)
                startWaveAnimation()
                scheduleDismiss(8000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show searching HUD: ${e.message}")
            }
        }
    }

    /**
     * Transitions smoothly to thinking state while Gemini analyzes the user's query.
     * Retains the full-screen view seamlessly without flickering or collapsing.
     */
    fun showProcessing(context: Context, query: String) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                isActionRunningOrCompleted = false
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                if (isFullScreenMode) {
                    statusBadgeView?.text = "⚡ SOCH RAHA HOON..."
                    statusBadgeView?.setTextColor(Color.parseColor("#38BDF8"))
                    listeningSpeechView?.text = "\"$query\""
                    listeningSpeechView?.setTextColor(Color.WHITE)
                    answerCardContainer?.visibility = View.GONE
                    startWaveAnimation()
                } else {
                    compactLayout?.visibility = View.VISIBLE
                    compactTitleView?.text = "⚡ Soch raha hoon..."
                    compactSubtitleView?.visibility = View.VISIBLE
                    compactSubtitleView?.text = "\"$query\""
                    setDotColor(Color.parseColor("#38BDF8")) // Cyan
                    attachOrUpdateWindow(hostContext, isFullScreen = false)
                    startOrbPulseAnimation(compactDotView)
                }
                scheduleDismiss(6000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show processing HUD: ${e.message}")
            }
        }
    }

    /**
     * Displays answer in the same sleek view without screen flicker or window recreation.
     */
    fun showAnswer(context: Context, userQuestion: String?, agentAnswer: String) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                if (isActionRunningOrCompleted) {
                    Log.d(TAG, "Suppressed showAnswer overlay because TV action is active/completed")
                    return@post
                }
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                if (isFullScreenMode) {
                    statusBadgeView?.text = "✓ SHIV KA JAWAAB"
                    statusBadgeView?.setTextColor(Color.parseColor("#10B981"))
                    if (!userQuestion.isNullOrBlank()) {
                        listeningSpeechView?.text = "\"$userQuestion\""
                    }
                    answerCardContainer?.visibility = View.VISIBLE
                    agentAnswerView?.text = agentAnswer
                    stopWaveAnimation()
                    scheduleDismiss(8000L)
                } else {
                    compactLayout?.visibility = View.VISIBLE
                    compactTitleView?.text = "🤖 Shiv:"
                    compactSubtitleView?.visibility = View.VISIBLE
                    compactSubtitleView?.text = agentAnswer.take(180)
                    setDotColor(Color.parseColor("#A78BFA")) // Purple / Lavender
                    attachOrUpdateWindow(hostContext, isFullScreen = false)
                    stopPulseAnimation()
                    scheduleDismiss(5000L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show answer HUD: ${e.message}")
            }
        }
    }

    /**
     * Transitions from Full Screen to Compact Bottom Pill HUD when an ACTION starts
     * (e.g. tuning Live TV, starting YouTube video) so content plays unblocked.
     */
    fun showAction(context: Context, actionTitle: String, details: String? = null) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                isFullScreenMode = false
                fullScreenLayout?.visibility = View.GONE
                compactLayout?.visibility = View.VISIBLE
                stopWaveAnimation()

                compactTitleView?.text = actionTitle
                if (!details.isNullOrBlank()) {
                    compactSubtitleView?.visibility = View.VISIBLE
                    compactSubtitleView?.text = details
                } else {
                    compactSubtitleView?.visibility = View.GONE
                }
                setDotColor(Color.parseColor("#F59E0B")) // Amber

                attachOrUpdateWindow(hostContext, isFullScreen = false)
                startOrbPulseAnimation(compactDotView)
                scheduleDismiss(12000L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show action HUD: ${e.message}")
            }
        }
    }

    /**
     * Displays instant playback stopped confirmation in the bottom pill HUD.
     */
    fun showStopped(context: Context) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                isFullScreenMode = false
                fullScreenLayout?.visibility = View.GONE
                compactLayout?.visibility = View.VISIBLE
                stopWaveAnimation()

                compactTitleView?.text = "⏹️ Playback Stopped"
                compactSubtitleView?.visibility = View.VISIBLE
                compactSubtitleView?.text = "Audio aur video pause kar diya gaya"
                setDotColor(Color.parseColor("#EF4444")) // Red

                attachOrUpdateWindow(hostContext, isFullScreen = false)
                stopPulseAnimation()
                scheduleDismiss(2200L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show stopped HUD: ${e.message}")
            }
        }
    }

    /**
     * Displays completion message in the bottom pill HUD and auto-dismisses.
     */
    fun showCompleted(context: Context, message: String? = null) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            try {
                val service = PhoneAgentService.instance
                val hostContext = service ?: context.applicationContext
                ensureViews(hostContext)

                isFullScreenMode = false
                fullScreenLayout?.visibility = View.GONE
                compactLayout?.visibility = View.VISIBLE
                stopWaveAnimation()

                compactTitleView?.text = "✓ ${message ?: "Completed"}"
                compactSubtitleView?.visibility = View.GONE
                setDotColor(Color.parseColor("#10B981")) // Green

                attachOrUpdateWindow(hostContext, isFullScreen = false)
                stopPulseAnimation()
                scheduleDismiss(2500L)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show completed HUD: ${e.message}")
            }
        }
    }

    /**
     * Standard unified update method for VoiceSession tool updates.
     */
    fun update(title: String, subtitle: String? = null, autoDismissMs: Long = 4000L) {
        if (!isOverlayEnabled) return
        mainHandler.post {
            val service = PhoneAgentService.instance ?: return@post
            when {
                title.contains("✓") -> showCompleted(service, subtitle ?: title)
                title.contains("⚙️") || title.contains("⚡") -> showAction(service, title, subtitle)
                title.contains("⏹️") -> showStopped(service)
                title.startsWith("Shiv:") -> showAnswer(service, null, subtitle ?: title.removePrefix("Shiv:").trim())
                else -> {
                    compactTitleView?.text = title
                    if (!subtitle.isNullOrBlank()) {
                        compactSubtitleView?.visibility = View.VISIBLE
                        compactSubtitleView?.text = subtitle
                    } else {
                        compactSubtitleView?.visibility = View.GONE
                    }
                    scheduleDismiss(autoDismissMs)
                }
            }
        }
    }

    /**
     * Backwards-compatible show method.
     */
    fun show(context: Context, title: String, subtitle: String? = null, autoDismissMs: Long = 6000L) {
        if (!isOverlayEnabled) return
        update(title, subtitle, autoDismissMs)
    }

    fun scheduleDismiss(delayMs: Long) {
        mainHandler.post {
            dismissRunnable?.let { mainHandler.removeCallbacks(it) }
            if (delayMs > 0) {
                val r = Runnable { hide() }
                dismissRunnable = r
                mainHandler.postDelayed(r, delayMs)
            }
        }
    }

    fun hide() {
        mainHandler.post {
            dismissRunnable?.let { mainHandler.removeCallbacks(it) }
            stopPulseAnimation()
            stopWaveAnimation()

            if (!isVisible || rootContainer == null) {
                isVisible = false
                isFullScreenMode = false
                return@post
            }

            rootContainer?.animate()?.cancel()
            rootContainer?.animate()
                ?.alpha(0f)
                ?.translationY(20f)
                ?.setDuration(180)
                ?.setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        try {
                            if (rootContainer?.parent != null) {
                                windowManager?.removeViewImmediate(rootContainer)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Error removing view: ${e.message}")
                        } finally {
                            isVisible = false
                            isFullScreenMode = false
                        }
                    }
                })
                ?.start()
        }
    }

    private fun attachOrUpdateWindow(context: Context, isFullScreen: Boolean) {
        if (!isOverlayEnabled) {
            Log.d(TAG, "HUD Overlay is disabled. Skipping window attachment.")
            return
        }
        val targetContext = PhoneAgentService.instance ?: context
        val wm = (targetContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: return
        windowManager = wm

        val service = PhoneAgentService.instance
        val type = when {
            service != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Settings.canDrawOverlays(targetContext) -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }

        val density = targetContext.resources.displayMetrics.density
        val targetWidth = if (isFullScreen) WindowManager.LayoutParams.MATCH_PARENT else (680 * density).toInt()
        val targetHeight = if (isFullScreen) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        val targetGravity = if (isFullScreen) Gravity.FILL else (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val targetY = if (isFullScreen) 0 else (28 * density).toInt()

        rootContainer?.animate()?.cancel()
        if (rootContainer?.parent == null) {
            isVisible = false
        }

        if (rootContainer?.parent != null && !isVisible) {
            try {
                wm.removeViewImmediate(rootContainer)
            } catch (ignored: Exception) {}
        }

        if (!isVisible && rootContainer != null) {
            val params = WindowManager.LayoutParams(
                targetWidth,
                targetHeight,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = targetGravity
                y = targetY
            }

            if (isFullScreen) {
                rootContainer?.alpha = 1f
                rootContainer?.translationY = 0f
            } else {
                rootContainer?.alpha = 0f
                rootContainer?.translationY = 30f
            }
            try {
                wm.addView(rootContainer, params)
                isVisible = true

                if (!isFullScreen) {
                    rootContainer?.animate()
                        ?.alpha(1f)
                        ?.translationY(0f)
                        ?.setDuration(220)
                        ?.start()
                }
            } catch (e: Exception) {
                Log.w(TAG, "addView failed: ${e.message}")
            }
        } else if (isVisible && rootContainer != null) {
            if (isFullScreen) {
                rootContainer?.alpha = 1f
                rootContainer?.translationY = 0f
            }
            val params = rootContainer?.layoutParams as? WindowManager.LayoutParams
            if (params != null && (params.width != targetWidth || params.height != targetHeight || params.gravity != targetGravity || params.y != targetY)) {
                params.width = targetWidth
                params.height = targetHeight
                params.gravity = targetGravity
                params.y = targetY
                try {
                    wm.updateViewLayout(rootContainer, params)
                } catch (e: Exception) {
                    Log.w(TAG, "updateViewLayout failed: ${e.message}")
                }
            }
        }
    }

    private fun setDotColor(color: Int) {
        (compactDotView?.drawable as? GradientDrawable)?.setColor(color)
    }

    private fun startOrbPulseAnimation(targetView: View?) {
        targetView ?: return
        pulseAnimator?.cancel()
        pulseAnimator = ObjectAnimator.ofFloat(targetView, "alpha", 0.4f, 1f).apply {
            duration = 550
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulseAnimation() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        compactDotView?.alpha = 1f
    }

    private fun startWaveAnimation() {
        stopWaveAnimation()
        waveBars.forEachIndexed { i, bar ->
            val density = bar.resources.displayMetrics.density
            val minH = (12 * density).toInt()
            val maxH = ((26 + (i % 3) * 16) * density).toInt()
            val anim = ValueAnimator.ofInt(minH, maxH).apply {
                duration = (360 + (i * 90)).toLong()
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { va ->
                    val h = va.animatedValue as Int
                    val lp = bar.layoutParams
                    lp.height = h
                    bar.layoutParams = lp
                }
                start()
            }
            waveAnimators.add(anim)
        }
    }

    private fun stopWaveAnimation() {
        waveAnimators.forEach { it.cancel() }
        waveAnimators.clear()
    }

    fun ensureViews(context: Context) {
        if (rootContainer != null) return

        val density = context.resources.displayMetrics.density

        // Root Container
        rootContainer = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // ==========================================
        // 1. FULL-SCREEN IMMERSION OVERLAY (Listening & Answers)
        // ==========================================
        fullScreenLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (52 * density).toInt()
            val padV = (36 * density).toInt()
            setPadding(padH, padV, padH, padV)

            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#FF070B16")) // 100% Solid Deep Obsidian - completely covers native Jio UI
            }
            background = bg
            elevation = 32 * density
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Header Row: Logo, Title, Spacer, Status Badge
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val brandTitle = TextView(context).apply {
            text = "✨ SHIV AI ASSISTANT"
            textSize = 15f
            setTextColor(Color.parseColor("#38BDF8"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            letterSpacing = 0.08f
        }
        headerRow.addView(brandTitle)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        }
        headerRow.addView(spacer)

        statusBadgeView = TextView(context).apply {
            text = "● SUN RAHA HOON"
            textSize = 11.5f
            setTextColor(Color.parseColor("#10B981"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            val bPadH = (12 * density).toInt()
            val bPadV = (5 * density).toInt()
            setPadding(bPadH, bPadV, bPadH, bPadV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2510B981"))
                cornerRadius = 14 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#4D10B981"))
            }
        }
        headerRow.addView(statusBadgeView)
        fullScreenLayout?.addView(headerRow)

        // Mic Wave Container (Equalizer bars)
        val waveContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val marginV = (24 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (60 * density).toInt()
            ).apply {
                topMargin = marginV
                bottomMargin = marginV
            }
        }

        waveBars.clear()
        for (i in 0 until 5) {
            val bar = View(context).apply {
                val barW = (7 * density).toInt()
                val barH = (16 * density).toInt()
                val marginH = (6 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(barW, barH).apply {
                    setMargins(marginH, 0, marginH, 0)
                }
                val barBg = GradientDrawable().apply {
                    setColor(Color.parseColor("#06B6D4")) // Neon Cyan
                    cornerRadius = 4 * density
                }
                background = barBg
            }
            waveBars.add(bar)
            waveContainer.addView(bar)
        }
        fullScreenLayout?.addView(waveContainer)

        // User Question Card
        val userCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val cPadH = (24 * density).toInt()
            val cPadV = (16 * density).toInt()
            setPadding(cPadH, cPadV, cPadH, cPadV)
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1E293B")) // Slate glass
                cornerRadius = 18 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#4038BDF8"))
            }
            background = bg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
        }

        val userLabel = TextView(context).apply {
            text = "🗣️ AAPNE POOCHHA:"
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            letterSpacing = 0.05f
        }
        userCard.addView(userLabel)

        listeningSpeechView = TextView(context).apply {
            textSize = 21f
            setTextColor(Color.parseColor("#94A3B8"))
            setTypeface(null, android.graphics.Typeface.ITALIC)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = "Boliye, main sun raha hoon..."
            val marginT = (6 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = marginT }
        }
        userCard.addView(listeningSpeechView)
        fullScreenLayout?.addView(userCard)

        // Agent Answer Card (for Informational Queries)
        answerCardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val cPadH = (24 * density).toInt()
            val cPadV = (16 * density).toInt()
            setPadding(cPadH, cPadV, cPadH, cPadV)
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#1E064E3B")) // Deep Emerald glass
                cornerRadius = 18 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#4010B981"))
            }
            background = bg
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val agentLabel = TextView(context).apply {
            text = "🤖 SHIV KA JAWAAB:"
            textSize = 12f
            setTextColor(Color.parseColor("#10B981"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            letterSpacing = 0.05f
        }
        answerCardContainer?.addView(agentLabel)

        agentAnswerView = TextView(context).apply {
            textSize = 19f
            setTextColor(Color.parseColor("#F1F5F9"))
            setTypeface(null, android.graphics.Typeface.NORMAL)
            maxLines = 5
            ellipsize = android.text.TextUtils.TruncateAt.END
            val marginT = (6 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = marginT }
        }
        answerCardContainer?.addView(agentAnswerView)
        fullScreenLayout?.addView(answerCardContainer)

        val bottomSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        }
        fullScreenLayout?.addView(bottomSpacer)

        // Footer Hints
        val hintText = TextView(context).apply {
            text = "💡 TV remote se bole  •  'Stop' bol kar pause karein  •  Back button dabakar cancel"
            textSize = 11.5f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        fullScreenLayout?.addView(hintText)
        rootContainer?.addView(fullScreenLayout)

        // ==========================================
        // 2. COMPACT BOTTOM ACTION HUD (Listening & Tool Execution)
        // ==========================================
        compactLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = (26 * density).toInt()
            val padV = (16 * density).toInt()
            setPadding(padH, padV, padH, padV)

            val bg = GradientDrawable().apply {
                setColor(Color.parseColor("#F8070B14"))
                cornerRadius = 24 * density
                setStroke((2.5f * density).toInt(), Color.parseColor("#00F0FF"))
            }
            background = bg
            elevation = 36 * density
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        compactDotView = ImageView(context).apply {
            val iconSize = (22 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = (16 * density).toInt()
            }
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#00F0FF"))
            }
            setImageDrawable(dot)
        }
        compactLayout?.addView(compactDotView)

        val compactTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        compactTitleView = TextView(context).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        compactTextCol.addView(compactTitleView)

        compactSubtitleView = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            val margin = (2 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = margin }
        }
        compactTextCol.addView(compactSubtitleView)

        compactLayout?.addView(compactTextCol)
        rootContainer?.addView(compactLayout)
    }
}
