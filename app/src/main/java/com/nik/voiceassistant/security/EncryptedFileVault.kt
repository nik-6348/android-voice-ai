package com.nik.voiceassistant.security

import android.content.Context
import android.util.Log
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Android Keystore-backed AES-256-GCM streaming file vault for sensitive local artifacts
 * (call WAV recordings, post-call summaries/transcripts, conversation history, macros).
 *
 * Files are written atomically via temp file + rename so crashes mid-write cannot corrupt
 * existing encrypted records. Reads remain backward-compatible with pre-Phase-2 plaintext files
 * so no user history or recordings are lost during upgrade.
 */
object EncryptedFileVault {

    private const val TAG = "EncryptedFileVault"
    private const val PLAYBACK_TMP_DIR = "playback_tmp"
    const val ENC_SUFFIX = ".enc"

    // Custom header magic on `.enc` files is NOT used by Jetpack EncryptedFile itself (Tink
    // StreamingAead prepends its own keyset ciphertext header). We store encrypted files with `.enc`
    // suffix or `.wav.enc` suffix cleanly to distinguish encrypted vs legacy plaintext files.

    @Volatile private var cachedMasterKey: MasterKey? = null

    private fun masterKey(context: Context): MasterKey {
        cachedMasterKey?.let { return it }
        return synchronized(this) {
            cachedMasterKey ?: MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
                .also { cachedMasterKey = it }
        }
    }

    /** Atomically writes UTF-8 text encrypted via Keystore AES-256-GCM. Falls back safely only if Keystore unavailable. */
    fun writeEncryptedText(context: Context, targetFile: File, text: String): Boolean {
        return writeEncryptedBytes(context, targetFile, text.toByteArray(Charsets.UTF_8))
    }

    /** Atomically writes raw bytes encrypted via Keystore AES-256-GCM. */
    fun writeEncryptedBytes(context: Context, targetFile: File, bytes: ByteArray): Boolean {
        return writeEncryptedStream(context, targetFile) { out ->
            out.write(bytes)
        }
    }

    /**
     * Streams encrypted content into [targetFile] using [writer] without holding large payloads
     * (like multi-megabyte call WAVs) in RAM.
     *
     * IMPORTANT: Jetpack [EncryptedFile] uses `file.getName().getBytes(UTF_8)` as the AES-GCM-HKDF
     * AAD. Staging inside an ephemeral sibling directory using the EXACT [targetFile.name] keeps
     * the AAD identical before and after the atomic rename.
     */
    fun writeEncryptedStream(context: Context, targetFile: File, writer: (OutputStream) -> Unit): Boolean {
        val appCtx = context.applicationContext
        targetFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val (stagingDir, stagedFile) = stagedFileFor(targetFile)
        return try {
            stagingDir.mkdirs()
            // EncryptedFile refuses to overwrite an existing file, so stagedFile is fresh inside stagingDir
            val enc = EncryptedFile.Builder(
                appCtx,
                stagedFile,
                masterKey(appCtx),
                EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
            ).build()
            enc.openFileOutput().use { out ->
                writer(out)
                out.flush()
            }
            if (!replaceTargetAtomically(stagedFile, targetFile)) {
                Log.w(TAG, "Atomic rename failed for ${targetFile.name}; retrying backup-protected direct write")
                val backupFile = if (targetFile.exists()) {
                    File(stagingDir, "${targetFile.name}.fallback.bak").also { bak ->
                        if (!targetFile.renameTo(bak)) {
                            targetFile.copyTo(bak, overwrite = true)
                            targetFile.delete()
                        }
                    }
                } else {
                    null
                }
                try {
                    val encDirect = EncryptedFile.Builder(
                        appCtx,
                        targetFile,
                        masterKey(appCtx),
                        EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
                    ).build()
                    encDirect.openFileOutput().use { out ->
                        writer(out)
                        out.flush()
                    }
                    backupFile?.let { runCatching { it.delete() } }
                } catch (directErr: Exception) {
                    if (backupFile != null && backupFile.exists()) {
                        runCatching {
                            if (targetFile.exists()) targetFile.delete()
                            if (!backupFile.renameTo(targetFile)) {
                                backupFile.copyTo(targetFile, overwrite = true)
                            }
                        }
                    }
                    throw directErr
                }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted stream write failed for ${targetFile.name}: ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            runCatching { stagingDir.deleteRecursively() }
        }
    }

    internal fun stagedFileFor(
        targetFile: File,
        token: String = UUID.randomUUID().toString().take(8)
    ): Pair<File, File> {
        val parent = targetFile.parentFile ?: File(".")
        val stagingDir = File(parent, ".staging_$token")
        return stagingDir to File(stagingDir, targetFile.name)
    }

    internal fun replaceTargetAtomically(stagedFile: File, targetFile: File): Boolean {
        if (!stagedFile.exists()) return false
        if (stagedFile.renameTo(targetFile)) return true
        val backup = if (targetFile.exists()) {
            File(stagedFile.parentFile ?: targetFile.parentFile, "${targetFile.name}.bak").also { bak ->
                if (!targetFile.renameTo(bak)) targetFile.delete()
            }
        } else {
            null
        }
        return if (stagedFile.renameTo(targetFile)) {
            backup?.let { runCatching { it.delete() } }
            true
        } else {
            backup?.let { runCatching { it.renameTo(targetFile) } }
            false
        }
    }

    /** Opens a buffered decrypted InputStream from an `.enc` file, or plain FileInputStream for legacy files. */
    fun openInputStream(context: Context, file: File): InputStream {
        val appCtx = context.applicationContext
        if (isEncryptedFile(file)) {
            return EncryptedFile.Builder(
                appCtx,
                file,
                masterKey(appCtx),
                EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
            ).build().openFileInput()
        }
        return FileInputStream(file)
    }

    /** Reads text from either an encrypted `.enc` file or a legacy plaintext file. */
    fun readText(context: Context, file: File): String? {
        if (!file.exists()) return null
        return try {
            if (isEncryptedFile(file)) {
                openInputStream(context, file).use { input ->
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        baos.write(buf, 0, n)
                    }
                    baos.toString(Charsets.UTF_8.name())
                }
            } else {
                // Might still be legacy plaintext, OR an encrypted file stored without suffix;
                // attempt plaintext JSON peek first (`{` or `[`), otherwise try EncryptedFile
                val raw = file.readBytes()
                val firstChar = raw.firstOrNull { !it.toInt().toChar().isWhitespace() }?.toInt()?.toChar()
                if (firstChar == '{' || firstChar == '[') {
                    String(raw, Charsets.UTF_8)
                } else {
                    try {
                        EncryptedFile.Builder(
                            context.applicationContext,
                            file,
                            masterKey(context.applicationContext),
                            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
                        ).build().openFileInput().use { it.readBytes().toString(Charsets.UTF_8) }
                    } catch (_: Exception) {
                        String(raw, Charsets.UTF_8)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unreadable vault file ${file.name}: ${e.javaClass.simpleName}")
            null
        }
    }

    fun isEncryptedFile(file: File): Boolean = file.name.endsWith(ENC_SUFFIX, ignoreCase = true)

    /**
     * For Android MediaPlayer playback of encrypted `.wav.enc` files: decrypts to an ephemeral
     * file in `cacheDir/playback_tmp/` so MediaPlayer can seek/speed-adjust cleanly.
     * Callers MUST delete the returned temp file (if `isTemporary == true`) on dispose.
     */
    data class PlaybackHandle(val file: File, val isTemporary: Boolean)

    fun prepareAudioForPlayback(context: Context, path: String?): PlaybackHandle? {
        if (path.isNullOrBlank()) return null
        val src = File(path)
        if (!src.exists() || src.length() <= 44L) return null
        if (!isEncryptedFile(src)) {
            return PlaybackHandle(src, isTemporary = false)
        }
        val tmpDir = File(context.applicationContext.cacheDir, PLAYBACK_TMP_DIR)
        if (!tmpDir.exists()) tmpDir.mkdirs()
        val tmpWav = File(tmpDir, "play_${UUID.randomUUID()}.wav")
        return try {
            openInputStream(context, src).use { input ->
                tmpWav.outputStream().use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            if (tmpWav.length() <= 44L) {
                tmpWav.delete()
                null
            } else {
                PlaybackHandle(tmpWav, isTemporary = true)
            }
        } catch (e: Exception) {
            runCatching { tmpWav.delete() }
            Log.e(TAG, "Failed to decrypt call audio ${src.name}: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Shreds any leftover decrypted playback temp files and orphaned staging dirs on startup. */
    fun cleanupTempPlaybackFiles(context: Context) {
        val appCtx = context.applicationContext
        val tmpDir = File(appCtx.cacheDir, PLAYBACK_TMP_DIR)
        if (tmpDir.exists()) {
            tmpDir.listFiles()?.forEach { runCatching { it.delete() } }
        }
        val staleDirs = listOf(
            appCtx.filesDir,
            File(appCtx.filesDir, "call_recordings"),
            File(appCtx.filesDir, "call_summaries"),
            File(appCtx.filesDir, "conversation_history"),
            File(appCtx.filesDir, "memory"),
            File(appCtx.filesDir, "knowledge")
        )
        staleDirs.forEach { parent ->
            if (!parent.exists()) return@forEach
            parent.listFiles { f -> f.isDirectory && f.name.startsWith(".staging_") }
                ?.forEach { runCatching { it.deleteRecursively() } }
        }
    }
}
