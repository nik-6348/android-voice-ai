package com.nik.voiceassistant.updater

import com.nik.voiceassistant.watchdog.CrashReport
import com.nik.voiceassistant.watchdog.CrashWatchdog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaUpdateManagerTest {

    private val validSha = "a3f5c8e90123456789abcdef0123456789abcdef0123456789abcdef01234567"

    @Test
    fun parsesValidCustomManifest() {
        val raw = """
            {
              "versionCode": 130,
              "versionName": "v1.2.5",
              "gitSha": "bd5e1017",
              "apkUrl": "https://github.com/nik-6348/android-voice-ai/releases/download/v1.2.5/Shiv.apk",
              "sha256": "sha256:${validSha.uppercase()}",
              "sizeBytes": 58123456,
              "releaseNotes": "Silent Shizuku OTA & watchdog"
            }
        """.trimIndent()

        val info = OtaUpdateManager.parseManifestJson(raw)
        assertEquals(130, info.versionCode)
        assertEquals("1.2.5", info.versionName)
        assertEquals("bd5e1017", info.gitSha)
        assertEquals(validSha, info.sha256)
        assertEquals(58123456L, info.sizeBytes)
        assertFalse(info.useGithubAssetStreamHeader)
    }

    @Test(expected = SecurityException::class)
    fun rejectsManifestWithoutValidSha256() {
        val raw = """
            {
              "versionCode": 130,
              "versionName": "1.2.5",
              "apkUrl": "https://example.com/Shiv.apk",
              "sha256": "too_short_or_missing"
            }
        """.trimIndent()
        OtaUpdateManager.parseManifestJson(raw)
    }

    @Test
    fun parsesPrivateGithubReleaseWithAssetStreamHeader() {
        val raw = """
            {
              "tag_name": "v1.3.0",
              "body": "Release notes\nversionCode: 142\n",
              "published_at": "2026-12-27T10:00:00Z",
              "assets": [
                {
                  "name": "Shiv-v1.3.0-bd5e1017.apk",
                  "url": "https://api.github.com/repos/nik-6348/android-voice-ai/releases/assets/998877",
                  "browser_download_url": "https://github.com/nik-6348/android-voice-ai/releases/download/v1.3.0/Shiv.apk",
                  "size": 55000111,
                  "digest": "sha256:$validSha"
                }
              ]
            }
        """.trimIndent()

        val privateInfo = OtaUpdateManager.parseGithubReleaseFallbackOnly(raw, token = "ghp_secret")
        assertEquals(142, privateInfo.versionCode)
        assertEquals("1.3.0", privateInfo.versionName)
        assertEquals("https://api.github.com/repos/nik-6348/android-voice-ai/releases/assets/998877", privateInfo.downloadUrl)
        assertTrue(privateInfo.useGithubAssetStreamHeader)
        assertEquals(validSha, privateInfo.sha256)
    }

    @Test
    fun comparesSemanticVersionsAndConstantTimeDigests() {
        assertTrue(OtaUpdateManager.isSemanticVersionNewer("v1.0.125", "1.0.122"))
        assertTrue(OtaUpdateManager.isSemanticVersionNewer("1.2.0", "1.1.99"))
        assertFalse(OtaUpdateManager.isSemanticVersionNewer("1.0.122", "1.0.122"))
        assertFalse(OtaUpdateManager.isSemanticVersionNewer("1.0.99", "1.0.122"))

        assertTrue(OtaUpdateManager.constantTimeHexEquals(validSha, validSha.uppercase()))
        assertFalse(OtaUpdateManager.constantTimeHexEquals(validSha, validSha.dropLast(1) + "0"))

        assertTrue(OtaUpdateManager.shouldAutoCheck(0L, 1_000_000L, 7_200_000L))
        assertFalse(OtaUpdateManager.shouldAutoCheck(5_000_000L, 5_100_000L, 7_200_000L))
        assertTrue(OtaUpdateManager.shouldAutoCheck(1_000_000L, 8_200_000L, 7_200_000L))
    }

    @Test
    fun crashReportClipboardFormatIncludesBuildMetadata() {
        val report = CrashReport(
            id = "test-id",
            timestamp = 1735290000000L,
            timeFormatted = "2026-12-27 11:30:00",
            versionName = "1.0.123",
            versionCode = 123,
            gitSha = "bd5e1017",
            device = "motorola edge 50 fusion (SDK 34)",
            threadName = "main",
            exceptionType = "java.lang.IllegalStateException",
            message = "Audio server reset",
            audioModeAtCrash = 3,
            stackTrace = "java.lang.IllegalStateException: Audio server reset\n    at MainActivity.onCreate"
        )
        val formatted = CrashWatchdog.formatReportForClipboard(report)
        assertTrue(formatted.contains("1.0.123 (123) [bd5e1017]"))
        assertTrue(formatted.contains("AudioMode: 3"))
        assertTrue(formatted.contains("Audio server reset"))
    }
}
