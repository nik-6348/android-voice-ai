package com.nik.voiceassistant.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.nik.voiceassistant.BuildConfig
import com.nik.voiceassistant.SecurePrefs
import com.nik.voiceassistant.data.trace.AgentTrace
import com.nik.voiceassistant.shizuku.ShizukuCallBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class OtaReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val gitSha: String = "",
    val downloadUrl: String,
    val useGithubAssetStreamHeader: Boolean = false,
    val sha256: String,
    val sizeBytes: Long = 0L,
    val releaseNotes: String = "",
    val publishedAt: String = ""
)

/**
 * Production Self-Hosted & Private-GitHub OTA Auto-Updater:
 * - Supports both GitHub Releases API (`/repos/<owner>/<repo>/releases/latest`, public or private
 *   with `SecurePrefs.OTA_GITHUB_TOKEN`) and direct `update-manifest.json` URLs.
 * - Enforces 4 security gates before installation:
 *   1) Streaming SHA-256 digest verification against manifest / GitHub release digest
 *   2) Package name match (`com.nik.voiceassistant`)
 *   3) Cryptographic X.509 signing-certificate pinning against the currently installed app's signature
 *   4) Monotonic `versionCode` anti-downgrade check (unless explicit reinstall requested)
 * - Installs silently in 0 taps when Shizuku UID 2000 is active, or falls back cleanly to Android's
 *   `PackageInstaller.Session` directly from private internal storage (`filesDir/ota/`).
 */
object OtaUpdateManager {
    private const val TAG = "OtaUpdateManager"
    private const val PREFS = "shiv_ota_updater"
    private const val DIR_NAME = "ota"
    private const val KEY_MANIFEST_URL = "manifest_url"
    private const val KEY_LAST_CHECK_AT = "last_check_at"
    private const val KEY_LAST_INSTALLED_VC = "last_staged_version_code"
    private const val KEY_AUTO_INSTALL_SILENT = "auto_install_silent"
    private const val VERIFIED_APK_NAME = "verified_update.apk"

    sealed class Phase {
        object Idle : Phase()
        object Checking : Phase()
        data class UpToDate(val checkedVersion: String) : Phase()
        data class UpdateAvailable(val release: OtaReleaseInfo, val isReinstall: Boolean = false) : Phase()
        data class Downloading(val release: OtaReleaseInfo, val progressPercent: Int) : Phase()
        data class Verifying(val release: OtaReleaseInfo) : Phase()
        data class Installing(val release: OtaReleaseInfo, val viaShizuku: Boolean) : Phase()
        object AwaitingUserConfirmation : Phase()
        data class Done(val detail: String) : Phase()
        data class Error(val reason: String) : Phase()
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _dismissedVersion = MutableStateFlow<String?>(null)
    val dismissedVersion: StateFlow<String?> = _dismissedVersion.asStateFlow()

    fun dismissBannerFor(versionName: String) {
        _dismissedVersion.value = versionName
    }

    fun isCustomEndpointConfigured(context: Context): Boolean =
        getEndpointUrl(context) != BuildConfig.DEFAULT_OTA_URL

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun otaDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).also { if (!it.exists()) it.mkdirs() }

    fun getEndpointUrl(context: Context): String =
        prefs(context).getString(KEY_MANIFEST_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: BuildConfig.DEFAULT_OTA_URL

    fun setEndpointUrl(context: Context, url: String) {
        val cleaned = url.trim().ifBlank { BuildConfig.DEFAULT_OTA_URL }
        prefs(context).edit().putString(KEY_MANIFEST_URL, cleaned).apply()
    }

    fun hasGithubToken(context: Context): Boolean =
        !SecurePrefs.secret(context, SecurePrefs.OTA_GITHUB_TOKEN).isNullOrBlank()

    fun setGithubToken(context: Context, token: String?): Boolean =
        SecurePrefs.setSecret(context, SecurePrefs.OTA_GITHUB_TOKEN, token)

    fun isAutoInstallEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_INSTALL_SILENT, true)

    fun setAutoInstallEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_INSTALL_SILENT, enabled).apply()
    }

    /** Deletes staged OTA APK files once the new version has booted cleanly. */
    fun cleanupDeliveredApksIfUpdated(context: Context) {
        val p = prefs(context)
        val stagedVc = p.getInt(KEY_LAST_INSTALLED_VC, -1)
        if (stagedVc in 1..BuildConfig.VERSION_CODE) {
            otaDir(context).listFiles()?.forEach { runCatching { it.delete() } }
            p.edit().remove(KEY_LAST_INSTALLED_VC).apply()
        }
    }

    internal fun onSystemPromptShown() {
        _phase.value = Phase.AwaitingUserConfirmation
    }

    internal fun onInstallResult(ok: Boolean, message: String) {
        _phase.value = if (ok) Phase.Done(message) else Phase.Error(message)
    }

    /** Checks the configured OTA manifest or GitHub Releases API for a newer signed build. */
    suspend fun checkForUpdates(
        context: Context,
        allowSameVersionReinstall: Boolean = false,
        silent: Boolean = false
    ): OtaReleaseInfo? = withContext(Dispatchers.IO) {
        if (!silent) {
            _phase.value = Phase.Checking
            _dismissedVersion.value = null
        }
        val endpoint = getEndpointUrl(context)
        val token = SecurePrefs.secret(context, SecurePrefs.OTA_GITHUB_TOKEN)

        try {
            val body = fetchText(endpoint, token, acceptJson = true)
            val json = JsonParser.parseString(body).asJsonObject
            val release = if (json.has("assets") && json.has("tag_name")) {
                parseGithubReleaseJson(json, token)
            } else {
                parseManifestJson(json)
            }

            prefs(context).edit().putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()

            val currentVc = BuildConfig.VERSION_CODE
            val isNewer = if (release.versionCode > 0) {
                release.versionCode > currentVc
            } else {
                isSemanticVersionNewer(release.versionName, BuildConfig.VERSION_NAME)
            }

            if (isNewer) {
                _phase.value = Phase.UpdateAvailable(release, isReinstall = false)
                return@withContext release
            } else if (allowSameVersionReinstall &&
                (release.versionCode == currentVc || release.versionName.removePrefix("v") == BuildConfig.VERSION_NAME.removePrefix("v"))
            ) {
                _phase.value = Phase.UpdateAvailable(release, isReinstall = true)
                return@withContext release
            } else {
                if (!silent) {
                    _phase.value = Phase.UpToDate("v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                }
                return@withContext null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed (silent=$silent): ${e.message}")
            if (!silent) {
                _phase.value = Phase.Error(e.message ?: "Update check failed")
            }
            return@withContext null
        }
    }

    /**
     * Silently checks for a newer release in the background at most once per [minIntervalMs].
     * When [isAutoInstallEnabled] is ON, Shizuku UID 2000 is bound, and no phone call is active,
     * automatically downloads, verifies all 4 security gates, and silently installs with zero clicks!
     */
    suspend fun autoCheckIfDue(
        context: Context,
        minIntervalMs: Long = 2 * 60 * 60_000L
    ) {
        val currentPhase = _phase.value
        if (currentPhase is Phase.Checking ||
            currentPhase is Phase.Downloading ||
            currentPhase is Phase.Verifying ||
            currentPhase is Phase.Installing ||
            currentPhase is Phase.UpdateAvailable
        ) {
            return
        }
        val lastCheck = prefs(context).getLong(KEY_LAST_CHECK_AT, 0L)
        if (!shouldAutoCheck(lastCheck, System.currentTimeMillis(), minIntervalMs)) return
        val release = checkForUpdates(context, allowSameVersionReinstall = false, silent = true) ?: return
        val callIdle = runCatching {
            com.nik.voiceassistant.service.CallHandoffController.state.value.phase ==
                com.nik.voiceassistant.service.CallHandoffController.Phase.IDLE
        }.getOrDefault(true)
        if (isAutoInstallEnabled(context) && callIdle && ShizukuCallBridge.ensureBound(2000L)) {
            Log.i(TAG, "Auto-installing verified OTA v${release.versionName} silently via Shizuku (0 clicks)")
            AgentTrace.log(AgentTrace.Kind.SESSION, "Auto-installing verified OTA v${release.versionName} silently via Shizuku")
            downloadVerifyAndInstall(context, release, allowReinstallOrSameVersion = false)
        }
    }

    /** 1-click flow: checks for updates and immediately downloads, verifies, and installs if newer. */
    suspend fun checkAndUpdateOneClick(context: Context) {
        val existing = (_phase.value as? Phase.UpdateAvailable)
        if (existing != null) {
            downloadVerifyAndInstall(context, existing.release, allowReinstallOrSameVersion = existing.isReinstall)
            return
        }
        val release = checkForUpdates(context, allowSameVersionReinstall = false, silent = false) ?: return
        downloadVerifyAndInstall(context, release, allowReinstallOrSameVersion = false)
    }

    internal fun shouldAutoCheck(lastCheckAtMs: Long, nowMs: Long, minIntervalMs: Long): Boolean {
        if (lastCheckAtMs <= 0L) return true
        return (nowMs - lastCheckAtMs) >= minIntervalMs
    }

    /**
     * Downloads, SHA-256 verifies, certificate-pins, and installs [release] (silently via Shizuku
     * UID 2000 if active, or via Android `PackageInstaller.Session` fallback).
     */
    suspend fun downloadVerifyAndInstall(
        context: Context,
        release: OtaReleaseInfo,
        allowReinstallOrSameVersion: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val shizukuReady = ShizukuCallBridge.ensureBound(1500L)

        // If Shizuku is unavailable, ensure standard install-unknown-apps permission is granted first
        if (!shizukuReady && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appCtx.packageManager.canRequestPackageInstalls()
        ) {
            _phase.value = Phase.Error("Grant 'Install unknown apps' permission once (or start Shizuku for silent updates)")
            return@withContext
        }

        val dir = otaDir(appCtx)
        val tmpApk = File(dir, "downloading_update.apk.part")
        val verifiedApk = File(dir, VERIFIED_APK_NAME)
        runCatching { tmpApk.delete(); verifiedApk.delete() }

        val token = SecurePrefs.secret(appCtx, SecurePrefs.OTA_GITHUB_TOKEN)

        try {
            _phase.value = Phase.Downloading(release, 0)
            val actualSha256 = downloadWithSha256(
                url = release.downloadUrl,
                token = token,
                useGithubAssetStream = release.useGithubAssetStreamHeader,
                expectedTotalBytes = release.sizeBytes,
                destFile = tmpApk
            ) { pct ->
                _phase.value = Phase.Downloading(release, pct)
            }

            _phase.value = Phase.Verifying(release)

            // Gate 1: Mandatory SHA-256 integrity verification
            val expectedSha = release.sha256.trim().lowercase().removePrefix("sha256:")
            if (expectedSha.length != 64 || !constantTimeHexEquals(expectedSha, actualSha256)) {
                tmpApk.delete()
                throw SecurityException("APK SHA-256 mismatch! Expected ${expectedSha.take(12)}…, got ${actualSha256.take(12)}…")
            }

            // Gate 2, 3, 4: Package name, Signing Certificate Pinning, and VersionCode verification
            verifyApkArchiveAndSignature(
                context = appCtx,
                apkFile = tmpApk,
                allowSameVersion = allowReinstallOrSameVersion
            )

            if (!tmpApk.renameTo(verifiedApk)) {
                tmpApk.copyTo(verifiedApk, overwrite = true)
                tmpApk.delete()
            }

            prefs(appCtx).edit().putInt(KEY_LAST_INSTALLED_VC, release.versionCode.coerceAtLeast(BuildConfig.VERSION_CODE)).apply()

            // Prefer 0-tap silent Shizuku UID 2000 install when bound
            if (ShizukuCallBridge.ensureBound(2000L)) {
                _phase.value = Phase.Installing(release, viaShizuku = true)
                AgentTrace.log(AgentTrace.Kind.SESSION, "Installing verified OTA v${release.versionName} silently via Shizuku")
                val res = ShizukuCallBridge.installVerifiedApk(verifiedApk)
                if (res.isSuccess) {
                    _phase.value = Phase.Done("Update v${release.versionName} staged via Shizuku — restarting Shiv…")
                    return@withContext
                } else {
                    Log.w(TAG, "Shizuku silent install failed (${res.exceptionOrNull()?.message}), falling back to PackageInstaller")
                }
            }

            // Standard Android PackageInstaller fallback (streams directly from private internal filesDir)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
                _phase.value = Phase.Error("Shizuku unavailable and 'Install unknown apps' is off. Enable either to finish installing.")
                return@withContext
            }

            _phase.value = Phase.Installing(release, viaShizuku = false)
            installViaSystemSession(appCtx, verifiedApk)
        } catch (e: Exception) {
            runCatching { tmpApk.delete(); verifiedApk.delete() }
            Log.e(TAG, "OTA update failed: ${e.message}", e)
            AgentTrace.log(AgentTrace.Kind.ERROR, "OTA update failed: ${e.message}")
            _phase.value = Phase.Error(e.message ?: "OTA update failed")
        }
    }

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString.orEmpty()

    private fun JsonObject.intVal(key: String, default: Int = 0): Int =
        runCatching { get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asInt }.getOrNull() ?: default

    private fun JsonObject.longVal(key: String, default: Long = 0L): Long =
        runCatching { get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asLong }.getOrNull() ?: default

    /** Parses our generated `update-manifest.json` format (pure Gson so JVM unit tests exercise it). */
    internal fun parseManifestJson(rawJson: String): OtaReleaseInfo =
        parseManifestJson(JsonParser.parseString(rawJson).asJsonObject)

    internal fun parseManifestJson(json: JsonObject): OtaReleaseInfo {
        val vc = json.intVal("versionCode", 0)
        val vn = json.str("versionName").removePrefix("v").trim()
        val assetApiUrl = json.str("apkAssetApiUrl")
        val url = assetApiUrl.ifBlank { json.str("apkUrl").trim() }
        val isGithubAssetApi = assetApiUrl.isNotBlank() ||
            (url.contains("api.github.com/repos/") && url.contains("/releases/assets/"))
        val sha = json.str("sha256").trim().lowercase().removePrefix("sha256:")
        if (vn.isBlank() || url.isBlank()) {
            throw IllegalArgumentException("Invalid OTA manifest: missing versionName or apkUrl")
        }
        if (sha.length != 64 || !sha.all { it in '0'..'9' || it in 'a'..'f' }) {
            throw SecurityException("OTA manifest rejected: missing valid 64-char SHA-256 digest")
        }
        return OtaReleaseInfo(
            versionCode = vc,
            versionName = vn,
            gitSha = json.str("gitSha"),
            downloadUrl = url,
            useGithubAssetStreamHeader = isGithubAssetApi,
            sha256 = sha,
            sizeBytes = json.longVal("sizeBytes", 0L),
            releaseNotes = json.str("releaseNotes"),
            publishedAt = json.str("publishedAt")
        )
    }

    /**
     * Parses a GitHub Releases API `/releases/latest` response.
     * Prefers an attached `update-manifest.json` asset (contains exact `versionCode` + `sha256`),
     * and falls back to `.apk` asset + GitHub's native `digest` (`sha256:...`) or release body hash.
     */
    internal fun parseGithubReleaseFallbackOnly(rawJson: String, token: String? = null): OtaReleaseInfo =
        parseGithubReleaseJson(JsonParser.parseString(rawJson).asJsonObject, token, fetchRemoteManifestAsset = false)

    private fun parseGithubReleaseJson(
        releaseJson: JsonObject,
        token: String?,
        fetchRemoteManifestAsset: Boolean = true
    ): OtaReleaseInfo {
        val assets = releaseJson.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw IllegalStateException("GitHub release has no assets attached")

        var manifestAssetApiUrl: String? = null
        var apkAssetObj: JsonObject? = null

        for (elem in assets) {
            val a = elem?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val name = a.str("name")
            if (name == "update-manifest.json") {
                manifestAssetApiUrl = a.str("url").ifBlank { a.str("browser_download_url") }
            } else if (name.endsWith(".apk", ignoreCase = true) && apkAssetObj == null) {
                apkAssetObj = a
            }
        }

        if (fetchRemoteManifestAsset && !manifestAssetApiUrl.isNullOrBlank()) {
            val isApiAsset = manifestAssetApiUrl.contains("api.github.com/")
            val manifestText = fetchText(
                url = manifestAssetApiUrl,
                token = token,
                acceptJson = !isApiAsset,
                githubOctetStream = isApiAsset
            )
            val parsed = parseManifestJson(JsonParser.parseString(manifestText).asJsonObject)
            if (!token.isNullOrBlank() && apkAssetObj != null) {
                val apiUrl = apkAssetObj.str("url")
                if (apiUrl.isNotBlank()) {
                    return parsed.copy(downloadUrl = apiUrl, useGithubAssetStreamHeader = true)
                }
            }
            return parsed
        }

        val apk = apkAssetObj
            ?: throw IllegalStateException("No signed .apk or update-manifest.json found in latest release")

        val tagName = releaseJson.str("tag_name").removePrefix("v").trim()
        val body = releaseJson.str("body")
        val shaFromAsset = apk.str("digest").removePrefix("sha256:").trim().lowercase()
        val shaFromBody = Regex("""(?i)sha256[:\s`]*([0-9a-f]{64})""").find(body)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
        val sha = shaFromAsset.takeIf { it.length == 64 } ?: shaFromBody
        if (sha.length != 64) {
            throw SecurityException("Release is missing SHA-256 digest (attach update-manifest.json via release pipeline)")
        }

        val vcFromBody = Regex("""(?i)versionCode[:\s`]*(\d+)""").find(body)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val apiUrl = apk.str("url")
        val browserUrl = apk.str("browser_download_url")
        val useApiStream = !token.isNullOrBlank() && apiUrl.isNotBlank()

        return OtaReleaseInfo(
            versionCode = vcFromBody,
            versionName = tagName.ifBlank { "latest" },
            downloadUrl = if (useApiStream) apiUrl else browserUrl.ifBlank { apiUrl },
            useGithubAssetStreamHeader = useApiStream,
            sha256 = sha,
            sizeBytes = apk.longVal("size", 0L),
            releaseNotes = body.take(1000),
            publishedAt = releaseJson.str("published_at")
        )
    }

    private fun fetchText(
        url: String,
        token: String?,
        acceptJson: Boolean = true,
        githubOctetStream: Boolean = false
    ): String {
        val req = Request.Builder().url(url).apply {
            header("User-Agent", "Shiv-Android-OTA/${BuildConfig.VERSION_NAME}")
            if (githubOctetStream) {
                header("Accept", "application/octet-stream")
            } else if (acceptJson) {
                header("Accept", "application/vnd.github+json, application/json")
            }
            if (!token.isNullOrBlank()) {
                header("Authorization", "Bearer $token")
            }
        }.build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = when (resp.code) {
                    401, 403 -> "Authentication required/denied (HTTP ${resp.code}) — check GitHub OTA token in Settings"
                    404 -> "No release published yet at endpoint (HTTP 404)"
                    else -> "HTTP ${resp.code} ${resp.message}"
                }
                throw IllegalStateException(hint)
            }
            return resp.body?.string() ?: throw IllegalStateException("Empty response from OTA server")
        }
    }

    private fun downloadWithSha256(
        url: String,
        token: String?,
        useGithubAssetStream: Boolean,
        expectedTotalBytes: Long,
        destFile: File,
        onProgress: (Int) -> Unit
    ): String {
        val req = Request.Builder().url(url).apply {
            header("User-Agent", "Shiv-Android-OTA/${BuildConfig.VERSION_NAME}")
            if (useGithubAssetStream) {
                header("Accept", "application/octet-stream")
            }
            if (!token.isNullOrBlank()) {
                header("Authorization", "Bearer $token")
            }
        }.build()

        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("APK download failed (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IllegalStateException("Empty APK download body")
            val total = body.contentLength().takeIf { it > 0L } ?: expectedTotalBytes
            var downloaded = 0L
            var lastPct = -1

            body.byteStream().use { input ->
                FileOutputStream(destFile).use { out ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    out.fd.sync()
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Cryptographically verifies that [apkFile]:
     * 1. Parses as a valid Android APK with `packageName == context.packageName`
     * 2. Has `versionCode >= BuildConfig.VERSION_CODE` (strictly `>` unless [allowSameVersion])
     * 3. Is signed by the EXACT same signing certificate as the currently installed Shiv app!
     */
    private fun verifyApkArchiveAndSignature(
        context: Context,
        apkFile: File,
        allowSameVersion: Boolean
    ) {
        val pm = context.packageManager
        val archiveInfo = getPackageInfoWithCerts(pm, apkPath = apkFile.absolutePath)
            ?: throw SecurityException("Downloaded file is not a valid Android APK archive")

        if (archiveInfo.packageName != context.packageName) {
            throw SecurityException("APK package mismatch: expected ${context.packageName}, got ${archiveInfo.packageName}")
        }

        val archiveVc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode
        }

        if (!allowSameVersion && archiveVc <= BuildConfig.VERSION_CODE) {
            throw SecurityException("Anti-downgrade guard: APK versionCode ($archiveVc) is not newer than installed (${BuildConfig.VERSION_CODE})")
        }
        if (allowSameVersion && archiveVc < BuildConfig.VERSION_CODE) {
            throw SecurityException("Anti-downgrade guard: APK versionCode ($archiveVc) is older than installed (${BuildConfig.VERSION_CODE})")
        }

        val installedInfo = getPackageInfoWithCerts(pm, packageName = context.packageName)
            ?: throw IllegalStateException("Unable to read installed package certificates")

        val installedFingerprints = extractCertSha256Set(installedInfo)
        val archiveFingerprints = extractCertSha256Set(archiveInfo)

        if (installedFingerprints.isEmpty() || archiveFingerprints.isEmpty() ||
            installedFingerprints.intersect(archiveFingerprints).isEmpty()
        ) {
            throw SecurityException(
                "APK signing certificate mismatch! Refusing to install an APK not signed with your release keystore."
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoWithCerts(
        pm: PackageManager,
        apkPath: String? = null,
        packageName: String? = null
    ): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            if (apkPath != null) {
                pm.getPackageArchiveInfo(apkPath, flags)
            } else {
                pm.getPackageInfo(packageName!!, flags)
            }
        } else {
            val flags = PackageManager.GET_SIGNATURES
            if (apkPath != null) {
                pm.getPackageArchiveInfo(apkPath, flags)
            } else {
                pm.getPackageInfo(packageName!!, flags)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractCertSha256Set(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            info.signatures
        } ?: return emptySet()

        return sigs.mapNotNull { sig ->
            runCatching {
                MessageDigest.getInstance("SHA-256")
                    .digest(sig.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }

    private fun installViaSystemSession(context: Context, verifiedApk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(verifiedApk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            verifiedApk.inputStream().use { input ->
                session.openWrite("base.apk", 0, verifiedApk.length()).use { out ->
                    input.copyTo(out, bufferSize = 65536)
                    session.fsync(out)
                }
            }
            val callbackIntent = Intent(context, OtaInstallReceiver::class.java).apply {
                setPackage(context.packageName)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, pendingFlags)
            session.commit(pending.intentSender)
        }
    }

    internal fun constantTimeHexEquals(expected: String, actual: String): Boolean {
        if (expected.length != actual.length) return false
        return MessageDigest.isEqual(
            expected.lowercase().toByteArray(Charsets.UTF_8),
            actual.lowercase().toByteArray(Charsets.UTF_8)
        )
    }

    internal fun isSemanticVersionNewer(remote: String, current: String): Boolean {
        val rParts = remote.removePrefix("v").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.removePrefix("v").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }
}
