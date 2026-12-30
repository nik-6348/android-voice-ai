package com.nik.voiceassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.nik.voiceassistant.SecurePrefs
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.service.CallHandoffController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Generates and caches short Hindi / English voice previews using the Gemini Live API
 * so users can audition any voice before selecting it for Shiv.
 */
object VoicePreviewPlayer {
    private const val TAG = "VoicePreviewPlayer"
    private const val ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val SAMPLE_RATE = 24000
    private const val MAX_PCM_BYTES = 1_600_000 // ~33s of 24kHz 16-bit mono PCM
    private const val MIN_CACHE_BYTES = 4_800   // ~0.1s
    private const val SOCKET_TIMEOUT_SEC = 18L

    enum class PreviewLang(val code: String, val label: String) {
        EN("en", "EN"),
        HI("hi", "HI")
    }

    data class PreviewState(
        val voiceId: String? = null,
        val lang: PreviewLang? = null,
        val loading: Boolean = false,
        val playing: Boolean = false
    ) {
        fun isActive(id: String, targetLang: PreviewLang): Boolean =
            voiceId == id && lang == targetLang && (loading || playing)

        fun isLoading(id: String, targetLang: PreviewLang): Boolean =
            voiceId == id && lang == targetLang && loading

        fun isPlaying(id: String, targetLang: PreviewLang): Boolean =
            voiceId == id && lang == targetLang && playing
    }

    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gson = Gson()
    private val io = Executors.newSingleThreadExecutor()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .build()

    private val generation = AtomicInteger(0)
    private val lock = Any()
    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var timeoutTask: ScheduledFuture<*>? = null

    fun toggle(
        context: Context,
        voiceId: String,
        lang: PreviewLang,
        model: String,
        assistantName: String,
        ownerName: String,
        onError: (String) -> Unit
    ) {
        val current = _state.value
        if (current.isActive(voiceId, lang)) {
            stop()
            return
        }
        if (CallHandoffController.state.value.phase != CallHandoffController.Phase.IDLE) {
            postError(onError, "Finish the active call before previewing voices")
            return
        }

        val appCtx = context.applicationContext
        val safeModel = model.trim().removePrefix("models/").ifBlank { VoiceSession.DEFAULT_LIVE_MODEL }
        val safeAssistant = assistantName.trim().ifBlank { "Shiv" }
        val safeOwner = ownerName.trim()
        val cacheFile = cacheFileFor(appCtx, safeModel, voiceId, lang, safeAssistant, safeOwner)

        val gen = startGeneration(voiceId, lang, loading = !cacheFile.exists(), playing = cacheFile.exists())

        if (cacheFile.exists() && cacheFile.length() >= MIN_CACHE_BYTES) {
            io.execute {
                playCachedFile(gen, cacheFile, onError)
            }
            return
        }

        val apiKey = SecurePrefs.secret(appCtx, SecurePrefs.GEMINI_API_KEY)
        if (apiKey.isNullOrBlank()) {
            stopIfCurrent(gen)
            postError(onError, "Add your Gemini API key in Connection settings to preview voices")
            return
        }

        val cleanedKey = cleanKey(apiKey)
        val request = try {
            Request.Builder().url(ENDPOINT).header("x-goog-api-key", cleanedKey).build()
        } catch (_: IllegalArgumentException) {
            stopIfCurrent(gen)
            postError(onError, "Gemini API key contains invalid characters")
            return
        }

        val pcmBuffer = ByteArrayOutputStream()
        var startedPlayback = false
        var receivedTurnComplete = false

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (generation.get() != gen) {
                    webSocket.close(1000, "cancelled")
                    return
                }
                val setup = buildSetupPayload(safeModel, voiceId, lang)
                webSocket.send(gson.toJson(mapOf("setup" to setup)))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerMessage(webSocket, bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(webSocket, text)
            }

            private fun handleServerMessage(webSocket: WebSocket, raw: String) {
                if (generation.get() != gen) return
                val root = try {
                    JsonParser.parseString(raw).asJsonObject
                } catch (e: Exception) {
                    Log.w(TAG, "Malformed preview message: ${e.message}")
                    return
                }

                if (root.has("setupComplete")) {
                    val prompt = buildPrompt(lang, safeAssistant, safeOwner, voiceId)
                    val content = mapOf(
                        "clientContent" to mapOf(
                            "turns" to listOf(
                                mapOf(
                                    "role" to "user",
                                    "parts" to listOf(mapOf("text" to prompt))
                                )
                            ),
                            "turnComplete" to true
                        )
                    )
                    webSocket.send(gson.toJson(content))
                    return
                }

                root.getAsJsonObject("error")?.let { err ->
                    val msg = err.get("message")?.asString?.take(120) ?: "Preview failed"
                    closeResources(gen)
                    postError(onError, msg)
                    return
                }

                val serverContent = root.getAsJsonObject("serverContent") ?: return
                val modelTurn = serverContent.getAsJsonObject("modelTurn")
                val parts = modelTurn?.getAsJsonArray("parts")
                if (parts != null) {
                    for (el in parts) {
                        if (generation.get() != gen) return
                        val inlineData = el.asJsonObject?.getAsJsonObject("inlineData") ?: continue
                        val mime = inlineData.get("mimeType")?.asString.orEmpty()
                        if (!mime.startsWith("audio/pcm")) continue
                        val b64 = inlineData.get("data")?.asString ?: continue
                        val chunk = try {
                            Base64.decode(b64, Base64.DEFAULT)
                        } catch (_: IllegalArgumentException) {
                            continue
                        }
                        if (chunk.isEmpty()) continue
                        if (pcmBuffer.size() + chunk.size <= MAX_PCM_BYTES) {
                            pcmBuffer.write(chunk)
                        }
                        if (!startedPlayback) {
                            startedPlayback = true
                            _state.value = PreviewState(voiceId = voiceId, lang = lang, loading = false, playing = true)
                            cancelTimeout(gen)
                        }
                        writeToTrack(gen, chunk)
                    }
                }

                if (serverContent.get("turnComplete")?.asBoolean == true) {
                    receivedTurnComplete = true
                    webSocket.close(1000, "done")
                    val allBytes = pcmBuffer.toByteArray()
                    io.execute {
                        if (allBytes.size >= MIN_CACHE_BYTES) {
                            runCatching {
                                cacheFile.parentFile?.mkdirs()
                                cacheFile.writeBytes(allBytes)
                            }.onFailure { Log.w(TAG, "Failed to cache preview: ${it.message}") }
                        }
                        waitForTrackDrain(gen, allBytes.size)
                        stopIfCurrent(gen)
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (generation.get() != gen) return
                if (!receivedTurnComplete) {
                    if (pcmBuffer.size() >= MIN_CACHE_BYTES) {
                        val bytes = pcmBuffer.toByteArray()
                        io.execute {
                            waitForTrackDrain(gen, bytes.size)
                            stopIfCurrent(gen)
                        }
                    } else {
                        stopIfCurrent(gen)
                        val msg = reason.takeIf { it.isNotBlank() }?.let { "Voice preview refused ($code): ${it.take(100)}" }
                            ?: "Couldn't preview this voice"
                        postError(onError, msg)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (generation.get() != gen) return
                stopIfCurrent(gen)
                val detail = response?.code?.let { "HTTP $it" } ?: (t.message?.take(80) ?: "network error")
                postError(onError, "Preview failed: $detail")
            }
        }

        synchronized(lock) {
            if (generation.get() != gen) return
            activeSocket = http.newWebSocket(request, listener)
            timeoutTask = scheduler.schedule({
                if (generation.get() == gen && _state.value.loading) {
                    stopIfCurrent(gen)
                    postError(onError, "Voice preview timed out")
                }
            }, SOCKET_TIMEOUT_SEC, TimeUnit.SECONDS)
        }
    }

    fun stop() {
        val gen = generation.incrementAndGet()
        synchronized(lock) {
            timeoutTask?.cancel(false)
            timeoutTask = null
            activeSocket?.let { runCatching { it.cancel() } }
            activeSocket = null
            activeTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
                }
            }
            activeTrack = null
        }
        if (generation.get() == gen) {
            _state.value = PreviewState()
        }
    }

    private fun startGeneration(voiceId: String, lang: PreviewLang, loading: Boolean, playing: Boolean): Int {
        val gen = generation.incrementAndGet()
        synchronized(lock) {
            timeoutTask?.cancel(false)
            timeoutTask = null
            activeSocket?.let { runCatching { it.cancel() } }
            activeSocket = null
            activeTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
                }
            }
            activeTrack = null
        }
        _state.value = PreviewState(voiceId = voiceId, lang = lang, loading = loading, playing = playing)
        return gen
    }

    private fun closeResources(gen: Int) {
        synchronized(lock) {
            if (generation.get() != gen) return
            timeoutTask?.cancel(false)
            timeoutTask = null
            activeSocket?.let { runCatching { it.cancel() } }
            activeSocket = null
            activeTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
                }
            }
            activeTrack = null
        }
        _state.value = PreviewState()
    }

    private fun stopIfCurrent(gen: Int) {
        if (generation.get() != gen) return
        closeResources(gen)
    }

    private fun cancelTimeout(gen: Int) {
        synchronized(lock) {
            if (generation.get() != gen) return
            timeoutTask?.cancel(false)
            timeoutTask = null
        }
    }

    private fun ensureTrack(gen: Int): AudioTrack? {
        synchronized(lock) {
            if (generation.get() != gen) return null
            activeTrack?.let { return it }
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLE_RATE) // at least ~0.5s buffer for smooth preview playback
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.onFailure {
                Log.e(TAG, "Failed to create AudioTrack: ${it.message}")
            }.getOrNull() ?: return null
            runCatching { track.play() }
            activeTrack = track
            return track
        }
    }

    private fun writeToTrack(gen: Int, chunk: ByteArray) {
        val track = ensureTrack(gen) ?: return
        var offset = 0
        while (offset < chunk.size && generation.get() == gen) {
            val written = runCatching {
                track.write(chunk, offset, chunk.size - offset, AudioTrack.WRITE_BLOCKING)
            }.getOrElse { -1 }
            if (written <= 0) break
            offset += written
        }
    }

    private fun waitForTrackDrain(gen: Int, totalBytes: Int) {
        val track = synchronized(lock) {
            if (generation.get() != gen) return
            activeTrack
        } ?: return
        val totalFrames = (totalBytes / 2).toLong()
        val maxWaitMs = ((totalFrames * 1000L) / SAMPLE_RATE + 800L).coerceIn(1000L, 12_000L)
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (generation.get() == gen && System.currentTimeMillis() < deadline) {
            val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrNull() ?: break
            if (head >= totalFrames) break
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun playCachedFile(gen: Int, file: File, onError: (String) -> Unit) {
        val data = runCatching { file.readBytes() }.getOrElse {
            stopIfCurrent(gen)
            postError(onError, "Couldn't read cached voice preview")
            return
        }
        val chunkSize = 4096
        var offset = 0
        while (offset < data.size && generation.get() == gen) {
            val end = (offset + chunkSize).coerceAtMost(data.size)
            writeToTrack(gen, data.copyOfRange(offset, end))
            offset = end
        }
        waitForTrackDrain(gen, data.size)
        stopIfCurrent(gen)
    }

    private fun buildSetupPayload(model: String, voiceId: String, lang: PreviewLang): Map<String, Any> {
        val generationConfig = buildMap<String, Any> {
            put("responseModalities", listOf("AUDIO"))
            put(
                "speechConfig",
                mapOf("voiceConfig" to mapOf("prebuiltVoiceConfig" to mapOf("voiceName" to voiceId)))
            )
            when {
                model.contains("2.5") -> put("thinkingConfig", mapOf("thinkingBudget" to 0))
                model.startsWith("gemini-4") -> put("thinkingConfig", mapOf("thinkingLevel" to "MINIMAL"))
                model.contains("extended-thinking") -> put("thinkingConfig", mapOf("thinkingLevel" to "LOW"))
            }
        }
        val sys = if (lang == PreviewLang.HI) {
            "You are previewing your voice in natural Indian Hindi. Say only the exact sentence requested, warmly and clearly, with no extra words."
        } else {
            "You are previewing your voice in natural Indian English. Say only the exact sentence requested, warmly and clearly, with no extra words."
        }
        return mapOf(
            "model" to "models/$model",
            "generationConfig" to generationConfig,
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to sys)))
        )
    }

    private fun buildPrompt(lang: PreviewLang, assistantName: String, ownerName: String, voiceId: String): String {
        val isFemale = VoicePersonaLogic.resolveGender(voiceId) == VoicePersonaLogic.VoiceGender.FEMALE
        return if (lang == PreviewLang.HI) {
            val verb = if (isFemale) "बोल रही हूँ" else "बोल रहा हूँ"
            val helpVerb = if (isFemale) "सकती हूँ" else "सकता हूँ"
            if (ownerName.isNotBlank()) {
                "हैलो, मैं $assistantName $verb। $ownerName अभी बिज़ी हैं, बताइए मैं आपकी क्या मदद कर $helpVerb?"
            } else {
                "हैलो, मैं $assistantName $verb। बताइए मैं आपकी क्या मदद कर $helpVerb?"
            }
        } else {
            if (ownerName.isNotBlank()) {
                "Hey, $assistantName here on $ownerName's phone. How can I help you today?"
            } else {
                "Hey, $assistantName here. How can I help you today?"
            }
        }
    }

    private fun cacheFileFor(
        context: Context,
        model: String,
        voiceId: String,
        lang: PreviewLang,
        assistantName: String,
        ownerName: String
    ): File {
        val raw = "v2|$model|$voiceId|${lang.code}|$assistantName|$ownerName"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "voice_previews"), "${lang.code}_$hash.pcm")
    }

    private fun cleanKey(key: String): String =
        key.trim().filterNot { it.isWhitespace() || it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

    private fun postError(onError: (String) -> Unit, msg: String) {
        mainHandler.post { onError(msg) }
    }
}
