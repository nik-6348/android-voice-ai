package com.nik.voiceassistant.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.CallHandoffController.Phase
import com.nik.voiceassistant.service.PhoneAgentService
import com.nik.voiceassistant.ui.theme.NikVoiceTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Floating call handoff pill & live transcript card drawn over the dialer / any app:
 * - On RINGING or USER_CALL: compact draggable "Send to Shiv" pill (+ countdown progress in Away Mode)
 * - On SHIV_ACTIVE / SHIV_PAUSED: sleek expandable Live Watch card with chat-style transcript,
 *   Mic mute toggle, Hear Shiv toggle, Take Over / Resume, compact Whisper input, and End Call.
 */
class CallHandoffOverlay(private val session: VoiceSession) {

    companion object {
        private const val TAG = "CallHandoffOverlay"
        private const val PREF_X = "call_overlay_x_v2"
        private const val PREF_Y = "call_overlay_y_v2"
        private const val RETRY_MS = 1_500L

        private val LIVE_GREEN = Color(0xFF22C55E)
        private val PAUSED_AMBER = Color(0xFFF59E0B)
        private val END_RED = Color(0xFFEF4444)
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = session.context.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
    private var owner: OverlayOwner? = null
    private var panel: View? = null
    private var composeView: ComposeView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var windows: WindowManager? = null
    @Volatile private var wanted = false
    private var removing = false
    private var focusableForWhisper = false
    @Volatile private var transcriptBounds: RectF? = null

    private inner class DraggableOverlayContainer(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var downLocalX = 0f
        private var downLocalY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var startedInTranscript = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val lp = panelParams ?: return false
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    downLocalX = ev.x
                    downLocalY = ev.y
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    startedInTranscript = transcriptBounds?.contains(downLocalX, downLocalY) == true
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) return true
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val dist = hypot(dx, dy)
                    if (dist <= touchSlop) return false
                    // Keep vertical drags inside the transcript box for scrolling
                    if (startedInTranscript && kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
                        return false
                    }
                    dragging = true
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    dragging = false
                    return wasDragging
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val lp = panelParams ?: return super.onTouchEvent(ev)
            val wm = windows ?: return super.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > touchSlop) dragging = true
                    if (dragging) {
                        val dm = resources.displayMetrics
                        val margin = (6 * dm.density).toInt()
                        val maxX = ((dm.widthPixels - width) / 2 - margin).coerceAtLeast(0)
                        val maxY = ((dm.heightPixels - height) / 2 - margin).coerceAtLeast(0)
                        lp.x = (startX + dx.toInt()).coerceIn(-maxX, maxX)
                        lp.y = (startY + dy.toInt()).coerceIn(-maxY, maxY)
                        runCatching { wm.updateViewLayout(this, lp) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        prefs.edit().putInt(PREF_X, lp.x).putInt(PREF_Y, lp.y).apply()
                        dragging = false
                        return true
                    }
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    fun bind(scope: CoroutineScope) {
        scope.launch {
            combine(
                CallHandoffController.state.map { it.inCall to it.isVoipCall }.distinctUntilChanged(),
                CallHandoffController.fullScreenVisible,
                com.nik.voiceassistant.telecom.InCallCoordinator.uiState.map { it.calls.isNotEmpty() }.distinctUntilChanged()
            ) { (inCall, isVoip), fullScreen, nativeInCallActive ->
                val defaultDialerHandling = !isVoip && (
                    nativeInCallActive || com.nik.voiceassistant.telecom.TelecomRoleHelper.isDefaultDialer(session.context)
                    )
                inCall && !fullScreen && !defaultDialerHandling
            }
                .distinctUntilChanged()
                .collect { shouldShow ->
                    wanted = shouldShow
                    if (shouldShow) show() else hide()
                }
        }
    }

    private fun overlayContext(): Context? =
        PhoneAgentService.instance ?: session.context.takeIf { Settings.canDrawOverlays(it) }

    private fun windowType(): Int = when {
        PhoneAgentService.instance != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private val retryShow = Runnable {
        if (wanted) show()
    }

    private fun setFocusable(focusable: Boolean) {
        if (focusableForWhisper == focusable) return
        focusableForWhisper = focusable
        val wm = windows ?: return
        val v = panel ?: return
        val lp = panelParams ?: return
        lp.flags = if (focusable) {
            (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun clampWindowToScreen() {
        val wm = windows ?: return
        val v = panel ?: return
        val lp = panelParams ?: return
        val dm = v.resources.displayMetrics
        val margin = (12 * dm.density).toInt()
        val maxX = ((dm.widthPixels - v.width) / 2 - margin).coerceAtLeast(0)
        val maxY = ((dm.heightPixels - v.height) / 2 - margin).coerceAtLeast(0)
        val newX = lp.x.coerceIn(-maxX, maxX)
        val newY = lp.y.coerceIn(-maxY, maxY)
        if (newX != lp.x || newY != lp.y) {
            lp.x = newX
            lp.y = newY
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    private fun show() {
        main.removeCallbacks(retryShow)
        panel?.let {
            if (it.isAttachedToWindow) return
            hide()
        }
        val ctx = overlayContext() ?: run {
            main.postDelayed(retryShow, RETRY_MS)
            return
        }
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val lifecycleOwner = OverlayOwner().also { it.start() }

        val cv = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent { NikVoiceTheme { CallOverlayContent() } }
        }
        val view = DraggableOverlayContainer(ctx).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            addView(
                cv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            x = prefs.getInt(PREF_X, 0)
            y = prefs.getInt(PREF_Y, 0)
        }

        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "Call overlay addView failed: ${e.message}")
            lifecycleOwner.stop()
            main.postDelayed(retryShow, RETRY_MS)
            return
        }
        owner = lifecycleOwner
        panel = view
        composeView = cv
        panelParams = params
        windows = wm
        focusableForWhisper = false
        transcriptBounds = null
        view.post { clampWindowToScreen() }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (panel === v && !removing && wanted) main.postDelayed(retryShow, RETRY_MS)
            }
        })
    }

    private fun hide() {
        main.removeCallbacks(retryShow)
        removing = true
        val managers = listOfNotNull(windows, overlayContext()?.getSystemService(WindowManager::class.java)).distinct()
        panel?.let { v ->
            for (wm in managers) if (runCatching { wm.removeViewImmediate(v) }.isSuccess) break
        }
        composeView?.let { cv -> runCatching { cv.disposeComposition() } }
        removing = false
        panel = null
        composeView = null
        panelParams = null
        windows = null
        focusableForWhisper = false
        transcriptBounds = null
        owner?.stop()
        owner = null
    }

    @Composable
    private fun CallOverlayContent() {
        val callState by CallHandoffController.state.collectAsState()
        val transcripts by session.transcripts.collectAsState()
        var expanded by remember { mutableStateOf(true) }
        var showWhisper by remember { mutableStateOf(false) }
        var whisperText by remember { mutableStateOf("") }
        val scrollState = rememberScrollState()
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val maxCardWidth = (screenWidthDp - 24).coerceIn(280, 360).dp

        LaunchedEffect(showWhisper, callState.phase) {
            setFocusable(showWhisper && (callState.phase == Phase.SHIV_ACTIVE || callState.phase == Phase.SHIV_PAUSED))
        }

        LaunchedEffect(callState.phase, expanded) {
            if (callState.phase != Phase.SHIV_ACTIVE && callState.phase != Phase.SHIV_PAUSED || !expanded) {
                transcriptBounds = null
            }
            panel?.post { clampWindowToScreen() }
        }

        when (callState.phase) {
            Phase.IDLE -> Unit
            Phase.RINGING, Phase.USER_CALL, Phase.SHIV_PAUSED -> {
                IncomingCallPill(
                    callState = callState,
                    maxWidth = maxCardWidth,
                    onSendToShiv = { CallHandoffController.sendToShiv() }
                )
            }
            Phase.SHIV_ACTIVE -> {
                val isActive = true
                val recentLines = transcripts
                    .filter { it.sender == "user" || it.sender == "assistant" }
                    .takeLast(16)

                LaunchedEffect(recentLines.size, expanded) {
                    if (expanded && recentLines.isNotEmpty()) {
                        scrollState.animateScrollTo(scrollState.maxValue)
                    }
                }

                ActiveShivCard(
                    callState = callState,
                    isActive = isActive,
                    recentLines = recentLines,
                    expanded = expanded,
                    showWhisper = showWhisper,
                    whisperText = whisperText,
                    scrollState = scrollState,
                    maxWidth = maxCardWidth,
                    onToggleExpand = {
                        expanded = !expanded
                        if (!expanded) showWhisper = false
                    },
                    onToggleCallerVol = { CallHandoffController.toggleSilentCallerVolumeNow() },
                    onToggleTakeOver = {
                        if (isActive) CallHandoffController.takeOver()
                        else CallHandoffController.resumeShiv()
                    },
                    onToggleWhisper = {
                        if (!expanded) expanded = true
                        showWhisper = !showWhisper
                    },
                    onWhisperTextChange = { whisperText = it },
                    onSendWhisper = {
                        val msg = whisperText.trim()
                        if (msg.isNotEmpty()) {
                            CallHandoffController.whisperToShiv(msg)
                            whisperText = ""
                        }
                        showWhisper = false
                    },
                    onDismissWhisper = {
                        showWhisper = false
                    },
                    onOpenFullScreen = { openFullScreen() },
                    onEndCall = { CallHandoffController.endCall() }
                )
            }
        }
    }

    @Composable
    private fun IncomingCallPill(
        callState: CallHandoffController.HandoffState,
        maxWidth: androidx.compose.ui.unit.Dp,
        onSendToShiv: () -> Unit
    ) {
        val scheme = MaterialTheme.colorScheme
        val isRinging = callState.phase == Phase.RINGING
        val isPausedTakeOver = callState.phase == Phase.SHIV_PAUSED
        val accent = when {
            isPausedTakeOver -> PAUSED_AMBER
            isRinging -> scheme.primary
            else -> LIVE_GREEN
        }
        val infinite = rememberInfiniteTransition(label = "ringPulse")
        val pulse by infinite.animateFloat(
            initialValue = 1f,
            targetValue = 1.18f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "scale"
        )
        val haloAlpha by infinite.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "alpha"
        )

        Surface(
            modifier = Modifier.widthIn(min = 248.dp, max = maxWidth),
            shape = RoundedCornerShape(30.dp),
            color = scheme.surfaceContainerHigh.copy(alpha = 0.97f),
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier.size(40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isRinging) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .scale(pulse)
                                    .alpha(haloAlpha)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.16f))
                                .border(1.dp, accent.copy(alpha = 0.4f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Filled.SupportAgent,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    Column(Modifier.weight(1f, fill = false)) {
                        Text(
                            text = callState.callerLabel,
                            style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                            Text(
                                text = when {
                                    isPausedTakeOver -> "Your call • Shiv paused"
                                    callState.autoAnswerRemainingSec > 0 ->
                                        "Shiv in ${callState.autoAnswerRemainingSec}s"
                                    isRinging -> "Ringing"
                                    else -> "On call"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }

                    // High-contrast CTA pill
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .clickable(onClick = onSendToShiv),
                        shape = RoundedCornerShape(24.dp),
                        color = scheme.primary
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Send to Shiv",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Subtle countdown progress bar in Away Mode
                if (callState.autoAnswerRemainingSec > 0 && callState.autoAnswerDelaySec > 0) {
                    val progress = (callState.autoAnswerRemainingSec.toFloat() / callState.autoAnswerDelaySec.toFloat())
                        .coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 5.dp)
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(scheme.surfaceVariant.copy(alpha = 0.6f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .height(2.5.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(listOf(scheme.primary, scheme.tertiary))
                                )
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ActiveShivCard(
        callState: CallHandoffController.HandoffState,
        isActive: Boolean,
        recentLines: List<com.nik.voiceassistant.TranscriptItem>,
        expanded: Boolean,
        showWhisper: Boolean,
        whisperText: String,
        scrollState: androidx.compose.foundation.ScrollState,
        maxWidth: androidx.compose.ui.unit.Dp,
        onToggleExpand: () -> Unit,
        onToggleCallerVol: () -> Unit,
        onToggleTakeOver: () -> Unit,
        onToggleWhisper: () -> Unit,
        onWhisperTextChange: (String) -> Unit,
        onSendWhisper: () -> Unit,
        onDismissWhisper: () -> Unit,
        onOpenFullScreen: () -> Unit,
        onEndCall: () -> Unit
    ) {
        val scheme = MaterialTheme.colorScheme
        val statusColor by animateColorAsState(
            targetValue = if (isActive) LIVE_GREEN else PAUSED_AMBER,
            animationSpec = tween(260),
            label = "statusColor"
        )
        val infinite = rememberInfiniteTransition(label = "liveDot")
        val dotAlpha by infinite.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(850, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "dotAlpha"
        )

        Surface(
            modifier = Modifier.width(maxWidth),
            shape = RoundedCornerShape(24.dp),
            color = scheme.surfaceContainerHigh.copy(alpha = 0.96f),
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, statusColor.copy(alpha = if (isActive) 0.55f else 0.4f))
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Draggable handle + header region (entire card except transcript vertical scroll is draggable too)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(3.5.dp)
                            .clip(CircleShape)
                            .background(scheme.onSurfaceVariant.copy(alpha = 0.35f))
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Status badge icon
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isActive) Icons.Filled.SupportAgent else Icons.Filled.Mic,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(scheme.surfaceContainerHigh)
                                    .padding(1.5.dp)
                                    .clip(CircleShape)
                                    .alpha(if (isActive) dotAlpha else 1f)
                                    .background(statusColor)
                            )
                        }

                        // Caller & live status text
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = callState.callerLabel,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subText = buildString {
                                if (callState.activeRuleTitle.isNotBlank()) {
                                    append("Rule: ${callState.activeRuleTitle}")
                                } else {
                                    append("SHIV ACTIVE")
                                }
                                if (callState.muteUserMic) append(" • Mic muted")
                                if (callState.callerVolumeMutedNow) append(" • Vol silent")
                            }
                            Text(
                                text = subText,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = statusColor.copy(alpha = 0.92f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Compact Caller Volume Silent/On pill while Shiv handles the call (mic stays safely auto-muted)
                        if (isActive) {
                            val volSilent = callState.callerVolumeMutedNow
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onToggleCallerVol),
                                shape = CircleShape,
                                color = if (volSilent) {
                                    scheme.primaryContainer
                                } else {
                                    scheme.surfaceContainerHighest
                                }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        if (volSilent) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                        contentDescription = if (volSilent) "Turn caller volume on" else "Silence caller volume",
                                        tint = if (volSilent) scheme.primary else scheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        HeaderIconButton(
                            icon = Icons.Filled.OpenInFull,
                            contentDescription = "Expand to full screen",
                            tint = scheme.onSurfaceVariant,
                            onClick = onOpenFullScreen
                        )

                        HeaderIconButton(
                            icon = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = scheme.onSurfaceVariant,
                            onClick = onToggleExpand
                        )
                    }
                }

                // Security warning banner when OTP / bank / KYC keywords are detected
                AnimatedVisibility(
                    visible = callState.sensitiveWarning.isNotBlank(),
                    enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.errorContainer,
                        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                tint = scheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = callState.sensitiveWarning,
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Expandable live transcript + optional Whisper bar
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 68.dp, max = 168.dp)
                                .onGloballyPositioned { coords ->
                                    val r = coords.boundsInWindow()
                                    transcriptBounds = RectF(r.left, r.top, r.right, r.bottom)
                                }
                                .clip(RoundedCornerShape(16.dp))
                                .background(scheme.surfaceContainerLowest.copy(alpha = 0.85f))
                                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            if (recentLines.isEmpty()) {
                                Row(
                                    modifier = Modifier.align(Alignment.CenterStart),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .alpha(dotAlpha)
                                            .clip(CircleShape)
                                            .background(statusColor)
                                    )
                                    Text(
                                        text = if (isActive) "Listening for caller…" else "Paused — tap To Shiv to resume",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(scrollState),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    recentLines.forEach { item ->
                                        val isCaller = item.sender == "user"
                                        TranscriptBubble(
                                            isCaller = isCaller,
                                            text = item.text
                                        )
                                    }
                                }
                            }
                        }

                        // Compact pill Whisper input
                        AnimatedVisibility(
                            visible = showWhisper,
                            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
                            exit = fadeOut(tween(120)) + shrinkVertically(tween(150))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(scheme.surfaceContainerLowest)
                                    .border(1.dp, scheme.primary.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    if (whisperText.isEmpty()) {
                                        Text(
                                            text = "Whisper to Shiv…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                                            maxLines = 1
                                        )
                                    }
                                    BasicTextField(
                                        value = whisperText,
                                        onValueChange = onWhisperTextChange,
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodySmall.copy(color = scheme.onSurface),
                                        cursorBrush = SolidColor(scheme.primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(onSend = { onSendWhisper() }),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (whisperText.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable(onClick = onDismissWhisper),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "Cancel",
                                            tint = scheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(scheme.primary)
                                            .clickable(onClick = onSendWhisper),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Send whisper",
                                            tint = scheme.onPrimary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Balanced single-row bottom action bar (Hear removed for cleaner UI)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ActionPill(
                        modifier = Modifier.weight(1.35f),
                        icon = if (isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        label = if (isActive) "Take Over" else "To Shiv",
                        containerColor = if (isActive) scheme.primary else LIVE_GREEN,
                        contentColor = if (isActive) scheme.onPrimary else Color(0xFF052E16),
                        bold = true,
                        onClick = onToggleTakeOver
                    )

                    ActionPill(
                        modifier = Modifier.weight(0.9f),
                        icon = Icons.Filled.RecordVoiceOver,
                        label = "Tell",
                        containerColor = if (showWhisper) scheme.secondaryContainer else scheme.surfaceContainerHighest,
                        contentColor = if (showWhisper) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        onClick = onToggleWhisper
                    )

                    Surface(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onEndCall),
                        shape = CircleShape,
                        color = END_RED
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Filled.CallEnd,
                                contentDescription = "End call",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun HeaderIconButton(
        icon: ImageVector,
        contentDescription: String,
        tint: Color,
        onClick: () -> Unit
    ) {
        Surface(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }

    @Composable
    private fun ActionPill(
        modifier: Modifier = Modifier,
        icon: ImageVector,
        label: String,
        containerColor: Color,
        contentColor: Color,
        bold: Boolean = false,
        onClick: () -> Unit
    ) {
        Surface(
            modifier = modifier
                .height(38.dp)
                .clip(RoundedCornerShape(19.dp))
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(19.dp),
            color = containerColor
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    @Composable
    private fun TranscriptBubble(isCaller: Boolean, text: String) {
        val scheme = MaterialTheme.colorScheme
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = if (isCaller) Alignment.Start else Alignment.End
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 12.dp,
                            topEnd = 12.dp,
                            bottomStart = if (isCaller) 4.dp else 12.dp,
                            bottomEnd = if (isCaller) 12.dp else 4.dp
                        )
                    )
                    .background(
                        if (isCaller) scheme.surfaceContainerHigh
                        else scheme.primaryContainer.copy(alpha = 0.85f)
                    )
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = if (isCaller) "Caller" else "Shiv",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isCaller) scheme.onSurfaceVariant else scheme.onPrimaryContainer.copy(alpha = 0.78f)
                    )
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = if (isCaller) scheme.onSurface else scheme.onPrimaryContainer
                    )
                }
            }
        }
    }

    private fun openFullScreen() {
        val ctx = overlayContext() ?: session.context
        CallHandoffController.openLiveFullScreen(ctx)
    }

    private class OverlayOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        fun start() {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            if (registry.currentState != Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
