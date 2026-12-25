package com.cuekey.keyboard.core

import com.cuekey.keyboard.media.ScreenshotFreshnessTier
import com.cuekey.keyboard.media.ScreenshotSelector
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.IntentCategory
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PacingAdvice
import com.cuekey.keyboard.model.PersonaProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering CueKey's anti-mixup auto-unbind, 3-tier stale screenshot guard,
 * and "可不回" (optional no-reply) restraint advisor.
 */
class AntiMixupStaleAndNoReplyGuardTest {

    // =========================================================================
    // 1. Contact Auto-Unbind Anti-Mixup & Fact Write Protection
    // =========================================================================

    @Test
    fun ocrContactBinding_unbindsToGenericWhenHeaderSwitchesToUnmatchedPerson() {
        val personas = PersonaProfile.defaults() // 默认朋友, 林晚（好感期）, 重要同事/客户
        val boundLinwan = personas[1]

        // Header clearly changed to an unmatched new Tinder contact "小雅"
        val resolution = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "小雅",
            currentPersona = boundLinwan,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.UNBIND_TO_GENERIC, resolution.action)
        assertEquals("小雅", resolution.detectedName)
        assertEquals(PersonaProfile.GENERIC, resolution.targetPersona)
        assertTrue(resolution.targetPersona.isGeneric)
        assertEquals(boundLinwan.name, resolution.previousPersonaName)
        assertFalse("Unmatched contact must forbid writing facts into old persona", resolution.allowFactMemoryWrite)

        // Single-char unmatched contact "K" also unbinds cleanly
        val singleCharUnbind = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "K",
            currentPersona = boundLinwan,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.UNBIND_TO_GENERIC, singleCharUnbind.action)
        assertEquals(PersonaProfile.GENERIC, singleCharUnbind.targetPersona)
        assertFalse(singleCharUnbind.allowFactMemoryWrite)
    }

    @Test
    fun ocrContactBinding_handlesKeepMatchedSwitchMatchedAlreadyGenericAndMissingHeader() {
        val personas = PersonaProfile.defaults()
        val defaultFriend = personas[0]
        val boundLinwan = personas[1]

        // Same contact -> KEEP_MATCHED
        val keep = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "林晚",
            currentPersona = boundLinwan,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.KEEP_MATCHED, keep.action)
        assertEquals(boundLinwan.id, keep.targetPersona.id)
        assertTrue(keep.allowFactMemoryWrite)

        // Different saved contact -> SWITCH_TO_MATCHED
        val switched = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "默认朋友",
            currentPersona = boundLinwan,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.SWITCH_TO_MATCHED, switched.action)
        assertEquals(defaultFriend.id, switched.targetPersona.id)
        assertTrue(switched.allowFactMemoryWrite)

        // Already GENERIC + unmatched contact -> KEEP_GENERIC_UNMATCHED
        val alreadyGeneric = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "Chloe",
            currentPersona = PersonaProfile.GENERIC,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.KEEP_GENERIC_UNMATCHED, alreadyGeneric.action)
        assertEquals(PersonaProfile.GENERIC, alreadyGeneric.targetPersona)
        assertFalse(alreadyGeneric.allowFactMemoryWrite)

        // No detectable header -> preserve current persona
        val noHeader = ContactPersonaMatcher.resolveOcrContactBinding(
            detectedContactName = "   ",
            currentPersona = boundLinwan,
            personas = personas
        )
        assertEquals(OcrContactBindingAction.NO_CONTACT_DETECTED, noHeader.action)
        assertEquals(boundLinwan.id, noHeader.targetPersona.id)
        assertNull(noHeader.detectedName)
        assertTrue(noHeader.allowFactMemoryWrite)
    }

    @Test
    fun canWriteFactsToPersona_blocksGenericAndMismatchedContactWrites() {
        val boundLinwan = PersonaProfile.defaults()[1]

        assertFalse(ContactPersonaMatcher.canWriteFactsToPersona(PersonaProfile.GENERIC, null))
        assertFalse(ContactPersonaMatcher.canWriteFactsToPersona(PersonaProfile.GENERIC, "小雅"))
        // Defense in depth: even if activePersona were somehow still 林晚, mismatched header blocks fact writes
        assertFalse(ContactPersonaMatcher.canWriteFactsToPersona(boundLinwan, "小雅"))
        assertFalse(ContactPersonaMatcher.canWriteFactsToPersona(boundLinwan, "Chloe"))
        // Matching header or non-screenshot (null header) is permitted
        assertTrue(ContactPersonaMatcher.canWriteFactsToPersona(boundLinwan, "林晚"))
        assertTrue(ContactPersonaMatcher.canWriteFactsToPersona(boundLinwan, "林晚（好感期）"))
        assertTrue(ContactPersonaMatcher.canWriteFactsToPersona(boundLinwan, null))
    }

    @Test
    fun crossTalkSessionGuard_resetsOnUnbindFromPersonaAndBetweenDistinctUnmatchedContacts() {
        val guard = CrossTalkSessionGuard()
        guard.syncInitialPersona("crush_linwan")

        // Bound -> unmatched "小雅" triggers OCR_UNBOUND_TO_GENERIC
        assertEquals(
            CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC,
            guard.onOcrUnmatchedContactObserved("小雅")
        )
        assertEquals(PersonaProfile.GENERIC_ID, guard.lastPersonaId)

        // Reading another screenshot of the same unmatched "小雅" does not reset
        assertEquals(
            CrossTalkResetReason.NONE,
            guard.onOcrUnmatchedContactObserved("小雅")
        )

        // Switching to a different unmatched stranger "陈默" while still in GENERIC triggers reset
        assertEquals(
            CrossTalkResetReason.OCR_UNBOUND_TO_GENERIC,
            guard.onOcrUnmatchedContactObserved("陈默")
        )

        // Switching from GENERIC back to a saved persona triggers OCR_AUTO_SWITCHED_PERSONA
        assertEquals(
            CrossTalkResetReason.OCR_AUTO_SWITCHED_PERSONA,
            guard.onPersonaActivated("crush_linwan", fromOcrAutoSwitch = true)
        )
    }

    // =========================================================================
    // 2. 3-Tier Stale Screenshot Thresholds & Default Block
    // =========================================================================

    @Test
    fun screenshotFreshness_tier1FreshUpTo3MinutesProducesZeroWarnings() {
        val nowMs = 1_766_600_000_000L
        val freshAgesMs = listOf(0L, 1_000L, 45_000L, 60_000L, 90_000L, 179_000L, 180_000L)

        for (ageMs in freshAgesMs) {
            val assessment = ScreenshotSelector.assessFreshness(nowMs - ageMs, nowMs)
            assertEquals("Expected FRESH for age=${ageMs}ms", ScreenshotFreshnessTier.FRESH, assessment.tier)
            assertFalse(assessment.shouldBlockByDefault)
            assertNull(assessment.mildNotice)
            assertNull(assessment.blockTitle)
            assertNull(assessment.blockBody)
            assertFalse(ScreenshotSelector.isStaleScreenshot(nowMs - ageMs, nowMs))
            assertNull(ScreenshotSelector.buildStaleScreenshotWarning(nowMs - ageMs, nowMs))
        }

        // Missing timestamp (0L) defaults safely to FRESH
        val zeroTs = ScreenshotSelector.assessFreshness(0L, nowMs)
        assertEquals(ScreenshotFreshnessTier.FRESH, zeroTs.tier)
        assertFalse(zeroTs.shouldBlockByDefault)
    }

    @Test
    fun screenshotFreshness_tier2MildWarningBetween3And15MinutesAllowsContinueWithoutBlock() {
        val nowMs = 1_766_600_000_000L
        val mildAgesMs = listOf(
            3 * 60_000L + 1_000L,
            6 * 60_000L,
            10 * 60_000L,
            15 * 60_000L
        )

        for (ageMs in mildAgesMs) {
            val assessment = ScreenshotSelector.assessFreshness(nowMs - ageMs, nowMs)
            assertEquals("Expected MILD_WARNING for age=${ageMs}ms", ScreenshotFreshnessTier.MILD_WARNING, assessment.tier)
            assertFalse("Mild tier must allow continuing", assessment.shouldBlockByDefault)
            assertNotNull(assessment.mildNotice)
            assertNull(assessment.blockTitle)
            assertNull(assessment.blockBody)
            assertTrue(ScreenshotSelector.isStaleScreenshot(nowMs - ageMs, nowMs))
        }
    }

    @Test
    fun screenshotFreshness_tier3BlockedOver15MinutesBlocksByDefaultWithConfirmationCopy() {
        val nowMs = 1_766_600_000_000L
        val justOver15Min = ScreenshotSelector.assessFreshness(nowMs - (15 * 60_000L + 1_000L), nowMs)
        assertEquals(ScreenshotFreshnessTier.BLOCKED_STALE, justOver15Min.tier)
        assertTrue(justOver15Min.shouldBlockByDefault)
        assertNull(justOver15Min.mildNotice)
        assertNotNull(justOver15Min.blockTitle)
        assertNotNull(justOver15Min.blockBody)
        assertTrue(justOver15Min.blockBody!!.contains("仍要读取旧图"))

        // Real Pixel 8 test scenario: 38-hour-old screenshot
        val thirtyEightHoursOld = ScreenshotSelector.assessFreshness(nowMs - 38 * 3_600_000L, nowMs)
        assertEquals(ScreenshotFreshnessTier.BLOCKED_STALE, thirtyEightHoursOld.tier)
        assertTrue(thirtyEightHoursOld.shouldBlockByDefault)
        assertTrue(thirtyEightHoursOld.blockTitle!!.contains("38 小时"))
        assertEquals("38小时前截图", thirtyEightHoursOld.ageShortLabel)
    }

    // =========================================================================
    // 3. "可不回" (Optional No-Reply) Restraint Advisor
    // =========================================================================

    @Test
    fun noReplyAdvisor_triggersForCasualPolitenessCoolDownAndNaturalClosingUtterances() {
        val judge = sampleJudge(
            intent = IntentCategory.CASUAL_POLITENESS.label,
            pacing = PacingAdvice.COOL_DOWN.label
        )
        val closingMessages = listOf(
            "哈哈好的哦",
            "好的",
            "嗯嗯",
            "早点睡",
            "嗯嗯 早点休息呀~",
            "好的，晚安！",
            "哈哈好哒 拜拜",
            "谢谢啦",
            "好滴 没问题",
            "Sounds good!",
            "Good night"
        )

        for (msg in closingMessages) {
            val transcript = "聊天对象：小雅\n[时间: 23:10]\n[我] 那你先早点休息\n[对方] $msg"
            val hint = NoReplyAdvisor.evaluate(judge, transcript, AssistMode.SCREENSHOT_REPLY)
            assertEquals("Expected no-reply hint for '$msg'", NoReplyAdvisor.NO_REPLY_HINT_TEXT, hint)
        }

        // Also triggers on CLIPBOARD_REPLY with single copied message or Friends pack wording
        val friendsJudge = sampleJudge(intent = "随口寒暄", pacing = "适度留白")
        assertEquals(
            NoReplyAdvisor.NO_REPLY_HINT_TEXT,
            NoReplyAdvisor.evaluate(friendsJudge, "[消息1] 哈哈好的哦", AssistMode.CLIPBOARD_REPLY)
        )
    }

    @Test
    fun noReplyAdvisor_doesNotTriggerWhenIntentPacingSpeakerModeOrOpenQuestionDoesNotMatch() {
        val casualCoolJudge = sampleJudge(
            intent = IntentCategory.CASUAL_POLITENESS.label,
            pacing = PacingAdvice.COOL_DOWN.label
        )

        // Question or open-ball continuation -> MUST NOT suggest no-reply
        val nonClosingMessages = listOf(
            "哈哈好的哦，你明天有空吗？",
            "好的 你几点下班",
            "嗯嗯 你呢",
            "早点睡，明天周末去哪玩",
            "好的，那你明天把方案发我一下",
            "哈哈好的，我刚刚其实还想到一个挺有意思的展想下周一起去看看"
        )
        for (msg in nonClosingMessages) {
            val transcript = "[我] 先这样啦\n[对方] $msg"
            assertNull(
                "Must not trigger for open/substantive message '$msg'",
                NoReplyAdvisor.evaluate(casualCoolJudge, transcript, AssistMode.SCREENSHOT_REPLY)
            )
        }

        // Last message is from [我] -> MUST NOT trigger even if earlier [对方] message was closing
        val trailingSelfTranscript = "[对方] 哈哈好的哦\n[我] 你周末有什么计划"
        assertNull(
            NoReplyAdvisor.evaluate(casualCoolJudge, trailingSelfTranscript, AssistMode.SCREENSHOT_REPLY)
        )

        // Wrong intent (认真分享) or wrong pacing (顺势升温 / 平缓接话) -> MUST NOT trigger
        val seriousJudge = sampleJudge(
            intent = IntentCategory.SERIOUS_SHARING.label,
            pacing = PacingAdvice.COOL_DOWN.label
        )
        assertNull(NoReplyAdvisor.evaluate(seriousJudge, "[对方] 好的", AssistMode.SCREENSHOT_REPLY))

        val steadyJudge = sampleJudge(
            intent = IntentCategory.CASUAL_POLITENESS.label,
            pacing = PacingAdvice.STEADY.label
        )
        assertNull(NoReplyAdvisor.evaluate(steadyJudge, "[对方] 好的", AssistMode.SCREENSHOT_REPLY))

        // Non-incoming modes (DRAFT_CHECK / KEYWORD_EXPAND / ICEBREAKER) -> MUST NOT trigger
        assertNull(NoReplyAdvisor.evaluate(casualCoolJudge, "好的", AssistMode.DRAFT_CHECK))
        assertNull(NoReplyAdvisor.evaluate(casualCoolJudge, "好的", AssistMode.KEYWORD_EXPAND))
        assertNull(NoReplyAdvisor.evaluate(casualCoolJudge, "好的", AssistMode.ICEBREAKER))
    }

    @Test
    fun pipeline_enrichesJudgeWithNoReplyHintWhilePreservingAllCandidateReplies() = runTest {
        val fakeGateway = object : LlmGateway {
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
                    """
                    {
                      "intent": "随口客套",
                      "confidence": 0.86,
                      "subtext": "礼貌收尾，当前无需过度延续",
                      "risk": 2,
                      "riskReason": "别硬找话题显得用力过猛",
                      "pacing": "适度留白降温",
                      "recommendedTones": ["留白拉扯", "礼貌收尾"]
                    }
                    """.trimIndent()
                } else {
                    """
                    {
                      "candidates": [
                        {"text": "嗯嗯 早点休息", "fitScore": 92, "angle": "轻收尾"},
                        {"text": "晚安啦", "fitScore": 88, "angle": "自然退场"}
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
            ): String = ""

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
        var streamedJudgeHint: String? = null
        val response = pipeline.execute(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = "聊天对象：小雅\n[我] 明天还要早起，先睡啦\n[对方] 哈哈好的哦",
            persona = PersonaProfile.GENERIC,
            tones = BuiltInScenarioPacks.dating.tones,
            config = AiConfig(),
            apiKey = "dummy",
            scenarioPack = BuiltInScenarioPacks.dating,
            onJudgeReady = { judge -> streamedJudgeHint = judge.optionalNoReplyHint }
        )

        assertEquals(NoReplyAdvisor.NO_REPLY_HINT_TEXT, streamedJudgeHint)
        assertEquals(NoReplyAdvisor.NO_REPLY_HINT_TEXT, response.judge.optionalNoReplyHint)
        assertEquals(2, response.candidates.size)
        assertEquals("嗯嗯 早点休息", response.candidates[0].text)
    }

    private fun sampleJudge(intent: String, pacing: String): JudgeResult {
        return JudgeResult(
            intent = intent,
            confidence = 0.85f,
            subtext = "自然收尾",
            risk = 2,
            riskReason = "别强行尬聊",
            pacing = pacing,
            recommendedTones = listOf("留白拉扯"),
            riskLabel = "翻车风险"
        )
    }
}
