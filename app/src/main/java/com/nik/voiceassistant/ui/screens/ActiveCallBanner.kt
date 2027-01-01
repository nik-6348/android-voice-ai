package com.nik.voiceassistant.ui.screens

import android.content.Intent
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.telecom.CallBannerMode
import com.nik.voiceassistant.telecom.CallNotificationLogic
import com.nik.voiceassistant.telecom.InCallCoordinator
import kotlinx.coroutines.delay

/**
 * Sticky top pill rendered inside Shiv's Phone app whenever a cellular or Shiv/VoIP call is active,
 * allowing one-tap return to the call screen or immediate hang-up (matching Google/iOS Dialer UX).
 */
@Composable
fun ActiveCallDialerBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val inCall by InCallCoordinator.uiState.collectAsState()
    val handoff by CallHandoffController.state.collectAsState()
    val ui = remember(inCall, handoff) { CallNotificationLogic.resolve(inCall, handoff) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ui.visible, ui.chronometerBaseMs) {
        while (ui.visible && ui.useChronometer) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    AnimatedVisibility(
        visible = ui.visible,
        enter = fadeIn(tween(180)) + expandVertically(tween(220)),
        exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
    ) {
        val pulse = rememberInfiniteTransition(label = "dialer_active_call")
        val dotAlpha by pulse.animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(tween(750, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "dot_alpha"
        )
        val accent by animateColorAsState(
            targetValue = when (ui.mode) {
                CallBannerMode.ACTIVE -> Color(0xFF22C55E)
                CallBannerMode.INCOMING_RINGING -> Color(0xFF38BDF8)
                CallBannerMode.HOLDING -> Color(0xFFF59E0B)
                else -> Color(0xFF38BDF8)
            },
            label = "banner_accent"
        )

        val elapsedSec = if (ui.useChronometer && ui.chronometerBaseMs > 0L) {
            ((nowMs - ui.chronometerBaseMs) / 1000L).coerceAtLeast(0L)
        } else 0L
        val statusLine = when {
            ui.useChronometer -> {
                val timer = "%02d:%02d".format(elapsedSec / 60L, elapsedSec % 60L)
                val prefix = if (ui.shivPhase == CallHandoffController.Phase.SHIV_ACTIVE) "Shiv AI" else "Active call"
                "$prefix • $timer • Tap to return"
            }
            ui.mode == CallBannerMode.INCOMING_RINGING -> "Incoming call • Tap to answer"
            ui.mode == CallBannerMode.HOLDING -> "On hold • Tap to return"
            ui.mode == CallBannerMode.DIALING -> "Calling… • Tap to open"
            else -> ui.subtitle
        }

        Surface(
            onClick = {
                if (ui.isCellular) {
                    InCallCoordinator.launchInCallScreen(context)
                } else {
                    runCatching {
                        context.startActivity(
                            Intent(context, MainActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                )
                            }
                        )
                    }
                }
            },
            shape = RoundedCornerShape(18.dp),
            color = accent.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.PhoneInTalk,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier
                            .size(18.dp)
                            .alpha(if (ui.mode == CallBannerMode.ACTIVE || ui.mode == CallBannerMode.INCOMING_RINGING) dotAlpha else 1f)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ui.callerTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.20f),
                    border = BorderStroke(0.8.dp, accent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "Return",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEF4444))
                        .clickable {
                            val id = ui.primaryCallId
                            if (id != null) {
                                InCallCoordinator.disconnect(id)
                            } else {
                                CallHandoffController.handleNotificationAction(
                                    context,
                                    CallHandoffController.ACTION_END_CALL
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.CallEnd,
                        contentDescription = "End call",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}
