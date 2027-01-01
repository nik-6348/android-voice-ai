package com.nik.voiceassistant.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.nik.voiceassistant.BuildConfig
import com.nik.voiceassistant.ICallAudioInjectionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Client-side manager for Shizuku's UID 2000 CallAudioInjectionService.
 * Lets Settings (and later VoiceSession) probe and test non-root direct call audio injection
 * on devices where hardware AEC blocks speakerphone acoustic coupling (e.g., Moto Edge 50 Fusion).
 */
object ShizukuCallBridge {
    private const val TAG = "ShizukuCallBridge"
    private const val REQ_CODE = 4201
    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    /** Verified working non-root uplink strategy on Moto Edge 50 Fusion (opens IN_CALL_MUSIC / PAL_STREAM_VOICE_CALL_MUSIC). */
    const val STRATEGY_IN_CALL_MUSIC = CallAudioInjectionService.STRATEGY_TELEPHONY_TX_COMM
    const val SOURCE_VOICE_DOWNLINK = 3
    const val SOURCE_VOICE_CALL = 4
    private const val GEMINI_OUT_RATE = 24000
    private const val DOWNLINK_RATE = 16000

    data class BridgeState(
        val installed: Boolean = false,
        val binderAlive: Boolean = false,
        val permissionGranted: Boolean = false,
        val serviceBound: Boolean = false,
        val lastOutput: String = ""
    )

    private val _state = MutableStateFlow(BridgeState())
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    // Serializes all Shizuku stream start/stop transitions so an async exitCallCoupling()
    // can never race ahead/behind a subsequent enterCallCoupling() during rapid handover.
    private val streamExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shizuku-stream-ctrl").apply { isDaemon = true }
    }

    @Volatile private var service: ICallAudioInjectionService? = null
    private val clientDeathToken: IBinder = android.os.Binder()
    private var appContext: Context? = null
    private var listenersRegistered = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        Log.i(TAG, "Shizuku binder received")
        refreshState()
        if (_state.value.binderAlive && _state.value.permissionGranted && !_state.value.serviceBound) {
            bindService()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        Log.w(TAG, "Shizuku binder dead")
        service = null
        refreshState()
        ShizukuAutoStarter.onBinderDied(appContext)
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            Log.i(TAG, "Shizuku permission result: granted=$granted")
            refreshState()
            if (granted) bindService()
        }
    }

    private val serviceArgs by lazy {
        val ctx = appContext ?: error("ShizukuCallBridge not initialized")
        Shizuku.UserServiceArgs(ComponentName(ctx.packageName, CallAudioInjectionService::class.java.name))
            .daemon(false)
            .processNameSuffix("call_audio_svc")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                val iface = ICallAudioInjectionService.Stub.asInterface(binder)
                service = iface
                Log.i(TAG, "CallAudioInjectionService connected")
                runCatching { iface.registerClientDeathToken(clientDeathToken) }
                    .onFailure { Log.w(TAG, "registerClientDeathToken failed: ${it.message}") }
                val status = runCatching { iface.status }.getOrNull().orEmpty()
                _state.value = _state.value.copy(serviceBound = true, lastOutput = status)
                // Self-grant WRITE_SECURE_SETTINGS via UID 2000 so Shiv can re-enable Wireless Debugging after reboot without a PC
                streamExecutor.execute {
                    runCatching { iface.ensureSelfWriteSecureSettings() }
                    appContext?.let { ShizukuAutoStarter.refreshSnapshot(it) }
                }
            }
            refreshState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "CallAudioInjectionService disconnected")
            service = null
            refreshState()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (!listenersRegistered) {
            listenersRegistered = true
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionListener)
            }.onFailure {
                Log.w(TAG, "Failed registering Shizuku listeners: ${it.message}")
            }
        }
        refreshState()
    }

    fun refreshState() {
        val ctx = appContext
        val installed = if (ctx != null) {
            runCatching {
                ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
                true
            }.getOrDefault(false)
        } else false

        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = if (alive) {
            runCatching {
                !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else false

        val bound = service?.asBinder()?.pingBinder() == true
        if (!bound) service = null

        _state.value = _state.value.copy(
            installed = installed,
            binderAlive = alive,
            permissionGranted = granted,
            serviceBound = bound
        )
    }

    fun requestPermission() {
        refreshState()
        if (!_state.value.binderAlive) {
            _state.value = _state.value.copy(lastOutput = "Shizuku is not running. Start Shizuku via Wireless Debugging (or ADB) first.")
            return
        }
        runCatching {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refreshState()
                bindService()
            } else {
                Shizuku.requestPermission(REQ_CODE)
            }
        }.onFailure {
            _state.value = _state.value.copy(lastOutput = "Permission request failed: ${it.message}")
        }
    }

    fun bindService() {
        refreshState()
        val s = _state.value
        if (!s.binderAlive) {
            _state.value = s.copy(lastOutput = "Shizuku binder not alive. Open Shizuku and start it.")
            return
        }
        if (!s.permissionGranted) {
            requestPermission()
            return
        }
        runCatching {
            Shizuku.bindUserService(serviceArgs, serviceConnection)
            _state.value = _state.value.copy(lastOutput = "Binding shell audio service…")
        }.onFailure {
            _state.value = _state.value.copy(lastOutput = "bindUserService failed: ${it.message}")
        }
    }

    fun unbindService() {
        runCatching { service?.stopAllAudioAndReleaseMode() }
        runCatching {
            Shizuku.unbindUserService(serviceArgs, serviceConnection, true)
        }
        service = null
        refreshState()
    }

    /**
     * Toggles deterministic OS settings via UID 2000 in ~20ms without leaving the current screen.
     * Supports "wifi", "bluetooth", "mobile_data", "dark_mode", "dnd", "battery_saver", "location",
     * "statusbar". Returns false if Shizuku isn't ready.
     */
    fun setSystemToggle(feature: String, enabled: Boolean): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.setSystemSettingToggle(feature, enabled) }
            .onFailure { Log.w(TAG, "setSystemToggle($feature=$enabled) failed: ${it.message}") }
            .getOrDefault(false)
    }

    /** Sets manual screen brightness (0..100%) or restores auto-brightness when [percent] < 0. */
    fun setScreenBrightness(percent: Int): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.setScreenBrightness(percent) }
            .onFailure { Log.w(TAG, "setScreenBrightness($percent) failed: ${it.message}") }
            .getOrDefault(false)
    }

    fun injectTap(x: Int, y: Int, longPress: Boolean = false): Boolean {
        val svc = getBoundService() ?: return false
        val action = if (longPress) "long_press" else "tap"
        return runCatching { svc.injectInput(action, x, y, 0, 0, null) }
            .onFailure { Log.w(TAG, "injectTap($x,$y) failed: ${it.message}") }
            .getOrDefault(false)
    }

    fun injectSwipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.injectInput("swipe", x1, y1, x2, y2, null) }
            .onFailure { Log.w(TAG, "injectSwipe failed: ${it.message}") }
            .getOrDefault(false)
    }

    fun setMicMute(muted: Boolean): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.setMicMute(muted) }
            .onFailure { Log.w(TAG, "setMicMute($muted) failed: ${it.message}") }
            .getOrDefault(false)
    }

    fun getCallVolume(): Int {
        val svc = getBoundService() ?: return -1
        return runCatching { svc.callVolume }.getOrDefault(-1)
    }

    fun setCallVolume(index: Int): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.setCallVolume(index) }
            .onFailure { Log.w(TAG, "setCallVolume($index) failed: ${it.message}") }
            .getOrDefault(false)
    }

    suspend fun runProbe(): String = withContext(Dispatchers.IO) {
        val svc = service ?: return@withContext "Service not bound. Tap 'Connect Shell Service' first."
        val out = runCatching { svc.probeCapabilities() }
            .getOrElse { "Probe error: ${it.javaClass.simpleName}: ${it.message}" }
        Log.i(TAG, "\n$out")
        _state.value = _state.value.copy(lastOutput = out)
        out
    }

    suspend fun runVoipProbe(): String = withContext(Dispatchers.IO) {
        val svc = getBoundService() ?: return@withContext "Service not bound. Tap 'Connect Shell Service' first."
        val out = runCatching { svc.probeVoipAudioPolicy() }
            .getOrElse { "VoIP probe error: ${it.javaClass.simpleName}: ${it.message}" }
        Log.i(TAG, "\n$out")
        _state.value = _state.value.copy(lastOutput = out)
        out
    }

    suspend fun runPrivateMicProbe(): String = withContext(Dispatchers.IO) {
        val svc = getBoundService() ?: return@withContext "Service not bound. Tap 'Connect Shell Service' first."
        val out = runCatching { svc.probePrivateMicIsolation() }
            .getOrElse { "Private mic probe error: ${it.javaClass.simpleName}: ${it.message}" }
        Log.w(TAG, "\n$out")
        _state.value = _state.value.copy(lastOutput = out)
        out
    }

    fun appendProbeOutput(extra: String) {
        if (extra.isBlank()) return
        val combined = listOf(_state.value.lastOutput.trim(), extra.trim())
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        Log.w(TAG, "\n$extra")
        _state.value = _state.value.copy(lastOutput = combined)
    }

    suspend fun playTestBeep(strategy: Int, freqHz: Int = 660, durationMs: Int = 2500): String =
        withContext(Dispatchers.IO) {
            val svc = service ?: return@withContext "Service not bound. Tap 'Connect Shell Service' first."
            val out = runCatching { svc.playTestBeep(freqHz, durationMs, strategy) }
                .getOrElse { "Beep error: ${it.javaClass.simpleName}: ${it.message}" }
            Log.i(TAG, out)
            _state.value = _state.value.copy(lastOutput = out)
            out
        }

    @Volatile private var activeUplinkRate: Int = GEMINI_OUT_RATE
    @Volatile private var activeDownlinkSource: Int = -1
    @Volatile private var uplinkActive: Boolean = false
    @Volatile private var downlinkActive: Boolean = false

    fun getBoundService(): ICallAudioInjectionService? =
        service?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }

    fun isReady(): Boolean = getBoundService() != null

    @Volatile private var voipUplinkActive: Boolean = false
    @Volatile private var voipDownlinkActive: Boolean = false

    fun startVoipUplink(): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            val ok = runCatching { svc.startVoipUplink(DOWNLINK_RATE) }.getOrDefault(false)
            voipUplinkActive = ok
            if (ok) Log.i(TAG, "VoIP AudioPolicy uplink started (rate=$DOWNLINK_RATE)")
            ok
        }
    }

    /** Downsamples Gemini 24 kHz PCM16 -> 16 kHz and writes to VoIP AudioPolicy TX virtual mic. */
    fun writeVoipUplinkPcm24k(data: ByteArray, offset: Int, length: Int): Int {
        val svc = getBoundService() ?: return -1
        if (!voipUplinkActive || length < 6) return -1
        val inSamples = length / 2
        val outSamples = (inSamples / 3) * 2
        if (outSamples <= 0) return 0
        val out = ByteArray(outSamples * 2)
        var inIdx = 0
        var outIdx = 0
        while (inIdx + 2 < inSamples && outIdx + 1 < outSamples) {
            val base = offset + inIdx * 2
            val s0 = ((data[base].toInt() and 0xFF) or (data[base + 1].toInt() shl 8)).toShort().toInt()
            val s1 = ((data[base + 2].toInt() and 0xFF) or (data[base + 3].toInt() shl 8)).toShort().toInt()
            val s2 = ((data[base + 4].toInt() and 0xFF) or (data[base + 5].toInt() shl 8)).toShort().toInt()
            val avg = ((s1 + s2) / 2).toShort().toInt()
            out[outIdx * 2] = (s0 and 0xFF).toByte()
            out[outIdx * 2 + 1] = ((s0 shr 8) and 0xFF).toByte()
            out[(outIdx + 1) * 2] = (avg and 0xFF).toByte()
            out[(outIdx + 1) * 2 + 1] = ((avg shr 8) and 0xFF).toByte()
            inIdx += 3
            outIdx += 2
        }
        val written = runCatching { svc.writeVoipUplinkPcm(out, 0, out.size) }.getOrDefault(-1)
        return if (written >= 0) length else -1
    }

    fun startVoipDownlink(): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            val ok = runCatching { svc.startVoipDownlink(DOWNLINK_RATE) }.getOrDefault(false)
            voipDownlinkActive = ok
            if (ok) Log.i(TAG, "VoIP AudioPolicy downlink started (rate=$DOWNLINK_RATE)")
            ok
        }
    }

    fun readVoipDownlinkPcm(maxBytes: Int = 1024): ByteArray {
        val svc = getBoundService() ?: return ByteArray(0)
        if (!voipDownlinkActive) return ByteArray(0)
        return runCatching { svc.readVoipDownlinkPcm(maxBytes) }.getOrDefault(ByteArray(0))
    }

    fun stopVoipStreams() {
        runOnStreamExecutor(default = Unit) {
            stopVoipStreamsInternal()
        }
    }

    private fun stopVoipStreamsInternal() {
        val svc = getBoundService()
        val hadUp = voipUplinkActive
        val hadDl = voipDownlinkActive
        voipUplinkActive = false
        voipDownlinkActive = false
        if (svc != null && (hadUp || hadDl)) {
            Log.i(TAG, "Stopping VoIP AudioPolicy streams (uplink=$hadUp, downlink=$hadDl)")
            runCatching { svc.stopVoipUplink() }
            runCatching { svc.stopVoipDownlink() }
        }
    }

    /**
     * Ensures the Shizuku shell UserService is bound (useful after app reinstall / process restart
     * when a call arrives before MainActivity is opened).
     */
    suspend fun ensureBound(timeoutMs: Long = 3000L): Boolean {
        if (isReady()) return true
        refreshState()
        val s = _state.value
        if (!s.binderAlive || !s.permissionGranted) return false
        bindService()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isReady()) return true
            kotlinx.coroutines.delay(100L)
        }
        return isReady()
    }

    /**
     * Starts Shizuku IN_CALL_MUSIC uplink (USAGE_VOICE_COMMUNICATION -> TELEPHONY_TX)
     * in MODE_IN_CALL. Tries 24 kHz first (native Gemini Live output rate — zero resampling,
     * proven working on Moto Edge 50 Fusion), then falls back to 16 kHz.
     */
    fun startCallUplink(strategy: Int = STRATEGY_IN_CALL_MUSIC): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            for (rate in listOf(GEMINI_OUT_RATE, DOWNLINK_RATE)) {
                val ok = runCatching { svc.startUplink(rate, strategy) }.getOrDefault(false)
                if (ok) {
                    activeUplinkRate = rate
                    uplinkActive = true
                    Log.i(TAG, "Direct call uplink started (strategy=$strategy, rate=$rate)")
                    return@runOnStreamExecutor true
                }
            }
            uplinkActive = false
            Log.w(TAG, "Failed to start direct call uplink (strategy=$strategy)")
            false
        }
    }

    /** Writes 24kHz 16-bit mono PCM from Gemini into the active Shizuku IN_CALL_MUSIC uplink. */
    fun writeCallUplinkPcm24k(data: ByteArray, offset: Int, length: Int): Int {
        val svc = getBoundService() ?: return -1
        if (!uplinkActive || length <= 0) return -1
        return runCatching {
            val payload = if (activeUplinkRate == GEMINI_OUT_RATE) {
                if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
            } else {
                resamplePcm16Mono(data, offset, length, GEMINI_OUT_RATE, activeUplinkRate)
            }
            if (payload.isEmpty()) return@runCatching 0
            // Keep Binder transactions modest for low latency and stability
            val chunkMax = 4096
            var pos = 0
            var totalWritten = 0
            while (pos < payload.size) {
                val len = minOf(chunkMax, payload.size - pos)
                val slice = if (pos == 0 && len == payload.size) payload else payload.copyOfRange(pos, pos + len)
                val w = svc.writeUplinkPcm(slice, 0, slice.size)
                if (w < 0) return@runCatching w
                totalWritten += w
                pos += len
            }
            if (activeUplinkRate == GEMINI_OUT_RATE) totalWritten else length
        }.getOrElse {
            Log.w(TAG, "writeCallUplinkPcm24k error: ${it.message}")
            -1
        }
    }

    /**
     * Starts caller downlink capture at 16kHz mono PCM.
     * Prefers VOICE_DOWNLINK (caller-only, enables clean full-duplex barge-in) unless [preferSource]
     * requests VOICE_CALL (mixed TX+RX) directly; falls back automatically on failure.
     * Returns the chosen source (3 or 4), or -1 on failure.
     */
    fun startCallDownlink(
        sampleRate: Int = DOWNLINK_RATE,
        preferSource: Int = SOURCE_VOICE_DOWNLINK
    ): Int {
        val svc = getBoundService() ?: return -1
        return runOnStreamExecutor(default = -1) {
            val order = if (preferSource == SOURCE_VOICE_CALL) {
                listOf(SOURCE_VOICE_CALL, SOURCE_VOICE_DOWNLINK)
            } else {
                listOf(SOURCE_VOICE_DOWNLINK, SOURCE_VOICE_CALL)
            }
            for (src in order) {
                val ok = runCatching { svc.startDownlink(sampleRate, src) }.getOrDefault(false)
                if (ok) {
                    activeDownlinkSource = src
                    downlinkActive = true
                    Log.i(TAG, "Direct call downlink started (source=$src, rate=$sampleRate)")
                    return@runOnStreamExecutor src
                }
            }
            activeDownlinkSource = -1
            downlinkActive = false
            Log.w(TAG, "Failed to start direct call downlink")
            -1
        }
    }

    fun readCallDownlinkPcm(maxBytes: Int = 1024): ByteArray {
        val svc = getBoundService() ?: return ByteArray(0)
        if (!downlinkActive) return ByteArray(0)
        return runCatching { svc.readDownlinkPcm(maxBytes) }.getOrDefault(ByteArray(0))
    }

    fun beginPrivateMicCapture(sampleRate: Int = DOWNLINK_RATE): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            runCatching { svc.beginPrivateMicCapture(sampleRate) }.getOrDefault(false)
        }
    }

    fun beginPrivateMicCaptureWithSource(sampleRate: Int = DOWNLINK_RATE, audioSource: Int): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            runCatching { svc.beginPrivateMicCaptureWithSource(sampleRate, audioSource) }.getOrDefault(false)
        }
    }

    fun readPrivateMicPcm(maxBytes: Int = 1024): ByteArray {
        val svc = getBoundService() ?: return ByteArray(0)
        return runCatching { svc.readPrivateMicPcm(maxBytes) }.getOrDefault(ByteArray(0))
    }

    fun endPrivateMicCapture(restoreMuted: Boolean): Boolean {
        val svc = getBoundService() ?: return false
        return runOnStreamExecutor(default = false) {
            runCatching { svc.endPrivateMicCapture(restoreMuted) }.getOrDefault(false)
        }
    }

    fun activeDownlinkSource(): Int = activeDownlinkSource

    fun stopCallStreams() {
        runOnStreamExecutor(default = Unit) {
            stopCallStreamsInternal()
        }
    }

    fun stopAllStreamsBlocking() {
        runOnStreamExecutor(default = Unit) {
            stopCallStreamsInternal()
            stopVoipStreamsInternal()
        }
    }

    private fun stopCallStreamsInternal() {
        val svc = getBoundService()
        if (uplinkActive || downlinkActive) {
            Log.i(TAG, "Stopping direct call streams (uplink=$uplinkActive, downlink=$downlinkActive)")
        }
        uplinkActive = false
        downlinkActive = false
        activeDownlinkSource = -1
        if (svc != null) {
            runCatching { svc.endPrivateMicCapture(false) }
            runCatching { svc.stopUplink() }
            runCatching { svc.stopDownlink() }
        }
    }

    private fun <T> runOnStreamExecutor(default: T, block: () -> T): T {
        return try {
            streamExecutor.submit<T> { block() }.get(4, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Stream control call failed/timed out: ${e.message}")
            default
        }
    }

    fun acceptRingingCall(): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.acceptRingingCall() }
            .onFailure { Log.w(TAG, "acceptRingingCall error: ${it.message}") }
            .getOrDefault(false)
    }

    fun endCall(): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.endCall() }
            .onFailure { Log.w(TAG, "endCall error: ${it.message}") }
            .getOrDefault(false)
    }

    fun getCallState(): Int {
        val svc = getBoundService() ?: return 0
        return runCatching { svc.callState }.getOrDefault(0)
    }

    /**
     * Streams a cryptographically verified APK from private internal storage into Android's
     * PackageInstaller via Shizuku UID 2000 (`cmd package install-*`) using a pinned read-only FD.
     */
    suspend fun installVerifiedApk(apkFile: java.io.File): Result<String> = withContext(Dispatchers.IO) {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Verified APK missing or empty"))
        }
        if (!ensureBound(3500L)) {
            return@withContext Result.failure(IllegalStateException("Shizuku shell service is not bound"))
        }
        val svc = getBoundService()
            ?: return@withContext Result.failure(IllegalStateException("Shizuku binder disconnected"))

        val pfd = try {
            android.os.ParcelFileDescriptor.open(apkFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }

        try {
            val response = svc.installPackageFromFd(pfd, apkFile.length())
            if (response != null && response.startsWith("OK:")) {
                Result.success(response.removePrefix("OK:"))
            } else {
                Result.failure(RuntimeException(response ?: "Unknown Shizuku install failure"))
            }
        } catch (e: android.os.DeadObjectException) {
            // PackageManagerService may kill the process mid-commit right as the new APK installs
            Result.success("committed")
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { pfd.close() }
        }
    }

    /** Simple linear resampler for 16-bit signed mono PCM (used only if 24kHz uplink fails). */
    private fun resamplePcm16Mono(
        src: ByteArray,
        offset: Int,
        length: Int,
        inRate: Int,
        outRate: Int
    ): ByteArray {
        val inSamples = length / 2
        if (inSamples <= 0 || inRate <= 0 || outRate <= 0) return ByteArray(0)
        if (inRate == outRate) return src.copyOfRange(offset, offset + inSamples * 2)
        val outSamples = maxOf(1, ((inSamples.toLong() * outRate) / inRate).toInt())
        val out = ByteArray(outSamples * 2)
        val ratio = inRate.toDouble() / outRate.toDouble()
        for (i in 0 until outSamples) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, inSamples - 1)
            val next = minOf(idx + 1, inSamples - 1)
            val frac = pos - idx
            val s0 = ((src[offset + idx * 2].toInt() and 0xFF) or (src[offset + idx * 2 + 1].toInt() shl 8)).toShort().toDouble()
            val s1 = ((src[offset + next * 2].toInt() and 0xFF) or (src[offset + next * 2 + 1].toInt() shl 8)).toShort().toDouble()
            val sample = (s0 + (s1 - s0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return out
    }
}
