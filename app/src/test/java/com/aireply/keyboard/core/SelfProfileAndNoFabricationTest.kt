package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.SelfProfile
import com.aireply.keyboard.model.ToneStyle
import com.aireply.keyboard.storage.SecurePrefsRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfProfileAndNoFabricationTest {

    @Test
    fun selfProfile_serializationRoundTripAndFallbackDefaults() {
        val original = SelfProfile(
            facts = "常驻杭州，平时喜欢摄影和手冲咖啡",
            styleAndTaboos = "不用咱俩、亲、哈喽；偏好自然短句",
            strictNoFabrication = true
        )
        val encoded = SecurePrefsRepository.encodeSelfProfile(original)
        val decoded = SecurePrefsRepository.decodeSelfProfile(encoded)
        assertEquals(original, decoded)

        // Blank / null / malformed JSON falls back safely to defaults (strictNoFabrication = true)
        val fromNull = SecurePrefsRepository.decodeSelfProfile(null)
        assertEquals("", fromNull.facts)
        assertEquals("", fromNull.styleAndTaboos)
        assertTrue(fromNull.strictNoFabrication)

        val fromCorrupt = SecurePrefsRepository.decodeSelfProfile("{broken json")
        assertEquals(SelfProfile(), fromCorrupt)
    }

    @Test
    fun promptBuilder_injectsSelfProfileNoFabricationAndTaboosAcrossAllModes() {
        val selfProfile = SelfProfile(
            facts = "常驻杭州，平时喜欢拍照和咖啡",
            styleAndTaboos = "禁用「咱俩」「宝子」；偏好克制短句",
            strictNoFabrication = true
        )
        val persona = PersonaProfile.defaults()[1]
        val tones = ToneStyle.defaults()
        val judge = JudgeResult(
            intent = "认真分享",
            confidence = 0.85f,
            subtext = "对方想了解你的日常生活",
            risk = 2,
            riskReason = "别显得敷衍",
            pacing = "顺势升温",
            recommendedTones = listOf("自然接话")
        )

        val draftSys = PromptBuilder.buildDraftSystemPrompt(selfProfile)
        assertTrue(draftSys.contains("防捏造硬约束"))
        assertTrue(draftSys.contains("严禁编造"))
        assertTrue(draftSys.contains("用户表达习惯与禁用词"))

        for (mode in AssistMode.entries) {
            val judgeUser = PromptBuilder.buildJudgeUserPrompt(
                mode = mode,
                contextText = "你周末一般干嘛呀？养宠物吗？",
                persona = persona,
                selfProfile = selfProfile
            )
            assertTrue("Judge prompt missing self profile for $mode", judgeUser.contains("【全局我的档案（个人事实记忆）】"))
            assertTrue("Judge prompt missing target persona for $mode", judgeUser.contains("【当前对象档案】"))
            assertTrue("Judge prompt missing facts for $mode", judgeUser.contains("常驻杭州，平时喜欢拍照和咖啡"))
            assertTrue("Judge prompt missing taboos for $mode", judgeUser.contains("禁用「咱俩」「宝子」"))
            assertTrue("Judge prompt missing guard for $mode", judgeUser.contains("防捏造硬约束：已开启"))

            val draftUser = PromptBuilder.buildDraftUserPrompt(
                mode = mode,
                contextText = "你周末一般干嘛呀？养宠物吗？",
                persona = persona,
                judge = judge,
                selectedTone = tones[0],
                selfProfile = selfProfile
            )
            assertTrue("Draft prompt missing self profile for $mode", draftUser.contains("【全局我的档案（个人事实记忆）】"))
            assertTrue("Draft prompt missing target persona for $mode", draftUser.contains("【当前对象档案】"))
            assertTrue("Draft prompt missing facts for $mode", draftUser.contains("常驻杭州"))
            assertTrue("Draft prompt missing taboos for $mode", draftUser.contains("禁用「咱俩」「宝子」"))
            assertTrue("Draft prompt missing guard for $mode", draftUser.contains("严禁编造任何未写明的经历"))
        }
    }

    @Test
    fun promptBuilder_handlesEmptySelfProfileAndDisabledStrictMode() {
        val emptyStrict = SelfProfile(facts = "", styleAndTaboos = "", strictNoFabrication = true)
        val draftSysStrict = PromptBuilder.buildDraftSystemPrompt(emptyStrict)
        assertTrue(draftSysStrict.contains("防捏造硬约束"))
        assertFalse(draftSysStrict.contains("用户表达习惯与禁用词"))

        val draftUserStrict = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.ICEBREAKER,
            contextText = "自然破冰",
            persona = PersonaProfile.defaults()[0],
            judge = JudgeResult("随口客套", 0.7f, "无", 2, "无", "平缓接话", listOf("自然接话")),
            selectedTone = ToneStyle.defaults()[0],
            selfProfile = emptyStrict
        )
        assertTrue(draftUserStrict.contains("未填写，不得自行假设或补全用户背景"))
        assertTrue(draftUserStrict.contains("防捏造硬约束：已开启"))

        val relaxed = SelfProfile(facts = "常驻上海", styleAndTaboos = "", strictNoFabrication = false)
        val draftSysRelaxed = PromptBuilder.buildDraftSystemPrompt(relaxed)
        assertFalse(draftSysRelaxed.contains("防捏造硬约束"))
        val judgeUserRelaxed = PromptBuilder.buildJudgeUserPrompt(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "周末干嘛",
            persona = PersonaProfile.defaults()[0],
            selfProfile = relaxed
        )
        assertTrue(judgeUserRelaxed.contains("常驻上海"))
        assertTrue(judgeUserRelaxed.contains("防捏造硬约束：已关闭"))
    }

    @Test
    fun pipeline_updatesTakeEffectImmediatelyAndInvalidateJudgeCache() = runTest {
        val capturedDraftSystemPrompts = mutableListOf<String>()
        val capturedDraftUserPrompts = mutableListOf<String>()
        var judgeCalls = 0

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
                    judgeCalls++
                    """
                    {
                      "intent": "认真分享",
                      "confidence": 0.85,
                      "subtext": "好奇你的周末生活",
                      "risk": 2,
                      "riskReason": "别编造不存在的宠物",
                      "pacing": "顺势升温",
                      "recommendedTones": ["自然接话"]
                    }
                    """.trimIndent()
                } else {
                    capturedDraftSystemPrompts.add(systemPrompt)
                    capturedDraftUserPrompts.add(userPrompt)
                    """
                    {
                      "candidates": [
                        {"text": "平时有空就随便逛逛拍拍照，你周末一般怎么安排？", "fitScore": 94, "angle": "自然留白反问"}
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
        val persona = PersonaProfile.defaults()[1]
        val tones = ToneStyle.defaults()
        val config = AiConfig()

        pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：你周末一般干嘛呀？养宠物吗？",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = "test-key",
            selfProfile = SelfProfile(facts = "", strictNoFabrication = true)
        )
        assertEquals(1, judgeCalls)

        // Updating SelfProfile invalidates the cached judgment and injects the new facts immediately
        pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：你周末一般干嘛呀？养宠物吗？",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = "test-key",
            selfProfile = SelfProfile(facts = "常驻杭州，喜欢摄影", styleAndTaboos = "不用咱俩", strictNoFabrication = true)
        )
        assertEquals(2, judgeCalls)
        assertTrue(capturedDraftSystemPrompts.last().contains("防捏造硬约束"))
        assertTrue(capturedDraftUserPrompts.last().contains("常驻杭州，喜欢摄影"))
        assertTrue(capturedDraftUserPrompts.last().contains("不用咱俩"))
    }
}
