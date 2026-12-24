package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V223LanguageGuardAndRaceTest {

    // =========================================================================
    // 1. Strict ReplyLanguage.ZH Anti-Cantonese / Anti-Traditional Guard
    // =========================================================================

    @Test
    fun replyLanguageZh_promptInstructionAndDraftPromptsEnforceStrictSimplifiedMandarin() {
        val zhInstruction = ReplyLanguage.ZH.promptInstruction
        assertTrue(zhInstruction.contains("简体中文"))
        assertTrue(zhInstruction.contains("严禁"))
        assertTrue(zhInstruction.contains("粤语"))
        assertTrue(zhInstruction.contains("繁体字"))
        assertTrue(zhInstruction.contains("angle"))

        val pack = BuiltInScenarioPacks.friends
        val draftSys = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH,
            uiLanguage = AppLanguage.ZH_CN,
            requireBackTranslation = false
        )
        // Rule #1 must elevate target output language to highest priority
        assertTrue(draftSys.contains("1. 【最高优先级 · 目标输出语言硬约束】"))
        assertTrue(draftSys.contains("严禁混入任何粤语口语词"))

        val judge = JudgeResult(
            intent = "随口寒暄",
            confidence = 0.85f,
            subtext = "朋友调侃你用方言打字，想聊技术话题",
            risk = 2,
            riskReason = "别急着说教，先接住调侃",
            pacing = "轻松接话",
            recommendedTones = listOf("自然接话"),
            detectedOtherLanguage = "ZH_CN"
        )
        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = "[对方] 你不如整理一些可以解释基础概念的内容给我",
            persona = PersonaProfile.GENERIC,
            judge = judge,
            selectedTone = pack.tones.first(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(
            "buildDraftUserPrompt must explicitly inject 【目标输出语言】",
            draftUser.contains("【目标输出语言】简体中文")
        )
        assertTrue(draftUser.contains("严禁混入任何粤语口语词"))
    }

    @Test
    fun pipelineExecute_passesExplicitZhTargetLanguageIntoDraftUserPromptEvenWithZhHkJudge() = runTest {
        val capturedUserPrompts = mutableListOf<String>()
        val fakeGateway = object : LlmGateway {
            var callCount = 0
            override suspend fun chatCompletion(
                config: AiConfig,
                apiKey: String,
                systemPrompt: String,
                userPrompt: String,
                temperature: Double,
                maxTokens: Int,
                jsonMode: Boolean
            ): String {
                callCount++
                capturedUserPrompts.add(userPrompt)
                return if (callCount == 1) {
                    """
                    {
                      "intent": "随口寒暄",
                      "confidence": 0.88,
                      "detectedOtherLanguage": "ZH_HK",
                      "originalGistInUiLang": "",
                      "subtext": "朋友在聊语言习惯",
                      "risk": 2,
                      "riskReason": "轻松接住即可",
                      "pacing": "轻松接话",
                      "recommendedTones": ["自然接话"]
                    }
                    """.trimIndent()
                } else {
                    """
                    {
                      "candidates": [
                        {"text": "哈哈我其实也是靠翻译撑场面", "fitScore": 93, "angle": "轻松自嘲"}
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
            ): String = "[对方] 測試訊息"

            override suspend fun jevSystemOneJudge(
                config: AiConfig,
                jevApiKey: String,
                mode: AssistMode,
                contextText: String,
                persona: PersonaProfile
            ): String = ""

            override suspend fun testConnection(config: AiConfig, apiKey: String) =
                ConnectionTestResult(true, 10L, "OK")
        }

        val pipeline = JudgeDraftPipeline(fakeGateway, JudgeCache())
        val response = pipeline.executeFromScreenshot(
            base64Jpeg = "fakeBase64",
            persona = PersonaProfile.GENERIC,
            tones = BuiltInScenarioPacks.friends.tones,
            config = AiConfig(replyLanguage = ReplyLanguage.ZH, appLanguage = AppLanguage.ZH_CN),
            apiKey = "test-key",
            scenarioPack = BuiltInScenarioPacks.friends,
            forceRefreshJudge = true
        )

        assertEquals(2, capturedUserPrompts.size)
        val draftUserPrompt = capturedUserPrompts[1]
        assertTrue(draftUserPrompt.contains("【目标输出语言】简体中文"))
        assertTrue(draftUserPrompt.contains("严禁混入任何粤语口语词"))
        assertEquals("哈哈我其实也是靠翻译撑场面", response.candidates.first().text)
    }

    // =========================================================================
    // 2. Traditional Mandarin vs Cantonese Distinction & Redundant Gist Guard
    // =========================================================================

    @Test
    fun judgeSystemPrompt_explicitlyDistinguishesTraditionalMandarinFromCantonese() {
        val prompt = PromptBuilder.buildJudgeSystemPrompt(
            availableTones = BuiltInScenarioPacks.friends.tones,
            scenarioPack = BuiltInScenarioPacks.friends,
            uiLanguage = AppLanguage.ZH_CN
        )
        assertTrue(prompt.contains("繁体普通话 ≠ 粤语"))
        assertTrue(prompt.contains("必須归类为 ZH_CN") || prompt.contains("必须归类为 ZH_CN"))
        assertTrue(prompt.contains("係、唔係、佢、咁、咩"))
        assertTrue(prompt.contains("禁止做无意义的繁转简"))
    }

    @Test
    fun crossLingualResolver_normalizesTraditionalMandarinAndSuppressesRedundantGist() {
        // Traditional Mandarin labels normalize to ZH_CN, NOT ZH_HK
        assertEquals("ZH_CN", CrossLingualResolver.normalizeLanguageCode("ZH_TW"))
        assertEquals("ZH_CN", CrossLingualResolver.normalizeLanguageCode("zh-TW"))
        assertEquals("ZH_CN", CrossLingualResolver.normalizeLanguageCode("繁體中文"))
        assertEquals("ZH_CN", CrossLingualResolver.normalizeLanguageCode("國語"))
        assertEquals("ZH_HK", CrossLingualResolver.normalizeLanguageCode("ZH_HK"))
        assertEquals("ZH_HK", CrossLingualResolver.normalizeLanguageCode("粤语"))

        // Redundant "原意：" is suppressed when both detectedOtherLanguage and uiLanguage are Mandarin
        assertFalse(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "ZH_CN",
                originalGistInUiLang = "把繁体字转成简体的重复句子",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
        assertFalse(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "ZH_TW",
                originalGistInUiLang = "把繁体字转成简体的重复句子",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
        // Genuine cross-lingual gists (Cantonese -> ZH_CN, English -> ZH_CN) remain visible
        assertTrue(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "ZH_HK",
                originalGistInUiLang = "对方问你今晚什么时候到",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
        assertTrue(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "EN",
                originalGistInUiLang = "对方问这周有没有空喝咖啡",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
        assertFalse(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "EN",
                originalGistInUiLang = "",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
    }

    // =========================================================================
    // 3. Top-Bar Target Language Switch In-Flight Race Guard
    // =========================================================================

    @Test
    fun targetLanguageSwitchCoordinator_cancelsInFlightVlAndRestartsReusingInMemoryFrame() {
        val coordinator = TargetLanguageSwitchCoordinator()

        // Cloud VL screenshot task starts running
        val vlToken = coordinator.beginScreenshotRequest(forceCloudVl = true)
        assertTrue(coordinator.isCurrent(vlToken))

        // Before VL completes (lastContextText still empty), user taps top-bar btnTargetLang -> "中"
        val action = coordinator.onTargetLanguageSwitched(
            inResultPanel = true,
            hasLastContext = false,
            hasInMemoryScreenshot = true
        )

        // Old VL token is immediately invalidated so stale config snapshot cannot render later
        assertFalse(coordinator.isCurrent(vlToken))
        assertEquals(
            TargetLanguageSwitchAction.CancelAndRestartScreenshot(
                forceCloudVl = true,
                reuseInMemory = true
            ),
            action
        )

        // New VL task starts with fresh config
        val newToken = coordinator.beginScreenshotRequest(forceCloudVl = true)
        assertTrue(coordinator.isCurrent(newToken))
        assertFalse(coordinator.isCurrent(vlToken))

        // Finishing old token must NOT clear the active state of newToken
        coordinator.finishRequest(vlToken)
        assertTrue(coordinator.isCurrent(newToken))
    }

    @Test
    fun targetLanguageSwitchCoordinator_handlesVoicePolishAndCompletedResultRerunCleanly() {
        val coordinator = TargetLanguageSwitchCoordinator()

        // In-flight voice polish switch restarts voice polish with new language
        val vpToken = coordinator.beginVoicePolishRequest("告诉对方我明天下午有空")
        val vpAction = coordinator.onTargetLanguageSwitched(
            inResultPanel = true,
            hasLastContext = true,
            hasInMemoryScreenshot = false
        )
        assertFalse(coordinator.isCurrent(vpToken))
        assertEquals(
            TargetLanguageSwitchAction.CancelAndRestartVoicePolish("告诉对方我明天下午有空"),
            vpAction
        )

        // Completed Result panel (nothing in flight) triggers RerunLastContext
        val doneToken = coordinator.beginGeneralRequest()
        coordinator.finishRequest(doneToken)
        assertEquals(
            TargetLanguageSwitchAction.RerunLastContext,
            coordinator.onTargetLanguageSwitched(
                inResultPanel = true,
                hasLastContext = true,
                hasInMemoryScreenshot = false
            )
        )

        // Idle panel with nothing in flight is a clean NoOp
        assertEquals(
            TargetLanguageSwitchAction.NoOp,
            coordinator.onTargetLanguageSwitched(
                inResultPanel = false,
                hasLastContext = false,
                hasInMemoryScreenshot = false
            )
        )
    }
}
