package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeTrack
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ToneStyle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class JudgeCacheAndPipelineTest {

    private class FakeGateway(
        var failJev: Boolean = false
    ) : LlmGateway {
        var judgeCallCount = 0
        var draftCallCount = 0
        var visionCallCount = 0
        var jevCallCount = 0
        val callOrder = mutableListOf<String>()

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
                judgeCallCount++
                callOrder.add("judge_track_a")
                """
                {
                  "intent": "隐性试探或不满",
                  "confidence": 0.88,
                  "subtext": "表面说算了，其实想看你是否主动约她",
                  "risk": 6,
                  "riskReason": "别顺着说那以后再约",
                  "pacing": "平缓接话",
                  "recommendedTones": ["情绪承接", "温和推进"]
                }
                """.trimIndent()
            } else {
                draftCallCount++
                callOrder.add("draft")
                """
                {
                  "candidates": [
                    {"text": "这几天确实忙得有点晕，不过看展我有空的，周末哪天方便", "fitScore": 95, "angle": "接住邀约"},
                    {"text": "别算了呀，我也挺想去那家展的，周六下午怎么样", "fitScore": 90, "angle": "温和推进"}
                  ]
                }
                """.trimIndent()
            }
        }

        override suspend fun visionCompletion(
            config: AiConfig,
            apiKey: String,
            prompt: String,
            base64Jpeg: String,
            maxTokens: Int
        ): String {
            visionCallCount++
            callOrder.add("vision")
            return "对方: 刚刚忙完加班好累\n我: 辛苦了先休息\n对方: 算了，你最近好像也挺忙的"
        }

        override suspend fun jevSystemOneJudge(
            config: AiConfig,
            jevApiKey: String,
            mode: AssistMode,
            contextText: String,
            persona: PersonaProfile
        ): String {
            jevCallCount++
            callOrder.add("judge_track_b_jev")
            if (failJev) throw IOException("Jev endpoint timeout")
            return """
                {
                  "probs": {"求情绪安抚": 0.84, "认真分享": 0.16},
                  "risk": 5,
                  "subtext": "刚加班完想得到回应",
                  "risk_reason": "别敷衍讲道理",
                  "pacing": "平缓接话",
                  "recommended_tones": ["情绪承接"]
                }
            """.trimIndent()
        }

        override suspend fun testConnection(config: AiConfig, apiKey: String) =
            ConnectionTestResult(true, 100, "OK")
    }

    @Test
    fun judgeCache_hitsWithinTtlAndExpiresAfterTtl() {
        var now = 1_000_000L
        val cache = JudgeCache(ttlMs = 5 * 60 * 1000L, nowProvider = { now })
        val key = cache.buildKey(AssistMode.CLIPBOARD_REPLY, "今天好累", "p1", "trackA")
        val judge = JudgeParser.parseTrackA(
            """{"intent":"求情绪安抚","confidence":0.9,"subtext":"累","risk":4,"riskReason":"别说教","pacing":"平缓接话","recommendedTones":["情绪承接"]}"""
        )

        cache.put(key, judge)
        val hit = cache.get(key)
        assertTrue(hit != null && hit.fromCache)

        now += 5 * 60 * 1000L + 1L
        assertNull(cache.get(key))
    }

    @Test
    fun pipeline_runsJudgeFirst_andReusesCacheOnRefreshBatch() = runTest {
        var now = 10_000L
        val gateway = FakeGateway()
        val pipeline = JudgeDraftPipeline(gateway, JudgeCache(nowProvider = { now }))
        val persona = PersonaProfile.defaults()[1]
        val tones = ToneStyle.defaults()
        val config = AiConfig()

        val first = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：算了，你最近好像也挺忙的",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = "dummy-test-token"
        )

        assertFalse(first.judge.fromCache)
        assertEquals(listOf("judge_track_a", "draft"), gateway.callOrder)
        assertEquals("情绪承接", first.activeTone)
        assertEquals(2, first.candidates.size)

        // Refresh batch within 5 min TTL -> must reuse judge cache!
        now += 60_000L
        val refreshed = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：算了，你最近好像也挺忙的",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = "dummy-test-token",
            preferredToneName = "温和推进",
            avoidReplies = first.candidates.map { it.text }
        )

        assertTrue(refreshed.judge.fromCache)
        assertEquals(1, gateway.judgeCallCount)
        assertEquals(2, gateway.draftCallCount)
        assertEquals("温和推进", refreshed.activeTone)
    }

    @Test
    fun pipeline_trackBJev_usedWhenEnabled_andFallsBackToTrackAOnFailure() = runTest {
        val persona = PersonaProfile.defaults()[0]
        val tones = ToneStyle.defaults()
        val jevConfig = AiConfig(
            enableJevTrackB = true,
            jevBaseUrl = "https://jev.example.com",
            jevModel = "systemone"
        )

        // Happy path Track B
        val okGateway = FakeGateway(failJev = false)
        val okPipeline = JudgeDraftPipeline(okGateway, JudgeCache())
        val okRes = okPipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "加班好累",
            persona = persona,
            tones = tones,
            config = jevConfig,
            apiKey = "dummy-main",
            jevApiKey = "dummy-jev"
        )
        assertEquals(JudgeTrack.TRACK_B_JEV.label, okRes.judge.track)
        assertEquals(1, okGateway.jevCallCount)
        assertEquals(0, okGateway.judgeCallCount)

        // Failure path Track B -> must fallback to Track A Judge (never blind draft)
        val failGateway = FakeGateway(failJev = true)
        val failPipeline = JudgeDraftPipeline(failGateway, JudgeCache())
        val fallbackRes = failPipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "加班好累",
            persona = persona,
            tones = tones,
            config = jevConfig,
            apiKey = "dummy-main",
            jevApiKey = "dummy-jev"
        )
        assertEquals(JudgeTrack.TRACK_A_LLM.label, fallbackRes.judge.track)
        assertEquals(listOf("judge_track_b_jev", "judge_track_a", "draft"), failGateway.callOrder)
    }

    @Test
    fun pipeline_screenshotRunsVisionThenJudgeThenDraft() = runTest {
        val gateway = FakeGateway()
        val pipeline = JudgeDraftPipeline(gateway, JudgeCache())

        val res = pipeline.executeFromScreenshot(
            base64Jpeg = "ZmFrZQ==",
            persona = PersonaProfile.defaults()[1],
            tones = ToneStyle.defaults(),
            config = AiConfig(),
            apiKey = "dummy-key"
        )

        assertEquals(AssistMode.SCREENSHOT_REPLY, res.mode)
        assertEquals(listOf("vision", "judge_track_a", "draft"), gateway.callOrder)
        assertTrue(res.visionTranscript?.contains("加班") == true)
    }
}
