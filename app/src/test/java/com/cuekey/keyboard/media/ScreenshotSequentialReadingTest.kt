package com.cuekey.keyboard.media

import com.cuekey.keyboard.core.ConnectionTestResult
import com.cuekey.keyboard.core.JudgeCache
import com.cuekey.keyboard.core.JudgeDraftPipeline
import com.cuekey.keyboard.core.LlmGateway
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotSequentialReadingTest {

    @Test
    fun selectWithPendingRetry_readsSecondNewScreenshotAfterPendingFlush() {
        val firstShot = MediaImageRecord(
            id = 101L,
            displayName = "Screenshot_20261223-095000.png",
            bucketName = "Screenshots",
            relativePath = "Pictures/Screenshots/",
            dateAddedSec = 1000L,
            dateModifiedSec = 1000L,
            sizeBytes = 180_000L,
            isPending = false
        )
        val secondShotPending = MediaImageRecord(
            id = 102L,
            displayName = "Screenshot_20261223-095010.png",
            bucketName = "Screenshots",
            relativePath = "Pictures/Screenshots/",
            dateAddedSec = 1010L,
            dateModifiedSec = 1010L,
            sizeBytes = 0L,
            isPending = true
        )
        val secondShotReady = secondShotPending.copy(sizeBytes = 210_000L, isPending = false)

        // First read picks shot #1
        val pick1 = ScreenshotSelector.selectWithPendingRetry(
            previousScreenshotKey = null,
            sleepFn = {}
        ) { listOf(firstShot) }
        assertNotNull(pick1)
        assertEquals(101L, pick1!!.id)

        // Second read happens while shot #2 is initially IS_PENDING=1 (attempts 1-2), then finishes on attempt 3
        var queryCount = 0
        val pick2 = ScreenshotSelector.selectWithPendingRetry(
            previousScreenshotKey = pick1.uniqueKey,
            maxAttempts = 5,
            sleepFn = {}
        ) {
            queryCount++
            if (queryCount < 3) {
                listOf(secondShotPending, firstShot)
            } else {
                listOf(secondShotReady, firstShot)
            }
        }
        assertNotNull(pick2)
        assertEquals(102L, pick2!!.id)
        assertNotEquals(pick1.uniqueKey, pick2.uniqueKey)
        assertEquals(3, queryCount)
    }

    @Test
    fun selectLatestCompleted_recognizesChineseRomScreenshotFoldersAndTieBreaksById() {
        val olderEnglishShot = MediaImageRecord(
            id = 201L,
            displayName = "Screenshot_old.png",
            bucketName = "Screenshots",
            relativePath = "Pictures/Screenshots/",
            dateAddedSec = 2000L,
            dateModifiedSec = 2000L,
            sizeBytes = 150_000L
        )
        val newerChineseRomShot = MediaImageRecord(
            id = 202L,
            displayName = "IMG_20261223_095100.png",
            bucketName = "屏幕截图",
            relativePath = "DCIM/Screenshots/",
            dateAddedSec = 2005L,
            dateModifiedSec = 2005L,
            sizeBytes = 190_000L
        )
        val sameSecondHigherIdShot = MediaImageRecord(
            id = 203L,
            displayName = "IMG_20261223_095100_2.png",
            bucketName = "屏幕截图",
            relativePath = "DCIM/Screenshots/",
            dateAddedSec = 2005L,
            dateModifiedSec = 2005L,
            sizeBytes = 195_000L
        )

        val selected = ScreenshotSelector.selectLatestCompleted(
            listOf(olderEnglishShot, newerChineseRomShot, sameSecondHigherIdShot)
        )
        assertNotNull(selected)
        assertEquals(203L, selected!!.id)
    }

    @Test
    fun pipeline_consecutiveTwoDifferentScreenshotsTriggerDistinctVisionJudgeAndDraft() = runTest {
        val seenImages = mutableListOf<String>()
        var judgeCalls = 0
        var draftCalls = 0

        val fakeGateway = object : LlmGateway {
            override suspend fun visionCompletion(
                config: AiConfig,
                apiKey: String,
                prompt: String,
                base64Jpeg: String,
                maxTokens: Int
            ): String {
                seenImages.add(base64Jpeg)
                return if (base64Jpeg == "IMG_ONE_BASE64") {
                    "对方: 今晚一起吃火锅吗？"
                } else {
                    "对方: 明天下午三点会议室对齐方案"
                }
            }

            override suspend fun chatCompletion(
                config: AiConfig,
                apiKey: String,
                systemPrompt: String,
                userPrompt: String,
                temperature: Double,
                maxTokens: Int,
                jsonMode: Boolean
            ): String {
                return if (systemPrompt.contains("局势研判专家")) {
                    judgeCalls++
                    if (userPrompt.contains("火锅")) {
                        """{"intent":"认真分享","confidence":0.9,"subtext":"想约晚饭","risk":2,"riskReason":"别敷衍","pacing":"顺势升温","recommendedTones":["自然接话"]}"""
                    } else {
                        """{"intent":"认真分享","confidence":0.88,"subtext":"确认会议时间","risk":3,"riskReason":"别含糊","pacing":"平缓接话","recommendedTones":["自然接话"]}"""
                    }
                } else {
                    draftCalls++
                    if (userPrompt.contains("火锅")) {
                        """{"candidates":[{"text":"可以呀，你想吃哪家火锅？","fitScore":94,"angle":"接住约饭"}]}"""
                    } else {
                        """{"candidates":[{"text":"收到，明天下午三点准时到会议室。","fitScore":95,"angle":"明确确认"}]}"""
                    }
                }
            }

            override suspend fun jevSystemOneJudge(
                config: AiConfig,
                jevApiKey: String,
                mode: AssistMode,
                contextText: String,
                persona: PersonaProfile
            ): String = ""

            override suspend fun testConnection(config: AiConfig, apiKey: String) =
                ConnectionTestResult(true, 10, "OK")
        }

        val pipeline = JudgeDraftPipeline(fakeGateway, JudgeCache())
        val pack = BuiltInScenarioPacks.dating
        val persona = PersonaProfile.defaults()[1]
        val config = AiConfig()

        val first = pipeline.executeFromScreenshot(
            base64Jpeg = "IMG_ONE_BASE64",
            persona = persona,
            tones = pack.tones,
            config = config,
            apiKey = "dummy",
            scenarioPack = pack,
            forceRefreshJudge = true
        )
        val second = pipeline.executeFromScreenshot(
            base64Jpeg = "IMG_TWO_BASE64",
            persona = persona,
            tones = pack.tones,
            config = config,
            apiKey = "dummy",
            scenarioPack = pack,
            forceRefreshJudge = true
        )

        assertEquals(listOf("IMG_ONE_BASE64", "IMG_TWO_BASE64"), seenImages)
        assertEquals(2, judgeCalls)
        assertEquals(2, draftCalls)
        assertTrue(first.candidates.first().text.contains("火锅"))
        assertTrue(second.candidates.first().text.contains("会议室"))
    }

    @Test
    fun selectLatestCompleted_sortsUnorderedChineseRomRecordsByUnifiedMillisecondTimestamp() {
        // Simulate a Chinese ROM returning records out of order where DATE_TAKEN (ms) is the freshest field
        val oldWeChatShot = MediaImageRecord(
            id = 500L,
            displayName = "Screenshot_old_wechat.png",
            bucketName = "截屏",
            relativePath = "Pictures/Screenshots/",
            dateAddedSec = 1_766_528_000L,
            dateModifiedSec = 1_766_528_000L,
            dateTakenMs = 1_766_528_000_000L,
            sizeBytes = 250_000L
        )
        val newestTelegramShot = MediaImageRecord(
            id = 501L,
            displayName = "Screenshot_new_telegram.png",
            bucketName = "截屏",
            relativePath = "DCIM/Screenshots/",
            dateAddedSec = 1_766_528_000L, // same/stale DATE_ADDED on buggy ROM
            dateModifiedSec = 1_766_528_000L,
            dateTakenMs = 1_766_528_480_000L, // 8 minutes newer in DATE_TAKEN (ms)
            sizeBytes = 230_000L
        )

        // Deliberately pass old record FIRST to verify Kotlin-side sorting doesn't depend on cursor order
        val selected = ScreenshotSelector.selectLatestCompleted(listOf(oldWeChatShot, newestTelegramShot))
        assertNotNull(selected)
        assertEquals(501L, selected!!.id)
        assertEquals("Screenshot_new_telegram.png", selected.displayName)
    }

    @Test
    fun screenshotAgeAndStaleWarning_enforcesThreeTierFreshnessPolicy() {
        val nowMs = 1_766_528_500_000L
        val fiveSecAgo = nowMs - 5_000L
        val twoMinAgo = nowMs - 2 * 60_000L
        val eightMinAgo = nowMs - 8 * 60_000L
        val thirtyEightHoursAgo = nowMs - 38 * 3_600_000L

        assertEquals("5秒前截图", ScreenshotSelector.formatScreenshotAgeShort(fiveSecAgo, nowMs))
        assertEquals(null, ScreenshotSelector.buildStaleScreenshotWarning(fiveSecAgo, nowMs))
        assertEquals(ScreenshotFreshnessTier.FRESH, ScreenshotSelector.assessFreshness(twoMinAgo, nowMs).tier)
        assertEquals(null, ScreenshotSelector.buildStaleScreenshotWarning(twoMinAgo, nowMs))

        assertEquals("8分钟前截图", ScreenshotSelector.formatScreenshotAgeShort(eightMinAgo, nowMs))
        val mild = ScreenshotSelector.assessFreshness(eightMinAgo, nowMs)
        assertEquals(ScreenshotFreshnessTier.MILD_WARNING, mild.tier)
        assertTrue(mild.mildNotice!!.contains("8 分钟"))
        assertTrue(!mild.shouldBlockByDefault)

        val blocked = ScreenshotSelector.assessFreshness(thirtyEightHoursAgo, nowMs)
        assertEquals(ScreenshotFreshnessTier.BLOCKED_STALE, blocked.tier)
        assertTrue(blocked.shouldBlockByDefault)
        assertTrue(blocked.blockTitle!!.contains("38 小时"))
        assertTrue(blocked.blockBody!!.contains("仍要读取旧图"))
    }
}
