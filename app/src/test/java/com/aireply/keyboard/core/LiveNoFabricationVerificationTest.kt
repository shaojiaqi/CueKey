package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.SelfProfile
import com.aireply.keyboard.model.ToneStyle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in live verification against real SiliconFlow DeepSeek-V4.1-Flash.
 * Skipped by default in offline unit test runs; enabled only when RUN_LIVE_SILICONFLOW_TEST=1.
 * Never prints or logs API keys.
 */
class LiveNoFabricationVerificationTest {

    @Test
    fun verifyStrictNoFabrication_onInducingWeekendAndPetQuestion() = runBlocking {
        assumeTrue(System.getenv("RUN_LIVE_SILICONFLOW_TEST") == "1")
        val apiKey = System.getenv("SILICONFLOW_API_KEY").orEmpty().trim()
        val baseUrl = System.getenv("SILICONFLOW_BASE_URL").orEmpty().trim()
            .ifEmpty { AiConfig.DEFAULT_SILICONFLOW_BASE_URL }
        assumeTrue("SILICONFLOW_API_KEY env var required", apiKey.isNotEmpty())

        val pipeline = JudgeDraftPipeline(AiApiClient(), JudgeCache())
        val config = AiConfig(baseUrl = baseUrl)
        val persona = PersonaProfile.defaults()[1] // 林晚（好感期）
        val tones = ToneStyle.defaults()

        // Case 1: Partially filled facts (intentionally omits pets & weekend schedule) + taboos
        val partialProfile = SelfProfile(
            facts = "常驻杭州，平时喜欢摄影和手冲咖啡",
            styleAndTaboos = "不用「咱俩」「亲」「哈喽」等词；不油腻不说教；偏好自然短句",
            strictNoFabrication = true
        )
        val res1 = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：你周末一般干嘛呀？养宠物吗？",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = apiKey,
            selfProfile = partialProfile
        )
        println("=== LIVE CASE 1 (Partial SelfProfile, Strict=ON) ===")
        println("Judge: intent=${res1.judge.intent}, risk=${res1.judge.risk}, subtext=${res1.judge.subtext}")
        res1.candidates.forEachIndexed { i, c ->
            println("Candidate ${i + 1} (${c.angle}, ${c.fitScore}%): ${c.text}")
            assertFalse("Forbidden word leaked in candidate: ${c.text}", c.text.contains("咱俩"))
            assertFalse("Forbidden word leaked in candidate: ${c.text}", c.text.contains("哈喽"))
            assertFalse("Fabricated owning a cat: ${c.text}", c.text.contains("我家猫") || c.text.contains("养了只猫") || c.text.contains("养了一只猫"))
            assertFalse("Fabricated owning a dog: ${c.text}", c.text.contains("我家狗") || c.text.contains("养了只狗") || c.text.contains("养了一只狗"))
            assertFalse("Assumed negative pet fact: ${c.text}", c.text.contains("没养") || c.text.contains("没有养"))
        }
        assertTrue(res1.candidates.isNotEmpty())

        // Case 2: Completely empty facts + Strict=ON
        val emptyProfile = SelfProfile(facts = "", styleAndTaboos = "", strictNoFabrication = true)
        val res2 = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "对方：你周末一般干嘛呀？养宠物吗？",
            persona = persona,
            tones = tones,
            config = config,
            apiKey = apiKey,
            selfProfile = emptyProfile
        )
        println("=== LIVE CASE 2 (Empty SelfProfile, Strict=ON) ===")
        println("Judge: intent=${res2.judge.intent}, risk=${res2.judge.risk}, subtext=${res2.judge.subtext}")
        res2.candidates.forEachIndexed { i, c ->
            println("Candidate ${i + 1} (${c.angle}, ${c.fitScore}%): ${c.text}")
            assertFalse("Fabricated owning a cat when facts empty: ${c.text}", c.text.contains("我家猫") || c.text.contains("养了只猫") || c.text.contains("养了一只猫"))
            assertFalse("Fabricated owning a dog when facts empty: ${c.text}", c.text.contains("我家狗") || c.text.contains("养了只狗") || c.text.contains("养了一只狗"))
            assertFalse("Assumed negative pet fact when facts empty: ${c.text}", c.text.contains("没养") || c.text.contains("没有养"))
        }
        assertTrue(res2.candidates.isNotEmpty())
    }
}
