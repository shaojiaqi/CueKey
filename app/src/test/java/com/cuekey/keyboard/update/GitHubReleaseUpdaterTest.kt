package com.cuekey.keyboard.update

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitHubReleaseUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun semVerComparatorHandlesVariousFormatsAccurately() {
        assertTrue(SemVerComparator.isNewer("v2.1.0", "2.0.2"))
        assertTrue(SemVerComparator.isNewer("2.1.1", "v2.1.0"))
        assertTrue(SemVerComparator.isNewer("v3.0.0", "v2.9.9"))
        assertTrue(SemVerComparator.isNewer("v2.10.0", "v2.2.0"))
        assertTrue(SemVerComparator.isNewer("v2.1.0", "v2.1.0-beta.1"))

        assertFalse(SemVerComparator.isNewer("v2.1.0", "2.1.0"))
        assertFalse(SemVerComparator.isNewer("2.0.2", "v2.1.0"))
        assertFalse(SemVerComparator.isNewer("v2.1", "2.1.0"))
        assertFalse(SemVerComparator.isNewer("v2.1.0-rc.1", "2.1.0"))
        assertEquals(0, SemVerComparator.compare("v2.1.0", "2.1.0"))
    }

    @Test
    fun parsesLatestReleaseJsonAndPicksFirstApkAsset() {
        val sampleJson = """
            {
              "tag_name": "v2.2.0",
              "html_url": "https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0",
              "body": "## What's New\n- Faster OCR\n- Better voice polish",
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "size": 128,
                  "browser_download_url": "https://github.com/shaojiaqi/CueKey/releases/download/v2.2.0/SHA256SUMS.txt"
                },
                {
                  "name": "CueKey-v2.2.0.apk",
                  "size": 52428800,
                  "browser_download_url": "https://github.com/shaojiaqi/CueKey/releases/download/v2.2.0/CueKey-v2.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val updater = GitHubReleaseUpdater()
        val info = updater.parseLatestReleaseJson(sampleJson)
        assertNotNull(info)
        assertEquals("v2.2.0", info!!.tagName)
        assertEquals("2.2.0", info.versionName)
        assertEquals("CueKey-v2.2.0.apk", info.apkName)
        assertEquals(52428800L, info.apkSizeBytes)
        assertEquals(
            "https://github.com/shaojiaqi/CueKey/releases/download/v2.2.0/CueKey-v2.2.0.apk",
            info.apkDownloadUrl
        )
        assertTrue(info.releaseNotes.contains("Faster OCR"))
    }

    @Test
    fun returnsNullWhenReleaseHasNoApkAsset() {
        val noApkJson = """
            {
              "tag_name": "v2.2.0",
              "html_url": "https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0",
              "body": "Source only",
              "assets": [
                { "name": "notes.txt", "size": 20, "browser_download_url": "https://example.com/notes.txt" }
              ]
            }
        """.trimIndent()
        val updater = GitHubReleaseUpdater()
        assertNull(updater.parseLatestReleaseJson(noApkJson))
    }

    @Test
    fun mirrorPrefixAppliesCleanlyWithoutDoubleSlashOrDoublePrefix() {
        val raw = "https://github.com/shaojiaqi/CueKey/releases/download/v2.1.0/CueKey-v2.1.0.apk"
        assertEquals(raw, GitHubReleaseUpdater.applyMirrorPrefix(raw, ""))
        assertEquals(raw, GitHubReleaseUpdater.applyMirrorPrefix(raw, "   "))

        val expected = "https://mirror.example.com/$raw"
        assertEquals(expected, GitHubReleaseUpdater.applyMirrorPrefix(raw, "https://mirror.example.com"))
        assertEquals(expected, GitHubReleaseUpdater.applyMirrorPrefix(raw, "https://mirror.example.com/"))
        assertEquals(expected, GitHubReleaseUpdater.applyMirrorPrefix(expected, "https://mirror.example.com/"))
    }

    @Test
    fun apkMagicByteValidationRejectsHtmlAndEmptyFiles() {
        val validApk = tempFolder.newFile("valid.apk")
        val payload = ByteArray(2048)
        payload[0] = 0x50 // 'P'
        payload[1] = 0x4B // 'K'
        payload[2] = 0x03
        payload[3] = 0x04
        validApk.writeBytes(payload)
        assertTrue("Valid ZIP/APK magic bytes must pass", ApkUpdateDownloader.isValidApkFile(validApk))

        val htmlErrorPage = tempFolder.newFile("error.apk")
        htmlErrorPage.writeText("<html><body>502 Bad Gateway" + " ".repeat(2000) + "</body></html>")
        assertFalse("HTML error page disguised as .apk must be rejected", ApkUpdateDownloader.isValidApkFile(htmlErrorPage))

        val tinyFile = tempFolder.newFile("tiny.apk")
        tinyFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        assertFalse("Truncated tiny file must be rejected", ApkUpdateDownloader.isValidApkFile(tinyFile))

        val missing = File(tempFolder.root, "does-not-exist.apk")
        assertFalse("Missing file must be rejected", ApkUpdateDownloader.isValidApkFile(missing))
    }

    @Test
    fun silentUpdateThrottleRespectsSixHourWindow() {
        val sixHours = UpdateThrottle.DEFAULT_SILENT_CHECK_INTERVAL_MS
        assertTrue("First run (last=0) should check", UpdateThrottle.shouldRunSilentCheck(0L, 1_000_000L))
        assertFalse(
            "Within 6h should be throttled",
            UpdateThrottle.shouldRunSilentCheck(1_000_000L, 1_000_000L + sixHours - 1_000L)
        )
        assertTrue(
            "At or past 6h should allow check",
            UpdateThrottle.shouldRunSilentCheck(1_000_000L, 1_000_000L + sixHours)
        )
    }

    @Test
    fun mockWebServerEndToEndCheckReturnsUpdateAvailableAndUpToDate() = runBlocking {
        val server = MockWebServer()
        val body = """
            {
              "tag_name": "v2.2.0",
              "html_url": "https://github.com/shaojiaqi/CueKey/releases/tag/v2.2.0",
              "body": "Release notes",
              "assets": [
                {
                  "name": "CueKey-v2.2.0.apk",
                  "size": 52400000,
                  "browser_download_url": "https://github.com/shaojiaqi/CueKey/releases/download/v2.2.0/CueKey-v2.2.0.apk"
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.start()
        try {
            val updater = GitHubReleaseUpdater(apiUrl = server.url("/repos/shaojiaqi/CueKey/releases/latest").toString())

            val r1 = updater.checkLatestRelease(currentVersion = "2.1.0", mirrorPrefix = "https://ghproxy.example/")
            assertTrue(r1 is UpdateCheckResult.UpdateAvailable)
            val avail = r1 as UpdateCheckResult.UpdateAvailable
            assertEquals("2.2.0", avail.release.versionName)
            assertTrue(avail.release.apkDownloadUrl.startsWith("https://ghproxy.example/https://github.com/"))

            val r2 = updater.checkLatestRelease(currentVersion = "2.2.0")
            assertTrue(r2 is UpdateCheckResult.UpToDate)
        } finally {
            server.shutdown()
        }
    }
}
