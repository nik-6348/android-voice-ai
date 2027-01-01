package com.nik.voiceassistant.telecom

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.Call
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.R
import com.nik.voiceassistant.service.CallHandoffActionReceiver
import com.nik.voiceassistant.service.CallHandoffController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal enum class CallBannerMode {
    NONE,
    INCOMING_RINGING,
    DIALING,
    ACTIVE,
    HOLDING
}

internal data class ResolvedCallNotificationUi(
    val visible: Boolean,
    val mode: CallBannerMode,
    val callerTitle: String,
    val subtitle: String,
    val chronometerBaseMs: Long,
    val useChronometer: Boolean,
    val isCellular: Boolean,
    val primaryCallId: String?,
    val shivPhase: CallHandoffController.Phase
)

internal object CallNotificationLogic {
    fun resolve(
        inCall: InCallCoordinator.UiState,
        handoff: CallHandoffController.HandoffState
    ): ResolvedCallNotificationUi {
        val primary = inCall.primaryCall
        val shivActive = handoff.phase == CallHandoffController.Phase.SHIV_ACTIVE
        val shivPaused = handoff.phase == CallHandoffController.Phase.SHIV_PAUSED

        if (primary != null &&
            primary.state != Call.STATE_DISCONNECTED &&
            primary.state != Call.STATE_DISCONNECTING
        ) {
            val baseName = primary.displayName.trim()
                .ifBlank { primary.number.trim() }
                .ifBlank { handoff.callerLabel.trim() }
                .ifBlank { "Active call" }
            val extraCount = (inCall.calls.size - 1).coerceAtLeast(0)
            val callerTitle = if (extraCount > 0) "$baseName (+$extraCount)" else baseName

            val mode = when (primary.state) {
                Call.STATE_RINGING -> CallBannerMode.INCOMING_RINGING
                Call.STATE_ACTIVE -> CallBannerMode.ACTIVE
                Call.STATE_HOLDING -> CallBannerMode.HOLDING
                else -> CallBannerMode.DIALING
            }

            val subtitle = when (mode) {
                CallBannerMode.INCOMING_RINGING -> if (handoff.autoAnswerRemainingSec > 0) {
                    "Incoming call • Shiv auto-answer in ${handoff.autoAnswerRemainingSec}s"
                } else {
                    "Incoming call"
                }
                CallBannerMode.ACTIVE -> when {
                    shivActive -> "Shiv AI speaking with caller"
                    shivPaused -> "Shiv AI paused • Ongoing call"
                    else -> "Ongoing call • Tap to return"
                }
                CallBannerMode.HOLDING -> if (shivPaused || shivActive) {
                    "Call on hold • Shiv standby"
                } else {
                    "Call on hold • Tap to return"
                }
                CallBannerMode.DIALING -> "Calling… • Tap to open"
                CallBannerMode.NONE -> ""
            }

            val showChrono = mode == CallBannerMode.ACTIVE && primary.connectedAtMs > 0L
            return ResolvedCallNotificationUi(
                visible = true,
                mode = mode,
                callerTitle = callerTitle,
                subtitle = subtitle,
                chronometerBaseMs = if (showChrono) primary.connectedAtMs else 0L,
                useChronometer = showChrono,
                isCellular = true,
                primaryCallId = primary.id,
                shivPhase = handoff.phase
            )
        }

        val voipVisible = handoff.phase != CallHandoffController.Phase.IDLE &&
            (handoff.isVoipCall || shivActive || shivPaused || handoff.phase == CallHandoffController.Phase.USER_CALL)
        if (voipVisible) {
            val mode = when (handoff.phase) {
                CallHandoffController.Phase.RINGING -> CallBannerMode.INCOMING_RINGING
                CallHandoffController.Phase.SHIV_PAUSED -> CallBannerMode.HOLDING
                else -> CallBannerMode.ACTIVE
            }
            val subtitle = when {
                mode == CallBannerMode.INCOMING_RINGING -> "Incoming call"
                shivActive -> "Shiv AI on call • Tap to open"
                shivPaused -> "Shiv AI paused • Tap to return"
                else -> "Active call • Tap to return"
            }
            val showChrono = mode == CallBannerMode.ACTIVE && handoff.callStartedAtMs > 0L
            return ResolvedCallNotificationUi(
                visible = true,
                mode = mode,
                callerTitle = handoff.callerLabel.trim().ifBlank { "Active call" },
                subtitle = subtitle,
                chronometerBaseMs = if (showChrono) handoff.callStartedAtMs else 0L,
                useChronometer = showChrono,
                isCellular = false,
                primaryCallId = null,
                shivPhase = handoff.phase
            )
        }

        return ResolvedCallNotificationUi(
            visible = false,
            mode = CallBannerMode.NONE,
            callerTitle = "",
            subtitle = "",
            chronometerBaseMs = 0L,
            useChronometer = false,
            isCellular = false,
            primaryCallId = null,
            shivPhase = CallHandoffController.Phase.IDLE
        )
    }
}

/**
 * Google-Dialer-style CallStyle ongoing/incoming notification & status-bar chronometer pill.
 */
object CallNotificationHelper {
    private const val TAG = "CallNotifHelper"
    private const val CHANNEL_ONGOING = "shiv_call_ongoing_v1"
    private const val CHANNEL_INCOMING = "shiv_call_incoming_v1"
    private const val NOTIF_ID = 4301

    const val ACTION_ANSWER_CALL = "com.nik.voiceassistant.telecom.ACTION_ANSWER_CALL"
    const val ACTION_DECLINE_CALL = "com.nik.voiceassistant.telecom.ACTION_DECLINE_CALL"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var started = false
    @Volatile private var channelsReady = false
    @Volatile private var lastPostedKey: String? = null

    fun init(context: Context) {
        val app = context.applicationContext
        ensureChannels(app)
        if (started) return
        started = true
        scope.launch {
            combine(
                InCallCoordinator.uiState,
                CallHandoffController.state
            ) { inCall, handoff ->
                CallNotificationLogic.resolve(inCall, handoff)
            }.collect { ui ->
                render(app, ui)
            }
        }
    }

    fun syncNow(context: Context) {
        val app = context.applicationContext
        ensureChannels(app)
        val ui = CallNotificationLogic.resolve(
            InCallCoordinator.uiState.value,
            CallHandoffController.state.value
        )
        render(app, ui)
    }

    fun cancel(context: Context) {
        lastPostedKey = null
        runCatching {
            context.applicationContext
                .getSystemService(NotificationManager::class.java)
                ?.cancel(NOTIF_ID)
        }
    }

    private fun ensureChannels(context: Context) {
        if (channelsReady || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // IMPORTANCE_DEFAULT (without sound/vibration) lets Android show the green status-bar CallStyle timer pill.
        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "Ongoing Calls",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Active call timer pill and return/hang-up controls."
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val incoming = NotificationChannel(
            CHANNEL_INCOMING,
            "Incoming Calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming call controls when screen or other apps are open."
            // Telecom/system already plays the user's ringtone.
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannels(listOf(ongoing, incoming))
        channelsReady = true
    }

    @SuppressLint("MissingPermission")
    private fun render(context: Context, ui: ResolvedCallNotificationUi) {
        if (!ui.visible) {
            cancel(context)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val renderKey = "${ui.mode}|${ui.callerTitle}|${ui.subtitle}|${ui.chronometerBaseMs}|${ui.shivPhase}|${ui.isCellular}"
        if (renderKey == lastPostedKey) return

        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val contentPi = openCallPendingIntent(context, ui.isCellular)
        val answerPi = selfActionPendingIntent(context, ACTION_ANSWER_CALL, 4310)
        val declinePi = selfActionPendingIntent(context, ACTION_DECLINE_CALL, 4311)
        val hangUpPi = handoffActionPendingIntent(context, CallHandoffController.ACTION_END_CALL, 4312)
        val channelId = if (ui.mode == CallBannerMode.INCOMING_RINGING) CHANNEL_INCOMING else CHANNEL_ONGOING

        val postedCallStyle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val person = Person.Builder()
                    .setName(ui.callerTitle)
                    .setImportant(true)
                    .build()
                val style = if (ui.mode == CallBannerMode.INCOMING_RINGING) {
                    Notification.CallStyle.forIncomingCall(person, declinePi, answerPi)
                } else {
                    Notification.CallStyle.forOngoingCall(person, hangUpPi)
                }
                val builder = Notification.Builder(context, channelId)
                    .setSmallIcon(R.drawable.ic_stat_nik)
                    .setContentTitle(ui.callerTitle)
                    .setContentText(ui.subtitle)
                    .setContentIntent(contentPi)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setOngoing(true)
                    .setOnlyAlertOnce(ui.mode != CallBannerMode.INCOMING_RINGING)
                    .setColorized(ui.mode != CallBannerMode.INCOMING_RINGING)
                    .setColor(0xFF16A34A.toInt())
                    .setFullScreenIntent(contentPi, ui.mode == CallBannerMode.INCOMING_RINGING)
                    .setStyle(style)

                if (ui.useChronometer && ui.chronometerBaseMs > 0L) {
                    builder.setWhen(ui.chronometerBaseMs)
                        .setShowWhen(true)
                        .setUsesChronometer(true)
                }
                addShivQuickAction(builder, context, ui)
                nm.notify(NOTIF_ID, builder.build())
                true
            }.onFailure { err ->
                Log.w(TAG, "CallStyle notify fallback triggered: ${err.message}")
            }.getOrDefault(false)
        } else {
            false
        }

        if (!postedCallStyle) {
            val fallback = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_stat_nik)
                .setContentTitle(ui.callerTitle)
                .setContentText(ui.subtitle)
                .setContentIntent(contentPi)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(ui.mode != CallBannerMode.INCOMING_RINGING)
                .setColor(0xFF16A34A.toInt())
                .setColorized(ui.mode != CallBannerMode.INCOMING_RINGING)
                .setPriority(
                    if (ui.mode == CallBannerMode.INCOMING_RINGING) NotificationCompat.PRIORITY_HIGH
                    else NotificationCompat.PRIORITY_DEFAULT
                )
            if (ui.useChronometer && ui.chronometerBaseMs > 0L) {
                fallback.setWhen(ui.chronometerBaseMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            if (ui.mode == CallBannerMode.INCOMING_RINGING) {
                fallback.addAction(0, "Decline", declinePi)
                fallback.addAction(0, "Answer", answerPi)
                fallback.addAction(
                    0,
                    "Shiv AI",
                    handoffActionPendingIntent(context, CallHandoffController.ACTION_SEND_TO_SHIV, 4313)
                )
            } else {
                fallback.addAction(0, "Hang up", hangUpPi)
                when (ui.shivPhase) {
                    CallHandoffController.Phase.SHIV_ACTIVE -> fallback.addAction(
                        0,
                        "Take Over",
                        handoffActionPendingIntent(context, CallHandoffController.ACTION_TAKE_OVER, 4314)
                    )
                    CallHandoffController.Phase.SHIV_PAUSED -> fallback.addAction(
                        0,
                        "Resume Shiv",
                        handoffActionPendingIntent(context, CallHandoffController.ACTION_RESUME_SHIV, 4315)
                    )
                    else -> fallback.addAction(
                        0,
                        "Shiv AI",
                        handoffActionPendingIntent(context, CallHandoffController.ACTION_SEND_TO_SHIV, 4313)
                    )
                }
            }
            runCatching { nm.notify(NOTIF_ID, fallback.build()) }
        }
        lastPostedKey = renderKey
    }

    private fun addShivQuickAction(
        builder: Notification.Builder,
        context: Context,
        ui: ResolvedCallNotificationUi
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val (title, action, reqCode) = when {
            ui.shivPhase == CallHandoffController.Phase.SHIV_ACTIVE -> Triple(
                "Take Over",
                CallHandoffController.ACTION_TAKE_OVER,
                4314
            )
            ui.shivPhase == CallHandoffController.Phase.SHIV_PAUSED -> Triple(
                "Resume Shiv",
                CallHandoffController.ACTION_RESUME_SHIV,
                4315
            )
            else -> Triple(
                "Shiv AI",
                CallHandoffController.ACTION_SEND_TO_SHIV,
                4313
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_stat_nik),
                title,
                handoffActionPendingIntent(context, action, reqCode)
            ).build()
        )
    }

    private fun openCallPendingIntent(context: Context, isCellular: Boolean): PendingIntent {
        val intent = if (isCellular) {
            Intent(context, ShivInCallActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        } else {
            Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        }
        return PendingIntent.getActivity(
            context,
            4309,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun selfActionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, ActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun handoffActionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, CallHandoffActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    class ActionReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_ANSWER_CALL -> {
                    if (InCallCoordinator.uiState.value.primaryCall != null) {
                        InCallCoordinator.answerPrimary()
                        InCallCoordinator.launchInCallScreen(context)
                    } else {
                        CallHandoffController.handleNotificationAction(
                            context,
                            CallHandoffController.ACTION_SEND_TO_SHIV
                        )
                    }
                }
                ACTION_DECLINE_CALL -> {
                    if (InCallCoordinator.uiState.value.primaryCall != null) {
                        InCallCoordinator.rejectPrimary()
                    } else {
                        CallHandoffController.handleNotificationAction(
                            context,
                            CallHandoffController.ACTION_END_CALL
                        )
                    }
                }
            }
        }
    }
}
