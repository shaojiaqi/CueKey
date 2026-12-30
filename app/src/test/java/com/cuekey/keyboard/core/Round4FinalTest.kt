package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.SelfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round4FinalTest {

    @Test
    fun regexAntiFabricationCatchesVariantAndDedupsScheduleDeferral() {
        val selfProfile = SelfProfile(
            facts = "",
            styleAndTaboos = "不用「宝子」，也不要用 亲/咱俩",
            strictNoFabrication = true
        )
        val raw = listOf(
            ReplyCandidate("那家展我也挺想看的，这周时间你定", 94, "接住试探"),
            ReplyCandidate("这周时间你挑，展的事我来安排", 92, "温和推进"),
            ReplyCandidate("亲，咱俩这周去吧", 96, "热络"),
            ReplyCandidate("别算了，我这边能腾出来", 88, "接住邀约"),
            ReplyCandidate("刚好想透透气，你看哪个展？", 85, "轻换题")
        )

        val gated = CandidateSanitizer.applyQualityGate(
            candidates = raw,
            contextText = "算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展",
            judge = null,
            selfProfile = selfProfile,
            scenarioPackId = BuiltInScenarioPacks.ID_DATING,
            maxCount = 3
        )

        assertTrue("Both quoted & unquoted custom taboos must be dropped", gated.none { it.text.contains("亲") || it.text.contains("咱俩") })
        assertTrue("Fabricated variant '我也挺想看' must be filtered out when clean candidates exist", gated.none { it.text.contains("我也挺想看") })
        assertTrue(
            "Duplicate schedule-deferral candidates should not both appear",
            gated.count { it.text.contains("时间你定") || it.text.contains("时间你挑") } <= 1
        )
        assertTrue("Clean grounded candidate should be retained", gated.any { it.text == "别算了，我这边能腾出来" })
    }

    @Test
    fun mirrorAnalyzerTreatsShortWarmQuestionsAsConciseNotCold() {
        val warmShort = "[对方] 真的假的？\n[对方] 你在哪儿呀？"
        val mirror = ConversationMirrorAnalyzer.analyze(warmShort, riskScore = 1, intentLabel = "热情互动")
        assertNotNull(mirror)
        assertEquals(MirrorCadenceLevel.CONCISE, mirror!!.cadence)
        assertFalse(mirror.compactBadge.contains("极简"))
    }

    @Test
    fun judgeCacheCapsSizeAtMaxEntries() {
        var now = 1_000L
        val cache = JudgeCache(ttlMs = 300_000L, nowProvider = { now })
        val dummy = JudgeResult("自然", 0.8f, "sub", 1, "none", "平缓", listOf("自然"), "LLM")
        for (i in 1..40) {
            now += 10L
            cache.put("key_$i", dummy)
        }
        assertTrue("Cache size should stay <= ${JudgeCache.MAX_ENTRIES}, was ${cache.size()}", cache.size() <= JudgeCache.MAX_ENTRIES)
    }
}
