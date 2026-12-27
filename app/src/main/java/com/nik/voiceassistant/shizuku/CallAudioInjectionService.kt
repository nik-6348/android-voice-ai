package com.nik.voiceassistant.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.nik.voiceassistant.ICallAudioInjectionService
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.system.exitProcess

/**
 * Shizuku UserService executed under com.android.shell (UID 2000).
 * Tests and provides non-root PSTN call audio uplink injection (MODE_CALL_REDIRECT /
 * USAGE_CALL_ASSISTANT / AUDIO_DEVICE_OUT_TELEPHONY_TX) and downlink capture.
 */
@Suppress("unused")
class CallAudioInjectionService : ICallAudioInjectionService.Stub {

    companion object {
        private const val TAG = "CallAudioInjectSvc"

        // Hidden / @SystemApi Android audio constants
        private const val USAGE_CALL_ASSISTANT = 17
        private const val MODE_CALL_REDIRECT = 5
        private const val TYPE_TELEPHONY = 18 // AudioDeviceInfo.TYPE_TELEPHONY
        private const val AUDIO_SOURCE_VOICE_DOWNLINK = 3
        private const val AUDIO_SOURCE_VOICE_CALL = 4

        const val STRATEGY_CALL_ASSISTANT_REDIRECT = 0
        const val STRATEGY_CALL_ASSISTANT_DIRECT = 1
        const val STRATEGY_TELEPHONY_TX_COMM = 2
        const val STRATEGY_TELEPHONY_TX_ASSISTANT = 3
        const val STRATEGY_CALL_ASSISTANT_WITH_TX = 4

        fun strategyName(strategy: Int): String = when (strategy) {
            STRATEGY_CALL_ASSISTANT_REDIRECT -> "USAGE_CALL_ASSISTANT + MODE_CALL_REDIRECT"
            STRATEGY_CALL_ASSISTANT_DIRECT -> "USAGE_CALL_ASSISTANT (current mode)"
            STRATEGY_TELEPHONY_TX_COMM -> "USAGE_VOICE_COMMUNICATION -> TELEPHONY_TX"
            STRATEGY_TELEPHONY_TX_ASSISTANT -> "USAGE_CALL_ASSISTANT -> TELEPHONY_TX"
            STRATEGY_CALL_ASSISTANT_WITH_TX -> "CALL_REDIRECT + USAGE_CALL_ASSISTANT -> TELEPHONY_TX"
            else -> "Unknown($strategy)"
        }
    }

    private var appContext: Context? = null
    private var cachedAudioManager: AudioManager? = null
    private val modeCallbackBinder: IBinder = Binder()
    private var uplinkTrack: AudioTrack? = null
    private var uplinkPrevMode: Int? = null
    private var downlinkRecord: AudioRecord? = null
    private val audioLock = Any()

    constructor() {
        Log.i(TAG, "CallAudioInjectionService created (no-arg), uid=${Process.myUid()}")
        appContext = resolveShellContext(null)
    }

    constructor(context: Context) {
        Log.i(TAG, "CallAudioInjectionService created (with context), uid=${Process.myUid()}")
        appContext = resolveShellContext(context)
    }

    /**
     * Build a real UID-2000 `com.android.shell` AttributionSource.
     * Passing Shizuku's default app context causes AudioFlinger to reject createTrack/createRecord
     * with EX_SECURITY ("invalid attr {uid: 2000, packageName: com.nik.voiceassistant}").
     */
    private fun buildShellAttributionSource(): AttributionSource? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return AttributionSource.Builder(Process.myUid())
            .setPackageName("com.android.shell")
            .build()
    }

    private fun wrapAsShellContext(base: Context): Context {
        val shellAttr = buildShellAttributionSource()
        return object : ContextWrapper(base) {
            override fun getPackageName(): String = "com.android.shell"
            override fun getOpPackageName(): String = "com.android.shell"
            override fun getApplicationContext(): Context = this
            override fun getAttributionSource(): AttributionSource {
                return shellAttr ?: super.getAttributionSource()
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveShellContext(base: Context?): Context? {
        return try {
            val sysCtx = runCatching {
                val atClass = Class.forName("android.app.ActivityThread")
                val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
                    ?: atClass.getMethod("systemMain").invoke(null)
                atClass.getMethod("getSystemContext").invoke(currentAt) as Context
            }.getOrNull() ?: base ?: return null

            val pkgCtx = runCatching {
                sysCtx.createPackageContext(
                    "com.android.shell",
                    Context.CONTEXT_IGNORE_SECURITY
                )
            }.getOrElse { sysCtx }

            // Ensure even ContextImpl's own attributionSource is com.android.shell when possible.
            val attributedCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val shellAttr = buildShellAttributionSource()
                    val method = pkgCtx.javaClass.getMethod(
                        "createContext",
                        android.content.ContextParams::class.java
                    )
                    val params = android.content.ContextParams.Builder()
                        .setNextAttributionSource(shellAttr)
                        .build()
                    method.invoke(pkgCtx, params) as? Context ?: pkgCtx
                }.getOrDefault(pkgCtx)
            } else {
                pkgCtx
            }

            // Wrap to guarantee getPackageName(), getOpPackageName(), getApplicationContext(),
            // and getAttributionSource() all report com.android.shell (UID 2000).
            wrapAsShellContext(attributedCtx)
        } catch (t: Throwable) {
            Log.w(TAG, "resolveShellContext fallback failed: ${t.message}")
            base?.let(::wrapAsShellContext)
        }
    }

    private fun getContextOrThrow(): Context {
        val existing = appContext
        if (existing != null) return existing
        val resolved = resolveShellContext(null)
        appContext = resolved
        return resolved ?: throw IllegalStateException("No shell Context available in UserService")
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun audioManager(): AudioManager {
        cachedAudioManager?.let { return it }
        val ctx = getContextOrThrow()
        // Try constructing AudioManager with our wrapped shell Context so mApplicationContext is non-null.
        val direct = runCatching {
            val ctor = AudioManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            ctor.newInstance(ctx)
        }.getOrNull()
        val am = direct ?: ctx.getSystemService(AudioManager::class.java)
        // Patch mApplicationContext / mOriginalContext if Android left them null in a shell UserService.
        for (fieldName in listOf("mApplicationContext", "mOriginalContext")) {
            runCatching {
                val f = AudioManager::class.java.getDeclaredField(fieldName)
                f.isAccessible = true
                if (f.get(am) == null) f.set(am, ctx)
            }
        }
        cachedAudioManager = am
        return am
    }

    @SuppressLint("PrivateApi")
    private fun setAudioModeAsShell(mode: Int): String {
        // Primary: direct IAudioService.setMode(mode, cb, "com.android.shell") avoids AudioManager's null mApplicationContext NPE
        val aidlRes = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, Context.AUDIO_SERVICE) as IBinder
            val stubClass = Class.forName("android.media.IAudioService\$Stub")
            val svc = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            val m = svc.javaClass.getMethod(
                "setMode",
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java
            )
            m.invoke(svc, mode, modeCallbackBinder, "com.android.shell")
            "IAudioService->${modeName(audioManager().mode)}"
        }
        if (aidlRes.isSuccess) return aidlRes.getOrThrow()

        // Fallback: AudioManager.setMode
        return runCatching {
            audioManager().mode = mode
            "AM->${modeName(audioManager().mode)}"
        }.getOrElse {
            "err(aidl=${aidlRes.exceptionOrNull()?.message}; am=${it.message})"
        }
    }

    /**
     * Force AudioTrack.Builder / AudioRecord.Builder to use our UID-2000 com.android.shell
     * AttributionSource so AudioFlinger passes ValidatedAttributionSourceState checks.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun applyShellIdentity(builder: Any, notes: MutableList<String>? = null) {
        val ctx = getContextOrThrow()
        val shellAttr = buildShellAttributionSource()

        runCatching {
            builder.javaClass.getMethod("setContext", Context::class.java).invoke(builder, ctx)
            notes?.add("setContext(${ctx.packageName})=OK")
        }.onFailure {
            notes?.add("setContext=skip(${it.message})")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && shellAttr != null) {
            // Try hidden setAttributionSource(AttributionSource) if present
            val setAttrRes = runCatching {
                val m = builder.javaClass.getMethod("setAttributionSource", AttributionSource::class.java)
                m.invoke(builder, shellAttr)
            }
            if (setAttrRes.isSuccess) {
                notes?.add("setAttr(shell)=OK")
            } else {
                // Directly overwrite private mAttributionSource field if present
                runCatching {
                    val f = builder.javaClass.getDeclaredField("mAttributionSource")
                    f.isAccessible = true
                    f.set(builder, shellAttr)
                    notes?.add("field.mAttr(shell)=OK")
                }
            }
            // Verify what ctx.attributionSource holds
            val attr = ctx.attributionSource
            notes?.add("attr=${attr.packageName}/${attr.uid}")
        }
    }

    private fun findTelephonyDevice(isOutput: Boolean): AudioDeviceInfo? {
        val flag = if (isOutput) AudioManager.GET_DEVICES_OUTPUTS else AudioManager.GET_DEVICES_INPUTS
        val devices = runCatching { audioManager().getDevices(flag) }.getOrDefault(emptyArray())
        return devices.firstOrNull { it.type == TYPE_TELEPHONY }
    }

    private fun buildAudioAttributes(usage: Int, contentType: Int): AudioAttributes {
        val builder = AudioAttributes.Builder()
            .setContentType(contentType)
        if (usage >= 1000 || usage == USAGE_CALL_ASSISTANT) {
            // In Android 11+ (incl. Android 16), USAGE_CALL_ASSISTANT (17) is a @SystemApi system usage.
            val setSys = runCatching {
                builder.javaClass.getMethod("setSystemUsage", Int::class.javaPrimitiveType)
                    .invoke(builder, usage)
            }
            if (setSys.isFailure) {
                Log.w(TAG, "setSystemUsage($usage) failed: ${setSys.exceptionOrNull()?.message}; trying setUsage")
                runCatching {
                    builder.javaClass.getMethod("setUsage", Int::class.javaPrimitiveType)
                        .invoke(builder, usage)
                }.onFailure {
                    Log.w(TAG, "setUsage($usage) also failed: ${it.message}")
                }
            }
        } else {
            builder.setUsage(usage)
        }
        return builder.build()
    }

    @SuppressLint("MissingPermission")
    private fun buildTrack(sampleRate: Int, usage: Int, preferTelephonyTx: Boolean): Pair<AudioTrack?, String> {
        val notes = mutableListOf<String>()
        val attrs = buildAudioAttributes(usage, AudioAttributes.CONTENT_TYPE_SPEECH)
        notes += "attrs.usage=${runCatching { attrs.javaClass.getMethod("getUsage").invoke(attrs) }.getOrNull()}"
        notes += "attrs.sysUsage=${runCatching { attrs.javaClass.getMethod("getSystemUsage").invoke(attrs) }.getOrNull()}"

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, if (preferTelephonyTx) sampleRate / 2 else sampleRate) // 250ms TX / 500ms default

        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)

        // Ensure audioserver sees com.android.shell (UID 2000) attribution on Android 12-16
        applyShellIdentity(builder, notes)

        val track = try {
            builder.build()
        } catch (t: Throwable) {
            return null to "AudioTrack.build threw ${t.javaClass.simpleName}: ${t.message} [${notes.joinToString()}]"
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return null to "AudioTrack STATE_UNINITIALIZED [${notes.joinToString()}]"
        }

        if (preferTelephonyTx) {
            val txDev = findTelephonyDevice(isOutput = true)
            if (txDev != null) {
                val ok = track.setPreferredDevice(txDev)
                notes += "setPreferredDevice(TELEPHONY_TX id=${txDev.id})=$ok"
            } else {
                notes += "TELEPHONY_TX device not listed"
            }
        }

        return track to notes.joinToString(", ")
    }

    private fun checkPerm(name: String): Boolean = runCatching {
        getContextOrThrow().checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "MODE_NORMAL(0)"
        AudioManager.MODE_RINGTONE -> "MODE_RINGTONE(1)"
        AudioManager.MODE_IN_CALL -> "MODE_IN_CALL(2)"
        AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION(3)"
        4 -> "MODE_CALL_SCREENING(4)"
        MODE_CALL_REDIRECT -> "MODE_CALL_REDIRECT(5)"
        6 -> "MODE_COMMUNICATION_REDIRECT(6)"
        else -> "MODE_$mode"
    }

    override fun getStatus(): String {
        val ctx = runCatching { getContextOrThrow() }.getOrNull()
        val am = runCatching { audioManager() }.getOrNull()
        val outDevs = runCatching { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val inDevs = runCatching { am?.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull().orEmpty()
        val txOut = outDevs.firstOrNull { it.type == TYPE_TELEPHONY }
        val rxIn = inDevs.firstOrNull { it.type == TYPE_TELEPHONY }
        val perms = listOf(
            "CALL_AUDIO_INTERCEPTION",
            "MODIFY_AUDIO_ROUTING",
            "MODIFY_AUDIO_SETTINGS_PRIVILEGED",
            "CAPTURE_AUDIO_OUTPUT",
            "MODIFY_PHONE_STATE"
        ).joinToString(", ") { "$it=${checkPerm("android.permission.$it")}" }

        return buildString {
            appendLine("UID=${Process.myUid()} | pkg=${ctx?.packageName} | SDK=${Build.VERSION.SDK_INT}")
            appendLine("AudioMode=${am?.mode?.let(::modeName) ?: "null"}")
            appendLine("TELEPHONY_TX out=${txOut?.let { "id=${it.id} (${it.productName})" } ?: "none"}")
            appendLine("TELEPHONY_RX in=${rxIn?.let { "id=${it.id} (${it.productName})" } ?: "none"}")
            appendLine("Perms: $perms")
        }.trim()
    }

    @SuppressLint("MissingPermission")
    override fun probeCapabilities(): String {
        val sb = StringBuilder()
        sb.appendLine("=== Shizuku Shell Audio Probe ===")
        sb.appendLine(status)
        sb.appendLine("--- AudioTrack Creation ---")
        for (strategy in listOf(
            STRATEGY_CALL_ASSISTANT_REDIRECT,
            STRATEGY_CALL_ASSISTANT_DIRECT,
            STRATEGY_TELEPHONY_TX_COMM,
            STRATEGY_TELEPHONY_TX_ASSISTANT
        )) {
            val am = audioManager()
            val prev = am.mode
            val modeSetNote = if (strategy == STRATEGY_CALL_ASSISTANT_REDIRECT) {
                setAudioModeAsShell(MODE_CALL_REDIRECT)
            } else {
                "unchanged"
            }
            val usage = if (strategy == STRATEGY_TELEPHONY_TX_COMM) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                USAGE_CALL_ASSISTANT
            }
            val prefTx = strategy == STRATEGY_TELEPHONY_TX_COMM || strategy == STRATEGY_TELEPHONY_TX_ASSISTANT
            val (track, note) = buildTrack(sampleRate = 16000, usage = usage, preferTelephonyTx = prefTx)
            val routed = if (track != null) {
                runCatching {
                    track.play()
                    Thread.sleep(60)
                    val dev = track.routedDevice
                    "routed=${dev?.type}:${dev?.productName} (id=${dev?.id})"
                }.getOrElse { "playErr=${it.message}" }
            } else {
                "FAILED"
            }
            runCatching { track?.stop(); track?.release() }
            if (strategy == STRATEGY_CALL_ASSISTANT_REDIRECT) setAudioModeAsShell(prev)
            sb.appendLine("[$strategy] ${strategyName(strategy)} -> $routed | modeSet=$modeSetNote | modeAfterSet=${modeName(am.mode)} | $note")
        }

        sb.appendLine("--- AudioRecord Downlink Capture (600ms) ---")
        for ((src, label) in listOf(
            AUDIO_SOURCE_VOICE_DOWNLINK to "VOICE_DOWNLINK(3)",
            AUDIO_SOURCE_VOICE_CALL to "VOICE_CALL(4)",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION(6)"
        )) {
            sb.appendLine(probeInput(src, label))
        }
        return sb.toString().trim()
    }

    @SuppressLint("MissingPermission")
    private fun probeInput(source: Int, label: String): String {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, 4096)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val builder = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufSize)
        applyShellIdentity(builder)
        val rec = try {
            builder.build()
        } catch (t: Throwable) {
            return "$label: build threw ${t.javaClass.simpleName}: ${t.message}"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return "$label: STATE_UNINITIALIZED"
        }
        return try {
            val rxDev = findTelephonyDevice(isOutput = false)
            if (rxDev != null && source == AUDIO_SOURCE_VOICE_DOWNLINK) {
                rec.setPreferredDevice(rxDev)
            }
            rec.startRecording()
            val buf = ByteArray(1024)
            val deadline = System.currentTimeMillis() + 600
            var bytes = 0
            var nonZero = 0
            var peak = 0
            var sumSq = 0.0
            var samples = 0
            while (System.currentTimeMillis() < deadline) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) break
                bytes += n
                var i = 0
                while (i + 1 < n) {
                    val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                    if (s != 0) nonZero++
                    val a = abs(s)
                    if (a > peak) peak = a
                    sumSq += s.toDouble() * s.toDouble()
                    samples++
                    i += 2
                }
            }
            val rms = if (samples > 0) sqrt(sumSq / samples) / 32768.0 else 0.0
            val silenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) rec.activeRecordingConfiguration?.isClientSilenced else null
            val dev = rec.routedDevice
            "$label: ok bytes=$bytes nonZero=$nonZero peak=$peak rms=${"%.4f".format(rms)} silenced=$silenced dev=${dev?.type}:${dev?.productName}"
        } catch (t: Throwable) {
            "$label: err ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { rec.stop(); rec.release() }
        }
    }

    @SuppressLint("MissingPermission")
    override fun playTestBeep(freqHz: Int, durationMs: Int, strategy: Int): String {
        val sampleRate = 16000
        val safeDur = durationMs.coerceIn(300, 6000)
        val safeFreq = freqHz.coerceIn(250, 3000)
        val am = audioManager()
        val prevMode = am.mode
        val needRedirect = strategy == STRATEGY_CALL_ASSISTANT_REDIRECT || strategy == STRATEGY_CALL_ASSISTANT_WITH_TX
        val usage = if (strategy == STRATEGY_TELEPHONY_TX_COMM) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            USAGE_CALL_ASSISTANT
        }
        val preferTx = strategy == STRATEGY_TELEPHONY_TX_COMM ||
            strategy == STRATEGY_TELEPHONY_TX_ASSISTANT ||
            strategy == STRATEGY_CALL_ASSISTANT_WITH_TX

        var modeNote = "modeKept=${modeName(prevMode)}"
        if (needRedirect) {
            modeNote = "modeSet=${setAudioModeAsShell(MODE_CALL_REDIRECT)} (prev=${modeName(prevMode)})"
            Thread.sleep(100)
        }

        val (track, note) = buildTrack(sampleRate, usage, preferTx)
        if (track == null) {
            if (needRedirect) setAudioModeAsShell(prevMode)
            return "FAIL [${strategyName(strategy)}] $modeNote | $note"
        }

        return try {
            // Alternating dual-tone beep so the caller can unmistakably recognize it (not call noise)
            val totalSamples = sampleRate * safeDur / 1000
            val pcm = ByteArray(totalSamples * 2)
            val altFreq = safeFreq + 320
            val segmentSamples = sampleRate / 4 // 250ms per tone switch
            for (i in 0 until totalSamples) {
                val seg = i / segmentSamples
                val f = if (seg % 2 == 0) safeFreq else altFreq
                // Short silence gap between beeps for clarity
                val inSeg = i % segmentSamples
                val env = if (inSeg > segmentSamples * 0.85) 0.0 else 0.75
                val sample = (sin(2.0 * PI * f * i / sampleRate) * env * Short.MAX_VALUE).toInt().toShort()
                pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
                pcm[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }

            track.play()
            var written = 0
            val chunk = 3200 // 100ms
            var routedInfo = "unknown"
            while (written < pcm.size) {
                val len = minOf(chunk, pcm.size - written)
                val w = track.write(pcm, written, len)
                if (w < 0) {
                    return "WRITE_ERROR($w) [${strategyName(strategy)}] $modeNote | $note"
                }
                written += w
                if (routedInfo == "unknown") {
                    val d = track.routedDevice
                    if (d != null) routedInfo = "${d.type}:${d.productName}(id=${d.id})"
                }
            }
            Thread.sleep(250)
            val msg = "OK played ${safeDur}ms (${written}B) [${strategyName(strategy)}]\n$modeNote | routed=$routedInfo\n$note"
            Log.i(TAG, msg)
            msg
        } catch (t: Throwable) {
            "ERR ${t.javaClass.simpleName}: ${t.message} [${strategyName(strategy)}]"
        } finally {
            runCatching { track.stop(); track.release() }
            if (needRedirect) setAudioModeAsShell(prevMode)
        }
    }

    @SuppressLint("MissingPermission")
    override fun startUplink(sampleRate: Int, strategy: Int): Boolean {
        synchronized(audioLock) {
            stopUplinkLocked()
            val am = audioManager()
            val needRedirect = strategy == STRATEGY_CALL_ASSISTANT_REDIRECT || strategy == STRATEGY_CALL_ASSISTANT_WITH_TX
            if (needRedirect) {
                uplinkPrevMode = am.mode
                setAudioModeAsShell(MODE_CALL_REDIRECT)
            }
            val usage = if (strategy == STRATEGY_TELEPHONY_TX_COMM) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                USAGE_CALL_ASSISTANT
            }
            val preferTx = strategy == STRATEGY_TELEPHONY_TX_COMM ||
                strategy == STRATEGY_TELEPHONY_TX_ASSISTANT ||
                strategy == STRATEGY_CALL_ASSISTANT_WITH_TX
            val (track, note) = buildTrack(sampleRate, usage, preferTx)
            if (track == null) {
                Log.w(TAG, "startUplink failed: $note")
                uplinkPrevMode?.let { setAudioModeAsShell(it) }
                uplinkPrevMode = null
                return false
            }
            uplinkTrack = track
            return runCatching {
                track.play()
                val dev = runCatching { track.routedDevice }.getOrNull()
                Log.i(TAG, "startUplink OK (${strategyName(strategy)}): sr=$sampleRate dev=${dev?.type}:${dev?.productName}(id=${dev?.id}) $note")
                true
            }.getOrElse {
                Log.w(TAG, "startUplink play failed: ${it.message}")
                stopUplinkLocked()
                false
            }
        }
    }

    override fun writeUplinkPcm(data: ByteArray, offset: Int, length: Int): Int {
        val track = synchronized(audioLock) { uplinkTrack } ?: return -1
        return runCatching { track.write(data, offset, length, AudioTrack.WRITE_BLOCKING) }.getOrDefault(-1)
    }

    override fun stopUplink() {
        synchronized(audioLock) { stopUplinkLocked() }
    }

    private fun stopUplinkLocked() {
        uplinkTrack?.let { t ->
            runCatching { t.stop(); t.release() }
        }
        uplinkTrack = null
        uplinkPrevMode?.let { prev ->
            setAudioModeAsShell(prev)
        }
        uplinkPrevMode = null
    }

    @SuppressLint("MissingPermission")
    override fun startDownlink(sampleRate: Int, source: Int): Boolean {
        synchronized(audioLock) {
            stopDownlinkLocked()
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val builder = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, 2048))
            applyShellIdentity(builder)
            val rec = runCatching { builder.build() }.getOrNull() ?: return false
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { rec.release() }
                return false
            }
            val rxDev = findTelephonyDevice(isOutput = false)
            if (rxDev != null && source == AUDIO_SOURCE_VOICE_DOWNLINK) {
                runCatching { rec.setPreferredDevice(rxDev) }
            }
            return runCatching {
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    Log.w(TAG, "startDownlink not recording source=$source sr=$sampleRate")
                    runCatching { rec.release() }
                    return@runCatching false
                }
                downlinkRecord = rec
                val dev = runCatching { rec.routedDevice }.getOrNull()
                Log.i(TAG, "startDownlink OK source=$source sr=$sampleRate dev=${dev?.type}:${dev?.productName}(id=${dev?.id})")
                true
            }.getOrElse {
                runCatching { rec.release() }
                false
            }
        }
    }

    override fun readDownlinkPcm(maxBytes: Int): ByteArray {
        val rec = synchronized(audioLock) { downlinkRecord } ?: return ByteArray(0)
        val buf = ByteArray(maxBytes.coerceIn(320, 16384))
        val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(0)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    override fun stopDownlink() {
        synchronized(audioLock) { stopDownlinkLocked() }
    }

    private fun stopDownlinkLocked() {
        downlinkRecord?.let { r ->
            runCatching { r.stop(); r.release() }
        }
        downlinkRecord = null
    }

    @SuppressLint("PrivateApi")
    private fun getTelecomServiceBinder(): Any? = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "telecom") as? IBinder ?: return@runCatching null
        val stub = Class.forName("com.android.internal.telecom.ITelecomService\$Stub")
        stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }.getOrNull()

    private fun runShellKeyEvent(keyCode: Int): Boolean = runCatching {
        val proc = ProcessBuilder("input", "keyevent", keyCode.toString()).redirectErrorStream(true).start()
        proc.waitFor() == 0
    }.getOrDefault(false)

    @SuppressLint("PrivateApi")
    override fun acceptRingingCall(): Boolean {
        val telecomOk = runCatching {
            val svc = getTelecomServiceBinder() ?: return@runCatching false
            // Try acceptRingingCall(String callingPackage) first, then acceptRingingCall()
            val byPkg = runCatching {
                svc.javaClass.getMethod("acceptRingingCall", String::class.java).invoke(svc, "com.android.shell")
                true
            }.getOrDefault(false)
            if (byPkg) return@runCatching true
            svc.javaClass.getMethod("acceptRingingCall").invoke(svc)
            true
        }.getOrDefault(false)
        if (telecomOk) {
            Log.i(TAG, "acceptRingingCall OK via ITelecomService")
            return true
        }
        val keyOk = runShellKeyEvent(5) || runShellKeyEvent(79) // KEYCODE_CALL / KEYCODE_HEADSETHOOK
        Log.i(TAG, "acceptRingingCall fallback keyevent -> $keyOk")
        return keyOk
    }

    @SuppressLint("PrivateApi")
    override fun endCall(): Boolean {
        val telecomOk = runCatching {
            val svc = getTelecomServiceBinder() ?: return@runCatching false
            val res = runCatching {
                svc.javaClass.getMethod("endCall", String::class.java).invoke(svc, "com.android.shell") as? Boolean
            }.getOrNull()
            if (res == true) return@runCatching true
            (svc.javaClass.getMethod("endCall").invoke(svc) as? Boolean) ?: false
        }.getOrDefault(false)
        if (telecomOk) {
            Log.i(TAG, "endCall OK via ITelecomService")
            return true
        }
        val keyOk = runShellKeyEvent(6) // KEYCODE_ENDCALL
        Log.i(TAG, "endCall fallback keyevent -> $keyOk")
        return keyOk
    }

    @SuppressLint("MissingPermission", "PrivateApi")
    override fun getCallState(): Int {
        return runCatching {
            val tm = getContextOrThrow().getSystemService(android.telephony.TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            tm?.callState ?: android.telephony.TelephonyManager.CALL_STATE_IDLE
        }.getOrDefault(
            runCatching {
                val svc = getTelecomServiceBinder() ?: return@runCatching 0
                val inCall = runCatching {
                    svc.javaClass.getMethod("isInCall", String::class.java, String::class.java)
                        .invoke(svc, "com.android.shell", null) as? Boolean
                }.getOrNull() ?: runCatching {
                    svc.javaClass.getMethod("isInCall", String::class.java)
                        .invoke(svc, "com.android.shell") as? Boolean
                }.getOrNull() ?: false
                if (inCall) 2 else 0
            }.getOrDefault(0)
        )
    }

    override fun destroy() {
        synchronized(audioLock) {
            stopUplinkLocked()
            stopDownlinkLocked()
        }
        Log.i(TAG, "CallAudioInjectionService destroyed")
        exitProcess(0)
    }
}
