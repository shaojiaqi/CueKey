package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class V200CrossLingualTest {

    @Test
    fun crossLingualResolver_resolvesTargetLanguageAndProtectsCommitPayload() {
        assertEquals("EN", CrossLingualResolver.normalizeLanguageCode("English"))
        assertEquals("ZH_HK", CrossLingualResolver.normalizeLanguageCode("Cantonese"))
        assertEquals("ZH_HK", CrossLingualResolver.normalizeLanguageCode("港式粤语"))
        assertEquals("ZH_CN", CrossLingualResolver.normalizeLanguageCode("zh-CN"))

        // AUTO follows detectedOtherLanguage
        assertEquals(
            ReplyLanguage.EN,
            CrossLingualResolver.resolveTargetReplyLanguage(ReplyLanguage.AUTO, "EN", AppLanguage.ZH_CN)
        )
        assertEquals(
            ReplyLanguage.ZH_HK,
            CrossLingualResolver.resolveTargetReplyLanguage(ReplyLanguage.AUTO, "ZH_HK", AppLanguage.ZH_CN)
        )
        // Explicit override wins over AUTO detection
        assertEquals(
            ReplyLanguage.ZH_HK,
            CrossLingualResolver.resolveTargetReplyLanguage(ReplyLanguage.ZH_HK, "EN", AppLanguage.ZH_CN)
        )

        // Back-translation required only when target != user UI language
        assertTrue(CrossLingualResolver.needsBackTranslation(ReplyLanguage.EN, AppLanguage.ZH_CN))
        assertTrue(CrossLingualResolver.needsBackTranslation(ReplyLanguage.ZH_HK, AppLanguage.ZH_CN))
        assertFalse(CrossLingualResolver.needsBackTranslation(ReplyLanguage.ZH, AppLanguage.ZH_CN))
        assertFalse(CrossLingualResolver.needsBackTranslation(ReplyLanguage.EN, AppLanguage.EN))

        // Commit payload NEVER leaks backTranslation into InputConnection
        val candidate = ReplyCandidate(
            text = "I'm in Hong Kong this week, back in Shenzhen over the weekend—coffee then?",
            fitScore = 95,
            angle = "温和约咖啡",
            backTranslation = "我这周在香港，周末回深圳，到时候约喝咖啡？"
        )
        val committed = CrossLingualResolver.commitPayloadFor(candidate)
        assertEquals(candidate.text, committed)
        assertFalse(committed.contains("香港"))
        assertFalse(committed.contains("深圳"))
    }

    @Test
    fun judgeParserAndCandidateSanitizer_parseCrossLingualFieldsCleanly() {
        val rawJudge = """
        {
          "intent": "认真分享",
          "confidence": 0.91,
          "detectedOtherLanguage": "EN",
          "originalGistInUiLang": "对方问你这周有没有空一起喝咖啡",
          "subtext": "主动发出轻松邀约，态度友好",
          "risk": 2,
          "riskReason": "别只回太忙，给个具体替代时间",
          "pacing": "顺势升温",
          "recommendedTones": ["温和推进", "自然接话"],
          "extractedFacts": ["想约这周喝咖啡"]
        }
        """.trimIndent()
        val judge = JudgeParser.parseTrackA(rawJudge)
        assertEquals("EN", judge.detectedOtherLanguage)
        assertEquals("对方问你这周有没有空一起喝咖啡", judge.originalGistInUiLang)

        val rawDraft = """
        {
          "candidates": [
            {
              "text": "I'm in HK this week, but I'll be back in Shenzhen this weekend—coffee on Saturday?",
              "fitScore": 95,
              "angle": "自然顺势约",
              "backTranslation": "我这周在香港，周末回深圳，周六喝杯咖啡？"
            }
          ]
        }
        """.trimIndent()
        val candidates = CandidateSanitizer.parseAndClean(rawDraft)
        assertEquals(1, candidates.size)
        assertTrue(candidates[0].text.contains("Shenzhen"))
        assertEquals("我这周在香港，周末回深圳，周六喝杯咖啡？", candidates[0].backTranslation)
        assertEquals(candidates[0].text, CrossLingualResolver.commitPayloadFor(candidates[0]))
    }

    @Test
    fun liveCrossLingualPipeline_englishChatToChineseGistAndMandarinVoicePolishedToEnglish() = runTest {
        val apiKey = System.getenv("SILICONFLOW_API_KEY").orEmpty()
        assumeTrue("Skipping live cross-lingual test unless SILICONFLOW_API_KEY is set", apiKey.isNotBlank())

        val pipeline = JudgeDraftPipeline(AiApiClient(), JudgeCache())
        val config = AiConfig(
            appLanguage = AppLanguage.ZH_CN,
            replyLanguage = ReplyLanguage.AUTO
        )
        val pack = BuiltInScenarioPacks.dating
        val persona = PersonaProfile.defaults()[1]
        val englishChat = "[对方] Hey! Long time no see, are you free to grab coffee sometime this week?"

        // 1. Partner sends English -> Chinese UI gets Chinese gist + English replies + Chinese backTranslation
        val judgeAndDraft = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = englishChat,
            persona = persona,
            tones = pack.tones,
            config = config,
            apiKey = apiKey,
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = pack,
            forceRefreshJudge = true
        )

        assertEquals("EN", judgeAndDraft.judge.detectedOtherLanguage)
        assertTrue(
            "Expected Chinese native gist in originalGistInUiLang, got: '${judgeAndDraft.judge.originalGistInUiLang}'",
            judgeAndDraft.judge.originalGistInUiLang.any { it in '\u4E00'..'\u9FFF' }
        )
        assertTrue(judgeAndDraft.candidates.isNotEmpty())
        val topReply = judgeAndDraft.candidates.first()
        assertTrue("Expected English reply text, got: ${topReply.text}", topReply.text.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertTrue(
            "Expected Chinese backTranslation for verification, got: '${topReply.backTranslation}'",
            topReply.backTranslation.any { it in '\u4E00'..'\u9FFF' }
        )

        // 2. Native Mandarin voice thought -> polished into idiomatic English + Chinese backTranslation
        val voicePolished = pipeline.executeVoicePolish(
            spokenNativeThought = "告诉她我这周在香港，周末回深圳可以约喝咖啡",
            chatContext = englishChat,
            existingJudge = judgeAndDraft.judge,
            persona = persona,
            tones = pack.tones,
            activeToneName = "温和推进",
            config = config,
            apiKey = apiKey,
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = pack
        )

        assertTrue(voicePolished.candidates.isNotEmpty())
        val polishedTop = voicePolished.candidates.first()
        val committed = CrossLingualResolver.commitPayloadFor(polishedTop)
        assertTrue("Expected polished English reply, got: $committed", committed.any { it in 'a'..'z' || it in 'A'..'Z' })
        assertFalse("Committed reply must NOT contain Chinese backTranslation: $committed", committed.any { it in '\u4E00'..'\u9FFF' })
        assertTrue(
            "Expected Chinese backTranslation, got: '${polishedTop.backTranslation}'",
            polishedTop.backTranslation.any { it in '\u4E00'..'\u9FFF' }
        )
    }
}
