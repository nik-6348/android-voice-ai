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
import android.os.Parcel
import android.os.ParcelFileDescriptor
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
    private val modePolicy = ShizukuModePolicy()
    private var clientDeathToken: IBinder? = null
    private val clientDeathRecipient = IBinder.DeathRecipient {
        Log.w(TAG, "Client app died — cleaning up audio streams & releasing mode lock")
        unlinkClientDeathTokenLocked()
        synchronized(audioLock) {
            stopAllLocked()
        }
        exitProcess(0)
    }
    private var uplinkTrack: AudioTrack? = null
    private var downlinkRecord: AudioRecord? = null
    private var privateMicRecord: AudioRecord? = null
    private var savedUplinkSr: Int = 24000
    private var savedUplinkStrategy: Int = STRATEGY_TELEPHONY_TX_COMM
    private var savedDownlinkSr: Int = 16000
    private var savedDownlinkSrc: Int = AUDIO_SOURCE_VOICE_DOWNLINK
    private var voipTxPolicy: Any? = null
    private var voipTxTrack: AudioTrack? = null
    private var voipRxPolicy: Any? = null
    private var voipRxRecord: AudioRecord? = null
    private val audioLock = Any()
    @Volatile private var authorizedAppUid: Int = -1

    private fun resolveAuthorizedUid(): Int {
        if (authorizedAppUid > 0) return authorizedAppUid
        val resolved = runCatching {
            appContext?.packageManager?.getApplicationInfo("com.nik.voiceassistant", 0)?.uid ?: -1
        }.getOrDefault(-1)
        if (resolved > 0) authorizedAppUid = resolved
        return resolved
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.INTERFACE_TRANSACTION && code != IBinder.PING_TRANSACTION) {
            val caller = Binder.getCallingUid()
            val allowed = resolveAuthorizedUid()
            val callerAppId = caller % 100_000
            val allowedAppId = allowed % 100_000
            if (caller != Process.myUid() && caller != 0 && (allowed <= 0 || callerAppId != allowedAppId)) {
                Log.e(TAG, "Blocked unauthorized binder transaction from UID $caller (expected appId $allowedAppId)")
                throw SecurityException("Unauthorized caller UID: $caller")
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    constructor() {
        Log.i(TAG, "CallAudioInjectionService created (no-arg), uid=${Process.myUid()} pid=${Process.myPid()}")
        appContext = resolveShellContext(null)
        terminateStaleSiblingProcessesAsync()
    }

    constructor(context: Context) {
        Log.i(TAG, "CallAudioInjectionService created (with context), uid=${Process.myUid()} pid=${Process.myPid()}")
        appContext = resolveShellContext(context)
        terminateStaleSiblingProcessesAsync()
    }

    /**
     * Kills any orphaned :call_audio_svc helper processes left alive across app crashes or
     * versionCode OTA upgrades so they can never hold AudioService mode locks or AudioTracks.
     */
    private fun terminateStaleSiblingProcessesAsync() {
        Thread({
            runCatching {
                val myPid = Process.myPid()
                val procDir = java.io.File("/proc")
                val entries = procDir.listFiles() ?: return@runCatching
                for (entry in entries) {
                    val pid = entry.name.toIntOrNull() ?: continue
                    if (pid == myPid) continue
                    val cmdlineFile = java.io.File(entry, "cmdline")
                    val cmdline = runCatching { cmdlineFile.readText() }.getOrNull() ?: continue
                    val clean = cmdline.substringBefore('\u0000').trim()
                    if (clean == "com.nik.voiceassistant:call_audio_svc" ||
                        (clean.startsWith("com.nik.voiceassistant:") && clean.endsWith("call_audio_svc"))
                    ) {
                        Log.w(TAG, "Terminating stale sibling orphan $clean (pid=$pid)")
                        Process.killProcess(pid)
                    }
                }
            }.onFailure {
                Log.w(TAG, "Stale sibling sweep skipped: ${it.message}")
            }
        }, "shizuku-orphan-reaper").apply { isDaemon = true }.start()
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
        modePolicy.onModeRequested(mode)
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
     * Pops ONLY this UID-2000 process's mode lock by passing AudioManager.MODE_NORMAL (0).
     * Never restores a previously sampled `prevMode`, which would re-register UID 2000 as a
     * permanent lock owner in AudioService's per-PID mode stack.
     */
    private fun releaseAudioModeLock(force: Boolean = false) {
        val targetMode = modePolicy.releaseModeTarget(force) ?: return
        val res = setAudioModeAsShell(targetMode)
        Log.i(TAG, "Released UID-2000 audio mode lock -> $res")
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
            if (strategy == STRATEGY_CALL_ASSISTANT_REDIRECT) releaseAudioModeLock()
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

    @SuppressLint("PrivateApi", "MissingPermission")
    override fun probeVoipAudioPolicy(): String {
        val sb = StringBuilder()
        val am = audioManager()
        sb.appendLine("=== WhatsApp / VoIP AudioPolicy Probe ===")
        sb.appendLine("UID=${Process.myUid()} | SDK=${Build.VERSION.SDK_INT} | mode=${modeName(am.mode)}")
        val extraPerms = listOf(
            "CAPTURE_VOICE_COMMUNICATION_OUTPUT",
            "CAPTURE_AUDIO_OUTPUT",
            "MODIFY_AUDIO_ROUTING",
            "MANAGE_AUDIO_POLICY",
            "MODIFY_AUDIO_SETTINGS_PRIVILEGED"
        ).joinToString(", ") { "$it=${checkPerm("android.permission.$it")}" }
        sb.appendLine("Perms: $extraPerms")

        // 1. Test AudioPolicy RX (capture USAGE_VOICE_COMMUNICATION output via ROUTE_FLAG_LOOP_BACK)
        sb.appendLine("--- 1. AudioPolicy RX (USAGE_VOICE_COMMUNICATION LOOP_BACK) ---")
        sb.appendLine(testAudioPolicyRx(am))

        // 2. Test AudioPolicy TX (inject into VOICE_COMMUNICATION capture preset via ROUTE_FLAG_LOOP_BACK)
        sb.appendLine("--- 2. AudioPolicy TX (VOICE_COMMUNICATION capture inject) ---")
        sb.appendLine(testAudioPolicyTx(am))

        // 3. Test MODE_COMMUNICATION_REDIRECT(6)
        sb.appendLine("--- 3. MODE_COMMUNICATION_REDIRECT(6) ---")
        val modeRes = setAudioModeAsShell(6)
        sb.appendLine("setMode(6)=$modeRes | actual=${modeName(am.mode)}")
        releaseAudioModeLock()

        // 4. Test AudioRecord sources during VoIP
        sb.appendLine("--- 4. AudioRecord VoIP Sources (500ms) ---")
        for ((src, label) in listOf(
            8 to "REMOTE_SUBMIX(8)",
            1997 to "ECHO_REFERENCE(1997)",
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMM(7)",
            AUDIO_SOURCE_VOICE_DOWNLINK to "VOICE_DOWNLINK(3)",
            AUDIO_SOURCE_VOICE_CALL to "VOICE_CALL(4)"
        )) {
            sb.appendLine(probeInput(src, label))
        }
        return sb.toString().trim()
    }

    @SuppressLint("PrivateApi")
    private fun summarizeTelephonyPatches(): Pair<List<Any>, String> {
        return runCatching {
            val sysCls = Class.forName("android.media.AudioSystem")
            val patches = ArrayList<Any>()
            val gen = IntArray(1)
            val rc = sysCls.getMethod("listAudioPatches", ArrayList::class.java, IntArray::class.java)
                .invoke(null, patches, gen) as? Int ?: -1
            if (rc != 0) return@runCatching emptyList<Any>() to "listAudioPatches rc=$rc"
            val lines = mutableListOf<String>()
            val matched = mutableListOf<Any>()
            for (p in patches) {
                val srcs = (runCatching { p.javaClass.getMethod("sources").invoke(p) }.getOrNull() as? Array<*>)?.filterNotNull().orEmpty()
                val sinks = (runCatching { p.javaClass.getMethod("sinks").invoke(p) }.getOrNull() as? Array<*>)?.filterNotNull().orEmpty()
                val srcDesc = srcs.joinToString("+") { describePortConfig(it) }
                val sinkDesc = sinks.joinToString("+") { describePortConfig(it) }
                if (srcDesc.contains("TELEPHONY", true) || srcDesc.contains("MIC", true) ||
                    sinkDesc.contains("TELEPHONY", true)
                ) {
                    lines.add("$srcDesc -> $sinkDesc")
                    if (sinkDesc.contains("TELEPHONY_TX", true) || sinkDesc.contains("type=18", true)) {
                        matched.add(p)
                    }
                }
            }
            matched to (if (lines.isEmpty()) "(no active mic/telephony patches)" else lines.joinToString(" | "))
        }.getOrElse { emptyList<Any>() to "patchErr=${it.javaClass.simpleName}:${it.message}" }
    }

    @SuppressLint("PrivateApi")
    private fun describePortConfig(cfg: Any): String = runCatching {
        val port = cfg.javaClass.getMethod("port").invoke(cfg) ?: return@runCatching cfg.toString()
        val clsName = port.javaClass.simpleName
        val name = runCatching { port.javaClass.getMethod("name").invoke(port)?.toString() }.getOrNull().orEmpty()
        val type = runCatching { port.javaClass.getMethod("type").invoke(port)?.toString() }.getOrNull().orEmpty()
        val role = runCatching { port.javaClass.getMethod("role").invoke(port)?.toString() }.getOrNull().orEmpty()
        "$clsName(name=$name,type=$type,role=$role)"
    }.getOrDefault(cfg.toString())

    @SuppressLint("PrivateApi", "MissingPermission")
    override fun probePrivateMicIsolation(): String {
        val sb = StringBuilder()
        val am = audioManager()
        val wasMuted = runCatching { am.isMicrophoneMute }.getOrDefault(false)
        sb.appendLine("=== Private In-Call Mic Probe (Strict Mute) ===")
        sb.appendLine("SDK=${Build.VERSION.SDK_INT} | mode=${modeName(am.mode)} | wasMuted=$wasMuted")

        val (_, beforeDesc) = summarizeTelephonyPatches()
        sb.appendLine("Patches: $beforeDesc")

        // Force strict hardware + AudioFlinger mic mute first (caller TX muted)
        val muteOk = setMicMute(true)
        Thread.sleep(150)
        sb.appendLine("Forced setMicMute(true)=$muteOk actualMuted=${runCatching { am.isMicrophoneMute }.getOrNull()}")

        val builtInMic = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }.getOrNull()

        // Test 1: Check ALL candidate AudioRecord sources WHILE micMute=true!
        for ((src, label) in listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "Muted+VR(6)",
            1999 to "Muted+HOTWORD(1999)",
            MediaRecorder.AudioSource.UNPROCESSED to "Muted+UNPROC(9)",
            MediaRecorder.AudioSource.MIC to "Muted+MIC(1)"
        )) {
            sb.appendLine(probeInput(src, label, preferredIn = builtInMic))
        }

        // Test 2: Check setDeviceConnectionState capability for silent virtual headset mic (SDK 31-36 AudioDeviceAttributes + legacy)
        val devConnRes = runCatching {
            val sysCls = Class.forName("android.media.AudioSystem")
            val overloads = sysCls.methods.filter { it.name == "setDeviceConnectionState" }
            val sigs = overloads.joinToString("; ") { m ->
                m.parameterTypes.joinToString(",") { it.simpleName }
            }
            val attrCls = Class.forName("android.media.AudioDeviceAttributes")
            val roleInput = attrCls.getField("ROLE_INPUT").getInt(null)
            val attrs = attrCls.getConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java
            ).newInstance(roleInput, AudioDeviceInfo.TYPE_WIRED_HEADSET, "")

            val mAttr3 = overloads.firstOrNull {
                it.parameterTypes.size == 3 && it.parameterTypes[0] == attrCls
            }
            val mAttr2 = overloads.firstOrNull {
                it.parameterTypes.size == 2 && it.parameterTypes[0] == attrCls
            }
            val mLegacy4 = overloads.firstOrNull {
                it.parameterTypes.size == 4 && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }

            val rcOn: Int?
            val rcOff: Int?
            var extraProbe = ""
            when {
                mAttr3 != null -> {
                    rcOn = mAttr3.invoke(null, attrs, 1, 0) as? Int
                    Thread.sleep(120)
                    if (rcOn == 0 && !wasMuted) {
                        setMicMute(false)
                        Thread.sleep(80)
                        extraProbe = " | unmuted+VR(BUILTIN)=" + probeInput(
                            MediaRecorder.AudioSource.VOICE_RECOGNITION,
                            "VirtHeadset+BUILTIN",
                            preferredIn = builtInMic
                        )
                    }
                    rcOff = mAttr3.invoke(null, attrs, 0, 0) as? Int
                }
                mAttr2 != null -> {
                    rcOn = mAttr2.invoke(null, attrs, 1) as? Int
                    Thread.sleep(120)
                    rcOff = mAttr2.invoke(null, attrs, 0) as? Int
                }
                mLegacy4 != null -> {
                    val devInWiredHeadset = -2147483632
                    rcOn = mLegacy4.invoke(null, devInWiredHeadset, 1, "", "ShivSilence") as? Int
                    Thread.sleep(120)
                    rcOff = mLegacy4.invoke(null, devInWiredHeadset, 0, "", "ShivSilence") as? Int
                }
                else -> {
                    return@runCatching "no-known-overload sigs=[$sigs]"
                }
            }
            "on=$rcOn off=$rcOff sigs=[$sigs]$extraProbe"
        }.getOrElse { "err=${it.cause?.message ?: it.message}" }
        sb.appendLine("setDeviceConnectionState(IN_WIRED_HEADSET): $devConnRes")

        // Test 3: Check HAL getParameters for Qualcomm voice TX mute params & listAudioPatches
        val halParams = runCatching {
            am.getParameters("incall_music_enabled;voice_tx_mute;tx_mute;ul_mute;screen-call;all_call_states")
        }.getOrDefault("")
        sb.appendLine("HAL getParameters='$halParams'")
        val (_, afterDesc) = summarizeTelephonyPatches()
        if (afterDesc != beforeDesc) sb.appendLine("PatchesAfter: $afterDesc")

        // Restore original mute cleanly (WITHOUT calling releaseAudioModeLock)
        if (!wasMuted) setMicMute(false)

        val out = sb.toString().trim()
        Log.w(TAG, "\n$out")
        return out
    }

    @SuppressLint("PrivateApi")
    private fun testAudioPolicyRx(am: AudioManager): String {
        var policy: Any? = null
        var rec: AudioRecord? = null
        return try {
            val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val ruleBuilder = ruleBuilderCls.getDeclaredConstructor().newInstance()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .build()
            val ruleMatchUsage = Class.forName("android.media.audiopolicy.AudioMixingRule")
                .getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
            ruleBuilderCls.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                .invoke(ruleBuilder, attrs, ruleMatchUsage)
            val rule = ruleBuilderCls.getMethod("build").invoke(ruleBuilder)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mixBuilder = mixBuilderCls.getConstructor(rule.javaClass).newInstance(rule)
            val routeLoopback = Class.forName("android.media.audiopolicy.AudioMix")
                .getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
            mixBuilderCls.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            mixBuilderCls.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
            val mix = mixBuilderCls.getMethod("build").invoke(mixBuilder)

            val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val policyBuilder = policyBuilderCls.getConstructor(Context::class.java).newInstance(getContextOrThrow())
            policyBuilderCls.getMethod("addMix", mix.javaClass).invoke(policyBuilder, mix)
            policy = policyBuilderCls.getMethod("build").invoke(policyBuilder)

            val regRes = am.javaClass.getMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
            if (regRes != 0) return "FAIL registerAudioPolicy returned $regRes"

            val pStatus = runCatching { policy.javaClass.getMethod("getStatus").invoke(policy) }.getOrNull()
            val mixType = runCatching { mix.javaClass.getMethod("getMixType").invoke(mix) }.getOrNull()
            val mixState = runCatching { mix.javaClass.getMethod("getMixState").invoke(mix) }.getOrNull()
            val mixReg = runCatching { mix.javaClass.getMethod("getRegistration").invoke(mix) as? String }.getOrNull()
            val policyMix = runCatching {
                val cfg = policy.javaClass.getMethod("getConfig").invoke(policy)
                val mixes = cfg.javaClass.getMethod("getMixes").invoke(cfg) as List<*>
                mixes.firstOrNull()
            }.getOrNull() ?: mix
            val sinkObj = policy.javaClass.getMethod("createAudioRecordSink", mix.javaClass).invoke(policy, policyMix) as? AudioRecord
            if (sinkObj != null) {
                rec = sinkObj
            } else {
                // Direct fallback: build AudioRecord with REMOTE_SUBMIX + addr=<mixReg> (same as AudioPolicy.createAudioRecordSink)
                if (!mixReg.isNullOrBlank()) {
                    val ab = AudioAttributes.Builder()
                    ab.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(ab, 8)
                    ab.javaClass.getMethod("addTag", String::class.java).invoke(ab, "addr=$mixReg")
                    val rFormat = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(16000)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    val rb = AudioRecord.Builder()
                        .setAudioFormat(rFormat)
                        .setBufferSizeInBytes(maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096))
                    rb.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(rb, ab.build())
                    applyShellIdentity(rb)
                    rec = try {
                        rb.build()
                    } catch (e: Throwable) {
                        val c = e.cause ?: e
                        return "FAIL sink=null (pStatus=$pStatus mixType=$mixType mixState=$mixState reg=$mixReg) directErr=${c.javaClass.simpleName}:${c.message}"
                    }
                } else {
                    return "FAIL createAudioRecordSink null (pStatus=$pStatus mixType=$mixType mixState=$mixState mixReg=$mixReg)"
                }
            }
            val r = rec ?: return "FAIL rx rec null"
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                return "FAIL rx rec UNINITIALIZED (pStatus=$pStatus mixState=$mixState reg=$mixReg)"
            }
            r.startRecording()
            val buf = ByteArray(1024)
            val deadline = System.currentTimeMillis() + 500
            var bytes = 0; var nonZero = 0; var peak = 0; var sumSq = 0.0; var samples = 0
            while (System.currentTimeMillis() < deadline) {
                val n = r.read(buf, 0, buf.size)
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
            "OK registered=0 bytes=$bytes nonZero=$nonZero peak=$peak rms=${"%.4f".format(rms)}"
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            "ERR ${cause.javaClass.simpleName}: ${cause.message}"
        } finally {
            runCatching { rec?.stop(); rec?.release() }
            if (policy != null) {
                runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun testAudioPolicyTx(am: AudioManager): String {
        var policy: Any? = null
        var track: AudioTrack? = null
        return try {
            val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val ruleBuilder = ruleBuilderCls.getDeclaredConstructor().newInstance()
            val ruleMatchPreset = Class.forName("android.media.audiopolicy.AudioMixingRule")
                .getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
            // Build AudioAttributes with capture preset VOICE_COMMUNICATION(7)
            val attrBuilder = AudioAttributes.Builder()
            attrBuilder.javaClass.getMethod("setCapturePreset", Int::class.javaPrimitiveType)
                .invoke(attrBuilder, MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            val attrs = attrBuilder.build()
            ruleBuilderCls.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                .invoke(ruleBuilder, attrs, ruleMatchPreset)
            val rule = ruleBuilderCls.getMethod("build").invoke(ruleBuilder)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mixBuilder = mixBuilderCls.getConstructor(rule.javaClass).newInstance(rule)
            val routeLoopback = Class.forName("android.media.audiopolicy.AudioMix")
                .getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
            mixBuilderCls.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            mixBuilderCls.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
            val mix = mixBuilderCls.getMethod("build").invoke(mixBuilder)

            val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val policyBuilder = policyBuilderCls.getConstructor(Context::class.java).newInstance(getContextOrThrow())
            policyBuilderCls.getMethod("addMix", mix.javaClass).invoke(policyBuilder, mix)
            policy = policyBuilderCls.getMethod("build").invoke(policyBuilder)

            val regRes = am.javaClass.getMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
            if (regRes != 0) return "FAIL registerAudioPolicy returned $regRes"

            val pStatus = runCatching { policy.javaClass.getMethod("getStatus").invoke(policy) }.getOrNull()
            val mixType = runCatching { mix.javaClass.getMethod("getMixType").invoke(mix) }.getOrNull()
            val mixState = runCatching { mix.javaClass.getMethod("getMixState").invoke(mix) }.getOrNull()
            val mixReg = runCatching { mix.javaClass.getMethod("getRegistration").invoke(mix) as? String }.getOrNull()
            val policyMix = runCatching {
                val cfg = policy.javaClass.getMethod("getConfig").invoke(policy)
                val mixes = cfg.javaClass.getMethod("getMixes").invoke(cfg) as List<*>
                mixes.firstOrNull()
            }.getOrNull() ?: mix
            val trkObj = policy.javaClass.getMethod("createAudioTrackSource", mix.javaClass).invoke(policy, policyMix) as? AudioTrack
            if (trkObj != null) {
                track = trkObj
            } else if (!mixReg.isNullOrBlank()) {
                // Direct fallback: build AudioTrack with USAGE_VIRTUAL_SOURCE(15) + addr=<mixReg>
                val ab = AudioAttributes.Builder()
                ab.javaClass.getMethod("setUsage", Int::class.javaPrimitiveType).invoke(ab, 15)
                ab.javaClass.getMethod("addTag", String::class.java).invoke(ab, "addr=$mixReg")
                val tFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(16000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val tb = AudioTrack.Builder()
                    .setAudioAttributes(ab.build())
                    .setAudioFormat(tFormat)
                    .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                applyShellIdentity(tb)
                track = try {
                    tb.build()
                } catch (e: Throwable) {
                    val c = e.cause ?: e
                    return "FAIL track=null (pStatus=$pStatus mixType=$mixType mixState=$mixState reg=$mixReg) directErr=${c.javaClass.simpleName}:${c.message}"
                }
            } else {
                return "FAIL createAudioTrackSource null (pStatus=$pStatus mixType=$mixType mixState=$mixState mixReg=$mixReg)"
            }
            val t = track ?: return "FAIL tx track null"
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                return "FAIL tx track UNINITIALIZED (pStatus=$pStatus mixState=$mixState reg=$mixReg)"
            }
            t.play()
            val silence = ByteArray(1024)
            val w = t.write(silence, 0, silence.size)
            "OK registered=0 trackState=${t.state} playState=${t.playState} write=$w"
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            "ERR ${cause.javaClass.simpleName}: ${cause.message}"
        } finally {
            runCatching { track?.stop(); track?.release() }
            if (policy != null) {
                runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
            }
        }
    }

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun probeInput(source: Int, label: String, preferredIn: AudioDeviceInfo? = null): String {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, 4096)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val builder = try {
            val b = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufSize)
            if (source >= 1997) {
                val ab = AudioAttributes.Builder()
                ab.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(ab, source)
                b.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(b, ab.build())
            } else {
                b.setAudioSource(source)
            }
            b
        } catch (t: Throwable) {
            return "$label: setAudioSource threw ${t.cause?.message ?: t.message}"
        }
        applyShellIdentity(builder)
        val rec = try {
            builder.build()
        } catch (t: Throwable) {
            return "$label: build threw ${t.cause?.message ?: t.message}"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return "$label: STATE_UNINITIALIZED"
        }
        return try {
            if (preferredIn != null) {
                rec.setPreferredDevice(preferredIn)
            } else {
                val rxDev = findTelephonyDevice(isOutput = false)
                if (rxDev != null && source == AUDIO_SOURCE_VOICE_DOWNLINK) {
                    rec.setPreferredDevice(rxDev)
                }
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
            if (needRedirect) releaseAudioModeLock()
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
            if (needRedirect) releaseAudioModeLock()
        }
    }

    @SuppressLint("MissingPermission")
    override fun startUplink(sampleRate: Int, strategy: Int): Boolean {
        synchronized(audioLock) {
            stopUplinkLocked()
            val needRedirect = strategy == STRATEGY_CALL_ASSISTANT_REDIRECT || strategy == STRATEGY_CALL_ASSISTANT_WITH_TX
            if (needRedirect) {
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
                if (needRedirect) releaseAudioModeLock()
                return false
            }
            uplinkTrack = track
            savedUplinkSr = sampleRate
            savedUplinkStrategy = strategy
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
        releaseAudioModeLock()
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
                savedDownlinkSr = sampleRate
                savedDownlinkSrc = source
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

    /**
     * Captures the user's mic cleanly under UID 2000 during an isolated phase (such as Carrier Hold).
     * Never unmutes hardware TX or enters MODE_CALL_REDIRECT during an unheld active call, because
     * Qualcomm PAL keeps SessionAlsaVoice unmuted to the caller on setMicMute(false).
     */
    @SuppressLint("MissingPermission")
    override fun beginPrivateMicCapture(sampleRate: Int): Boolean =
        beginPrivateMicCaptureInternal(
            sampleRate,
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        )

    @SuppressLint("MissingPermission")
    override fun beginPrivateMicCaptureWithSource(sampleRate: Int, audioSource: Int): Boolean =
        beginPrivateMicCaptureInternal(sampleRate, listOf(audioSource))

    @SuppressLint("PrivateApi", "MissingPermission")
    private fun beginPrivateMicCaptureInternal(sampleRate: Int, sources: List<Int>): Boolean {
        synchronized(audioLock) {
            stopPrivateMicLocked()
            val sr = sampleRate.coerceIn(8000, 48000)
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val builtInMic = runCatching {
                audioManager().getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            }.getOrNull()
            for (src in sources) {
                val builder = runCatching {
                    val b = AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(maxOf(minBuf, 4096))
                    if (src >= 1997) {
                        val ab = AudioAttributes.Builder()
                        ab.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(ab, src)
                        b.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(b, ab.build())
                    } else {
                        b.setAudioSource(src)
                    }
                    b
                }.getOrNull() ?: continue
                applyShellIdentity(builder)
                val rec = runCatching { builder.build() }.getOrNull() ?: continue
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { rec.release() }
                    continue
                }
                if (builtInMic != null) {
                    runCatching { rec.setPreferredDevice(builtInMic) }
                }
                val started = runCatching {
                    rec.startRecording()
                    rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
                }.getOrDefault(false)
                if (started) {
                    privateMicRecord = rec
                    Log.w(TAG, "beginPrivateMicCapture OK (src=$src, sr=$sr)")
                    return true
                }
                runCatching { rec.release() }
            }
            return false
        }
    }

    override fun readPrivateMicPcm(maxBytes: Int): ByteArray {
        val rec = synchronized(audioLock) { privateMicRecord } ?: return ByteArray(0)
        val buf = ByteArray(maxBytes.coerceIn(320, 16384))
        val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(0)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    override fun endPrivateMicCapture(restoreMuted: Boolean): Boolean {
        synchronized(audioLock) {
            stopPrivateMicLocked()
            releaseAudioModeLock(force = false)
            if (restoreMuted) setMicMute(true)
            Log.i(TAG, "endPrivateMicCapture OK (restoreMuted=$restoreMuted)")
            return true
        }
    }

    private fun stopPrivateMicLocked() {
        privateMicRecord?.let { r ->
            runCatching { r.stop(); r.release() }
        }
        privateMicRecord = null
    }

    @SuppressLint("PrivateApi")
    override fun startVoipUplink(sampleRate: Int): Boolean {
        synchronized(audioLock) {
            stopVoipUplinkLocked()
            val am = audioManager()
            return try {
                val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val ruleBuilder = ruleBuilderCls.getDeclaredConstructor().newInstance()
                val ruleMatchPreset = Class.forName("android.media.audiopolicy.AudioMixingRule")
                    .getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
                val attrBuilder = AudioAttributes.Builder()
                attrBuilder.javaClass.getMethod("setCapturePreset", Int::class.javaPrimitiveType)
                    .invoke(attrBuilder, MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                val attrs = attrBuilder.build()
                ruleBuilderCls.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                    .invoke(ruleBuilder, attrs, ruleMatchPreset)
                val rule = ruleBuilderCls.getMethod("build").invoke(ruleBuilder)

                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
                val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val mixBuilder = mixBuilderCls.getConstructor(rule.javaClass).newInstance(rule)
                val routeLoopback = Class.forName("android.media.audiopolicy.AudioMix")
                    .getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
                mixBuilderCls.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                mixBuilderCls.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
                val mix = mixBuilderCls.getMethod("build").invoke(mixBuilder)

                val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
                val policyBuilder = policyBuilderCls.getConstructor(Context::class.java).newInstance(getContextOrThrow())
                policyBuilderCls.getMethod("addMix", mix.javaClass).invoke(policyBuilder, mix)
                val policy = policyBuilderCls.getMethod("build").invoke(policyBuilder)

                val regRes = am.javaClass.getMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
                if (regRes != 0) {
                    Log.w(TAG, "startVoipUplink registerAudioPolicy failed: $regRes")
                    return false
                }
                val mixReg = runCatching { mix.javaClass.getMethod("getRegistration").invoke(mix) as? String }.getOrNull()
                if (mixReg.isNullOrBlank()) {
                    runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
                    return false
                }
                val ab = AudioAttributes.Builder()
                ab.javaClass.getMethod("setUsage", Int::class.javaPrimitiveType).invoke(ab, 15) // USAGE_VIRTUAL_SOURCE
                ab.javaClass.getMethod("addTag", String::class.java).invoke(ab, "addr=$mixReg")
                val tFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val tb = AudioTrack.Builder()
                    .setAudioAttributes(ab.build())
                    .setAudioFormat(tFormat)
                    .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                applyShellIdentity(tb)
                val track = tb.build()
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    runCatching { track.release() }
                    runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
                    return false
                }
                track.play()
                voipTxPolicy = policy
                voipTxTrack = track
                Log.i(TAG, "startVoipUplink OK sr=$sampleRate reg=$mixReg")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "startVoipUplink error: ${t.javaClass.simpleName}: ${t.message}")
                stopVoipUplinkLocked()
                false
            }
        }
    }

    override fun writeVoipUplinkPcm(data: ByteArray, offset: Int, length: Int): Int {
        val track = synchronized(audioLock) { voipTxTrack } ?: return -1
        return runCatching { track.write(data, offset, length, AudioTrack.WRITE_BLOCKING) }.getOrDefault(-1)
    }

    override fun stopVoipUplink() {
        synchronized(audioLock) { stopVoipUplinkLocked() }
    }

    private fun stopVoipUplinkLocked() {
        voipTxTrack?.let { t -> runCatching { t.stop(); t.release() } }
        voipTxTrack = null
        val p = voipTxPolicy
        voipTxPolicy = null
        if (p != null) {
            runCatching {
                audioManager().javaClass.getMethod("unregisterAudioPolicyAsync", p.javaClass).invoke(audioManager(), p)
            }
        }
    }

    @SuppressLint("PrivateApi")
    override fun startVoipDownlink(sampleRate: Int): Boolean {
        synchronized(audioLock) {
            stopVoipDownlinkLocked()
            val am = audioManager()
            return try {
                val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val ruleBuilder = ruleBuilderCls.getDeclaredConstructor().newInstance()
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .build()
                val ruleMatchUsage = Class.forName("android.media.audiopolicy.AudioMixingRule")
                    .getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
                ruleBuilderCls.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                    .invoke(ruleBuilder, attrs, ruleMatchUsage)
                val rule = ruleBuilderCls.getMethod("build").invoke(ruleBuilder)

                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val mixBuilder = mixBuilderCls.getConstructor(rule.javaClass).newInstance(rule)
                val routeLoopback = Class.forName("android.media.audiopolicy.AudioMix")
                    .getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
                mixBuilderCls.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                mixBuilderCls.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeLoopback)
                val mix = mixBuilderCls.getMethod("build").invoke(mixBuilder)

                val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
                val policyBuilder = policyBuilderCls.getConstructor(Context::class.java).newInstance(getContextOrThrow())
                policyBuilderCls.getMethod("addMix", mix.javaClass).invoke(policyBuilder, mix)
                val policy = policyBuilderCls.getMethod("build").invoke(policyBuilder)

                val regRes = am.javaClass.getMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
                if (regRes != 0) {
                    Log.w(TAG, "startVoipDownlink registerAudioPolicy failed: $regRes")
                    return false
                }
                val mixReg = runCatching { mix.javaClass.getMethod("getRegistration").invoke(mix) as? String }.getOrNull()
                if (mixReg.isNullOrBlank()) {
                    runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
                    return false
                }
                val ab = AudioAttributes.Builder()
                ab.javaClass.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(ab, 8) // REMOTE_SUBMIX
                ab.javaClass.getMethod("addTag", String::class.java).invoke(ab, "addr=$mixReg")
                val rFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
                val rb = AudioRecord.Builder()
                    .setAudioFormat(rFormat)
                    .setBufferSizeInBytes(maxOf(AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096))
                rb.javaClass.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(rb, ab.build())
                applyShellIdentity(rb)
                val rec = rb.build()
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { rec.release() }
                    runCatching { am.javaClass.getMethod("unregisterAudioPolicyAsync", policy.javaClass).invoke(am, policy) }
                    return false
                }
                rec.startRecording()
                voipRxPolicy = policy
                voipRxRecord = rec
                Log.i(TAG, "startVoipDownlink OK sr=$sampleRate reg=$mixReg")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "startVoipDownlink error: ${t.javaClass.simpleName}: ${t.message}")
                stopVoipDownlinkLocked()
                false
            }
        }
    }

    override fun readVoipDownlinkPcm(maxBytes: Int): ByteArray {
        val rec = synchronized(audioLock) { voipRxRecord } ?: return ByteArray(0)
        val buf = ByteArray(maxBytes.coerceIn(320, 16384))
        val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(0)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    override fun stopVoipDownlink() {
        synchronized(audioLock) { stopVoipDownlinkLocked() }
    }

    private fun stopVoipDownlinkLocked() {
        voipRxRecord?.let { r -> runCatching { r.stop(); r.release() } }
        voipRxRecord = null
        val p = voipRxPolicy
        voipRxPolicy = null
        if (p != null) {
            runCatching {
                audioManager().javaClass.getMethod("unregisterAudioPolicyAsync", p.javaClass).invoke(audioManager(), p)
            }
        }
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

    override fun installPackageFromFd(apkFd: ParcelFileDescriptor?, apkSize: Long): String {
        if (apkFd == null || apkSize <= 0L) {
            runCatching { apkFd?.close() }
            return "ERROR: invalid APK descriptor or size ($apkSize)"
        }
        return try {
            val createProc = ProcessBuilder(
                "cmd", "package", "install-create", "-r", "-d", "-S", apkSize.toString()
            ).redirectErrorStream(true).start()
            val createOut = createProc.inputStream.bufferedReader().readText().trim()
            val createCode = createProc.waitFor()
            val sessionId = Regex("""\[(\d+)]""").find(createOut)?.groupValues?.getOrNull(1)
            if (createCode != 0 || sessionId.isNullOrBlank()) {
                return "ERROR: install-create failed ($createCode): $createOut"
            }

            var streamedBytes = 0L
            val writeProc = ProcessBuilder(
                "cmd", "package", "install-write", "-S", apkSize.toString(), sessionId, "base.apk", "-"
            ).redirectErrorStream(true).start()

            ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { input ->
                writeProc.outputStream.use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        streamedBytes += n
                    }
                    out.flush()
                }
            }
            val writeOut = writeProc.inputStream.bufferedReader().readText().trim()
            val writeCode = writeProc.waitFor()
            if (writeCode != 0 || streamedBytes != apkSize) {
                runCatching {
                    ProcessBuilder("cmd", "package", "install-abandon", sessionId).start().waitFor()
                }
                return "ERROR: install-write failed ($writeCode, streamed=$streamedBytes/$apkSize): $writeOut"
            }

            // Detach install-commit slightly so this Binder reply reaches Shiv cleanly before
            // PackageManagerService swaps and restarts com.nik.voiceassistant.
            ProcessBuilder(
                "sh", "-c", "(sleep 0.4; cmd package install-commit $sessionId) >/dev/null 2>&1 &"
            ).start()
            Log.i(TAG, "OTA session $sessionId staged ($streamedBytes bytes) and committing")
            "OK:$sessionId"
        } catch (t: Throwable) {
            Log.e(TAG, "installPackageFromFd failed: ${t.message}", t)
            "ERROR: ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { apkFd.close() }
        }
    }

    private fun unlinkClientDeathTokenLocked() {
        val prev = clientDeathToken ?: return
        clientDeathToken = null
        runCatching { prev.unlinkToDeath(clientDeathRecipient, 0) }
    }

    override fun registerClientDeathToken(token: IBinder?) {
        if (token == null) return
        synchronized(audioLock) {
            unlinkClientDeathTokenLocked()
            clientDeathToken = token
            try {
                token.linkToDeath(clientDeathRecipient, 0)
            } catch (e: Throwable) {
                Log.w(TAG, "Client token already dead on linkToDeath (${e.message}) — cleaning up")
                clientDeathToken = null
                stopAllLocked()
                exitProcess(0)
            }
        }
    }

    private fun stopAllLocked() {
        stopPrivateMicLocked()
        stopUplinkLocked()
        stopDownlinkLocked()
        stopVoipUplinkLocked()
        stopVoipDownlinkLocked()
        // Only send MODE_NORMAL if this UID-2000 process actually held a mode lock; calling setMode(0)
        // unconditionally mid-call triggers Motorola AudioService "Force unmute the mic when end the call."
        releaseAudioModeLock(force = false)
    }

    override fun stopAllAudioAndReleaseMode() {
        synchronized(audioLock) {
            stopAllLocked()
        }
    }

    private fun runShellWithTimeout(cmd: List<String>, timeoutMs: Long = 1500L): Int {
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) {
            runCatching { proc.destroyForcibly() }
            Log.w(TAG, "Shell command timed out (${timeoutMs}ms): ${cmd.joinToString(" ")}")
            return -1
        }
        return proc.exitValue()
    }

    override fun setSystemSettingToggle(feature: String?, enabled: Boolean): Boolean {
        val cmds = ShizukuSystemCommands.buildToggleCommands(feature, enabled) ?: return false
        return runCatching {
            val code = runShellWithTimeout(cmds.first, 1500L)
            if (code == 0) {
                true
            } else {
                cmds.second?.let { fb -> runShellWithTimeout(fb, 1500L) == 0 } ?: false
            }
        }.onFailure {
            Log.w(TAG, "setSystemSettingToggle($feature=$enabled) failed: ${it.message}")
        }.getOrDefault(false)
    }

    override fun setScreenBrightness(percent: Int): Boolean {
        return runCatching {
            if (percent < 0) {
                runShellWithTimeout(listOf("settings", "put", "system", "screen_brightness_mode", "1"), 1500L) == 0
            } else {
                val level = ShizukuSystemCommands.brightnessLevelFromPercent(percent)
                val modeOk = runShellWithTimeout(listOf("settings", "put", "system", "screen_brightness_mode", "0"), 1500L) == 0
                val valOk = runShellWithTimeout(listOf("settings", "put", "system", "screen_brightness", level.toString()), 1500L) == 0
                modeOk && valOk
            }
        }.onFailure {
            Log.w(TAG, "setScreenBrightness($percent) failed: ${it.message}")
        }.getOrDefault(false)
    }

    override fun injectInput(action: String?, x1: Int, y1: Int, x2: Int, y2: Int, text: String?): Boolean {
        val cmd = ShizukuSystemCommands.buildInputCommand(action, x1, y1, x2, y2, text) ?: return false
        return runCatching {
            runShellWithTimeout(cmd, 2000L) == 0
        }.onFailure {
            Log.w(TAG, "injectInput($action) failed: ${it.message}")
        }.getOrDefault(false)
    }

    @SuppressLint("PrivateApi")
    override fun setMicMute(muted: Boolean): Boolean {
        val am = audioManager()
        val before = runCatching { am.isMicrophoneMute }.getOrDefault(false)
        // 1. Hardware/AudioFlinger mute (works even during WhatsApp / VoIP PAL_STREAM_VOIP_TX!)
        val audioSysOk = runCatching {
            val sysCls = Class.forName("android.media.AudioSystem")
            val m = sysCls.getMethod("muteMicrophone", Boolean::class.javaPrimitiveType)
            (m.invoke(null, muted) as? Int)?.let { it == 0 } ?: true
        }.getOrDefault(false)
        // 2. Framework AudioService mute
        val aidlOk = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, Context.AUDIO_SERVICE) as IBinder
            val stubClass = Class.forName("android.media.IAudioService\$Stub")
            val svc = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            // Try newer Android 14/15/16 signatures first, then older 3-arg signature
            val invoked = runCatching {
                svc.javaClass.getMethod(
                    "setMicrophoneMute",
                    Boolean::class.javaPrimitiveType,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    String::class.java
                ).invoke(svc, muted, "com.android.shell", 0, null)
                true
            }.getOrDefault(false)
            if (invoked) return@runCatching true
            svc.javaClass.getMethod(
                "setMicrophoneMute",
                Boolean::class.javaPrimitiveType,
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(svc, muted, "com.android.shell", 0)
            true
        }.getOrDefault(false)
        var after = runCatching { am.isMicrophoneMute }.getOrDefault(false)
        if ((audioSysOk || aidlOk) && after == muted) {
            Log.i(TAG, "setMicMute($muted) VERIFIED (audioSys=$audioSysOk aidl=$aidlOk $before->$after)")
            return true
        }
        // 3. AudioManager direct fallback
        runCatching {
            am.isMicrophoneMute = muted
        }.onFailure {
            Log.w(TAG, "AudioManager.isMicrophoneMute=$muted failed: ${it.message}")
        }
        after = runCatching { am.isMicrophoneMute }.getOrDefault(false)
        Log.i(TAG, "setMicMute($muted) done (audioSys=$audioSysOk aidl=$aidlOk $before->$after)")
        return after == muted || audioSysOk || aidlOk
    }

    override fun getCallVolume(): Int {
        return runCatching {
            audioManager().getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        }.getOrDefault(-1)
    }

    override fun setCallVolume(index: Int): Boolean {
        return runCatching {
            val am = audioManager()
            val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { am.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(0)
            } else {
                0
            }
            val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            val safe = index.coerceIn(min, max)
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, safe, 0)
            Log.i(TAG, "setCallVolume($safe/$max, min=$min) OK")
            true
        }.onFailure {
            Log.w(TAG, "setCallVolume($index) failed: ${it.message}")
        }.getOrDefault(false)
    }

    override fun ensureSelfWriteSecureSettings(): Boolean {
        return runCatching {
            val shivOk = runShellWithTimeout(
                listOf("pm", "grant", "com.nik.voiceassistant", "android.permission.WRITE_SECURE_SETTINGS"),
                1500L
            ) == 0
            val shizukuOk = runShellWithTimeout(
                listOf("pm", "grant", "moe.shizuku.privileged.api", "android.permission.WRITE_SECURE_SETTINGS"),
                1500L
            ) == 0
            // Exempt Shiv & Shizuku from Motorola Doze/AppStandby throttling so lockscreen WhatsApp replies never stall
            runShellWithTimeout(listOf("cmd", "deviceidle", "whitelist", "+com.nik.voiceassistant"), 1500L)
            runShellWithTimeout(listOf("cmd", "deviceidle", "whitelist", "+moe.shizuku.privileged.api"), 1500L)
            runShellWithTimeout(listOf("cmd", "appops", "set", "com.nik.voiceassistant", "RUN_ANY_IN_BACKGROUND", "allow"), 1500L)
            Log.i(TAG, "ensureSelfWriteSecureSettings(shiv=$shivOk, shizuku=$shizukuOk)")
            shivOk
        }.onFailure {
            Log.w(TAG, "ensureSelfWriteSecureSettings failed: ${it.message}")
        }.getOrDefault(false)
    }

    override fun destroy() {
        synchronized(audioLock) {
            unlinkClientDeathTokenLocked()
            stopAllLocked()
        }
        Log.i(TAG, "CallAudioInjectionService destroyed cleanly")
        exitProcess(0)
    }
}
