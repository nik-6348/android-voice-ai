@file:Suppress("DEPRECATION")

package com.nik.voiceassistant.telecom

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.util.Log
import com.nik.voiceassistant.data.dialer.T9DialerLogic
import com.nik.voiceassistant.service.CallHandoffController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Coordinates active `android.telecom.Call` instances bound through [ShivInCallService] when Shiv
 * is set as the device's opt-in Default Phone app (`ROLE_DIALER`), keeping Proximity lock,
 * Hold/Swap/Merge/DTMF, audio routing, and 1-tap `Send to Shiv` completely synchronized.
 */
object InCallCoordinator {
    private const val TAG = "InCallCoordinator"

    data class ManagedCallSnapshot(
        val id: String,
        val displayName: String,
        val number: String,
        val state: Int,
        val isIncoming: Boolean,
        val connectedAtMs: Long,
        val canHold: Boolean,
        val canMerge: Boolean,
        val isConference: Boolean
    ) {
        val stateLabel: String
            get() = when (state) {
                Call.STATE_RINGING -> "Incoming"
                Call.STATE_DIALING -> "Dialing…"
                Call.STATE_CONNECTING -> "Connecting…"
                Call.STATE_ACTIVE -> "Connected"
                Call.STATE_HOLDING -> "On Hold"
                Call.STATE_DISCONNECTING -> "Ending…"
                Call.STATE_DISCONNECTED -> "Ended"
                else -> "Calling"
            }
    }

    data class UiState(
        val calls: List<ManagedCallSnapshot> = emptyList(),
        val primaryCallId: String? = null,
        val muted: Boolean = false,
        val audioRoute: Int = CallAudioState.ROUTE_EARPIECE,
        val supportedRoutes: Int = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER
    ) {
        val primaryCall: ManagedCallSnapshot?
            get() = calls.firstOrNull { it.id == primaryCallId }
                ?: calls.firstOrNull { it.state == Call.STATE_ACTIVE }
                ?: calls.firstOrNull { it.state == Call.STATE_RINGING }
                ?: calls.firstOrNull()
    }

    private val activeCalls = CopyOnWriteArrayList<Call>()
    private val callIds = LinkedHashMap<Call, String>()
    private val callConnectedTimes = LinkedHashMap<String, Long>()
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val contactNameCache = ConcurrentHashMap<String, String>()
    @Volatile private var dtmfStopJob: kotlinx.coroutines.Job? = null

    @Volatile private var appContext: Context? = null
    @Volatile private var boundService: InCallService? = null
    @Volatile private var proximityLock: PowerManager.WakeLock? = null

    fun attachService(svc: InCallService?) {
        if (svc != null) appContext = svc.applicationContext
        boundService = svc
        if (svc == null) {
            releaseProximityLock()
            activeCalls.clear()
            contactNameCache.clear()
            synchronized(callIds) {
                callIds.clear()
                callConnectedTimes.clear()
            }
            _uiState.value = UiState()
        }
    }

    fun onCallAdded(context: Context, call: Call) {
        appContext = context.applicationContext
        val id = synchronized(callIds) {
            callIds.getOrPut(call) { "call_${System.nanoTime()}" }
        }
        if (call.state == Call.STATE_ACTIVE) {
            synchronized(callIds) { callConnectedTimes.putIfAbsent(id, System.currentTimeMillis()) }
        }
        if (!activeCalls.contains(call)) activeCalls.add(call)
        call.registerCallback(object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state == Call.STATE_ACTIVE) {
                    synchronized(callIds) { callConnectedTimes.putIfAbsent(id, System.currentTimeMillis()) }
                }
                publishSnapshots()
                updateProximityLock(context)
            }

            override fun onDetailsChanged(call: Call, details: Call.Details?) {
                publishSnapshots()
            }

            override fun onCallDestroyed(call: Call) {
                onCallRemoved(context, call)
            }
        })
        publishSnapshots()
        updateProximityLock(context)
        launchInCallScreen(context)
    }

    fun onCallRemoved(context: Context, call: Call) {
        activeCalls.remove(call)
        val id = synchronized(callIds) { callIds.remove(call) }
        if (id != null) synchronized(callIds) { callConnectedTimes.remove(id) }
        if (activeCalls.isEmpty()) contactNameCache.clear()
        publishSnapshots()
        updateProximityLock(context)
    }

    fun onAudioStateChanged(context: Context, state: CallAudioState?) {
        if (state == null) return
        _uiState.value = _uiState.value.copy(
            muted = state.isMuted,
            audioRoute = state.route,
            supportedRoutes = state.supportedRouteMask
        )
        updateProximityLock(context)
    }

    fun answerPrimary() {
        findCall(_uiState.value.primaryCall?.id)?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun rejectPrimary() {
        findCall(_uiState.value.primaryCall?.id)?.reject(false, null)
    }

    fun disconnect(callId: String? = null) {
        val target = findCall(callId ?: _uiState.value.primaryCall?.id) ?: return
        target.disconnect()
    }

    fun toggleHold(callId: String? = null) {
        val target = findCall(callId ?: _uiState.value.primaryCall?.id) ?: return
        if (target.state == Call.STATE_HOLDING) target.unhold() else target.hold()
    }

    fun canHoldPrimaryCall(): Boolean {
        val snap = _uiState.value.primaryCall ?: return false
        val target = findCall(snap.id) ?: return false
        val caps = target.details?.callCapabilities ?: 0
        val supportsHold = (caps and Call.Details.CAPABILITY_SUPPORT_HOLD) != 0 ||
            (caps and Call.Details.CAPABILITY_HOLD) != 0
        return supportsHold && (target.state == Call.STATE_ACTIVE || target.state == Call.STATE_HOLDING)
    }

    fun isPrimaryCallHolding(): Boolean {
        val snap = _uiState.value.primaryCall ?: return false
        val target = findCall(snap.id) ?: return false
        return target.state == Call.STATE_HOLDING
    }

    fun setPrimaryCallHeld(held: Boolean): Boolean {
        val target = findCall(_uiState.value.primaryCall?.id) ?: return false
        if (held) {
            if (target.state == Call.STATE_HOLDING) return true
            if (target.state != Call.STATE_ACTIVE || !canHoldPrimaryCall()) return false
            target.hold()
            return true
        } else {
            if (target.state == Call.STATE_HOLDING) {
                target.unhold()
                return true
            }
            return false
        }
    }

    fun mergeCalls() {
        val primary = findCall(_uiState.value.primaryCall?.id) ?: return
        val other = activeCalls.firstOrNull { it !== primary } ?: return
        primary.conference(other)
    }

    fun swapCalls() {
        val held = activeCalls.firstOrNull { it.state == Call.STATE_HOLDING }
        if (held != null) {
            held.unhold()
        } else {
            findCall(_uiState.value.primaryCall?.id)?.swapConference()
        }
    }

    fun toggleMute() {
        val next = !_uiState.value.muted
        boundService?.setMuted(next)
    }

    fun setMuted(muted: Boolean) {
        boundService?.setMuted(muted)
    }

    fun cycleAudioRoute() {
        val cur = _uiState.value
        val hasBt = (cur.supportedRoutes and CallAudioState.ROUTE_BLUETOOTH) != 0
        val nextRoute = when (cur.audioRoute) {
            CallAudioState.ROUTE_EARPIECE -> if (hasBt) CallAudioState.ROUTE_BLUETOOTH else CallAudioState.ROUTE_SPEAKER
            CallAudioState.ROUTE_BLUETOOTH -> CallAudioState.ROUTE_SPEAKER
            CallAudioState.ROUTE_SPEAKER -> CallAudioState.ROUTE_EARPIECE
            else -> CallAudioState.ROUTE_SPEAKER
        }
        boundService?.setAudioRoute(nextRoute)
    }

    fun setAudioRoute(route: Int) {
        boundService?.setAudioRoute(route)
    }

    fun sendDtmf(digit: Char) {
        val target = findCall(_uiState.value.primaryCall?.id) ?: return
        dtmfStopJob?.cancel()
        runCatching { target.stopDtmfTone() }
        runCatching { target.playDtmfTone(digit) }
        dtmfStopJob = ioScope.launch {
            kotlinx.coroutines.delay(180L)
            runCatching { target.stopDtmfTone() }
        }
    }

    fun sendToShiv(context: Context) {
        val primary = findCall(_uiState.value.primaryCall?.id)
        if (primary != null && primary.state == Call.STATE_RINGING) {
            primary.answer(VideoProfile.STATE_AUDIO_ONLY)
        }
        CallHandoffController.init(context)
        CallHandoffController.sendToShiv(context)
    }

    private fun findCall(id: String?): Call? {
        if (id == null) return activeCalls.firstOrNull()
        return synchronized(callIds) {
            callIds.entries.firstOrNull { it.value == id }?.key
        }
    }

    private fun publishSnapshots() {
        val snaps = activeCalls.map { call ->
            val id = synchronized(callIds) { callIds[call] ?: "call_${call.hashCode()}" }
            val details = call.details
            val number = details?.handle?.schemeSpecificPart?.trim().orEmpty()
            val cacheKey = T9DialerLogic.normalizeDigits(number).let { d ->
                if (d.length >= 10) d.takeLast(10) else d.ifEmpty { number }
            }
            val telecomName = details?.contactDisplayName?.trim()
                ?.takeIf { !T9DialerLogic.isNumericLabel(it, number) }
                ?: details?.callerDisplayName?.trim()?.takeIf { !T9DialerLogic.isNumericLabel(it, number) }
            val cachedContact = if (cacheKey.isNotBlank()) contactNameCache[cacheKey]?.takeIf { it.isNotBlank() } else null
            val resolvedName = telecomName ?: cachedContact
            val ctx = appContext ?: boundService
            if (resolvedName == null && number.isNotBlank() && cacheKey.isNotBlank() && ctx != null &&
                !contactNameCache.containsKey(cacheKey)
            ) {
                // Sentinel avoids duplicate queries while async ContactsContract lookup runs on IO
                contactNameCache[cacheKey] = ""
                ioScope.launch {
                    val found = T9DialerLogic.resolveContactName(ctx, number).orEmpty()
                    contactNameCache[cacheKey] = found
                    if (found.isNotBlank()) {
                        CallHandoffController.updateResolvedCallerIdentity(ctx, number, found)
                        publishSnapshots()
                    }
                }
            } else if (!resolvedName.isNullOrBlank() && ctx != null) {
                CallHandoffController.updateResolvedCallerIdentity(ctx, number, resolvedName)
            }
            val name = resolvedName ?: number.ifBlank { "Unknown" }
            val caps = details?.callCapabilities ?: 0
            val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) details?.callDirection else null
            val incoming = call.state == Call.STATE_RINGING || dir == Call.Details.DIRECTION_INCOMING
            val connMs = synchronized(callIds) { callConnectedTimes[id] ?: details?.connectTimeMillis ?: 0L }
            val isConf = ((details?.callProperties ?: 0) and Call.Details.PROPERTY_CONFERENCE) != 0
            ManagedCallSnapshot(
                id = id,
                displayName = name,
                number = number,
                state = call.state,
                isIncoming = incoming,
                connectedAtMs = connMs,
                canHold = (caps and Call.Details.CAPABILITY_SUPPORT_HOLD) != 0,
                canMerge = (caps and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0 || activeCalls.size > 1,
                isConference = isConf
            )
        }
        val prevPrimary = _uiState.value.primaryCallId
        val nextPrimary = snaps.firstOrNull { it.id == prevPrimary }?.id ?: snaps.firstOrNull()?.id
        _uiState.value = _uiState.value.copy(calls = snaps, primaryCallId = nextPrimary)
    }

    private fun updateProximityLock(context: Context) {
        val cur = _uiState.value
        val hasOngoing = cur.calls.any {
            it.state == Call.STATE_ACTIVE || it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING
        }
        val isEarpiece = (cur.audioRoute and CallAudioState.ROUTE_EARPIECE) != 0
        if (hasOngoing && isEarpiece) {
            acquireProximityLock(context)
        } else {
            releaseProximityLock()
        }
    }

    private fun acquireProximityLock(context: Context) {
        try {
            val pm = context.applicationContext.getSystemService(PowerManager::class.java) ?: return
            if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
            val existing = proximityLock
            if (existing?.isHeld == true) return
            val lock = existing ?: pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "Shiv:InCallProximity").also {
                proximityLock = it
            }
            lock.acquire(60 * 60_000L)
        } catch (e: Exception) {
            Log.w(TAG, "Proximity WakeLock unavailable: ${e.message}")
        }
    }

    private fun releaseProximityLock() {
        runCatching {
            val lock = proximityLock
            if (lock?.isHeld == true) {
                lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        }
    }

    fun launchInCallScreen(context: Context) {
        if (_uiState.value.calls.isEmpty()) return
        runCatching {
            context.startActivity(
                Intent(context, ShivInCallActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
            )
        }
    }
}
