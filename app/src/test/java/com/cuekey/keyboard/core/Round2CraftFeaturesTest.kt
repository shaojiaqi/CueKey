package com.cuekey.keyboard.core

import com.cuekey.keyboard.capture.SingleSlotFrameCache
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.SelfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Round 2 flagship craft features & quality gates:
 * 1. ConversationMirrorAnalyzer ("镜像刻度尺")
 * 2. CoolDownHoldStore ("半拍冷静舱 · Pause & Weigh")
 * 3. CandidateSanitizer.applyQualityGate (Stage 2.5 anti-fabrication, risk-taboo obedience,
 *    custom banned phrases, emoji stripping, dating max-1-question cap, bigram deduplication)
 * 4. SingleSlotFrameCache.withLockedFrame atomic lock safety
 */
class Round2CraftFeaturesTest {

    @Test
    fun mirrorAnalyzer_calibratesUltraBriefAndBalancedCadence() {
        val dryChat = """
            聊天对象：林晚
            [对方] 嗯
            [我] 你今天下班早吗
            [对方] 还好吧
            [对方] 刚到家
        """.trimIndent()
        val dry = ConversationMirrorAnalyzer.analyze(dryChat)
        assertNotNull(dry)
        assertEquals(MirrorCadenceLevel.ULTRA_BRIEF, dry!!.cadence)
        assertEquals(14, dry.suggestedMaxChars)
        assertTrue(dry.compactBadge.contains("≤14字"))
        assertTrue(dry.promptDirective.contains("14"))

        val warmChat = """
            [对方] 刚忙完加班回到家，今天方案又被临时推翻了，好累啊
            [对方] 本来这周还想去看那个新开的摄影展放松一下，你最近忙不忙呀？
        """.trimIndent()
        val warm = ConversationMirrorAnalyzer.analyze(warmChat)
        assertNotNull(warm)
        assertEquals(MirrorCadenceLevel.EXPRESSIVE, warm!!.cadence)
        assertEquals(30, warm.suggestedMaxChars)
        assertTrue(warm.otherQuestionRatio > 0f)
    }

    @Test
    fun coolDownHoldStore_holdsFormatsCountdownAndClears() {
        CoolDownHoldStore.clear()
        val t0 = 1_770_000_000_000L
        val item = CoolDownHoldStore.hold(
            draftText = "你别多想了，我就是太忙了",
            contextSummary = "对方：算了你忙吧",
            riskScore = 7,
            riskReason = "别急着解释忙",
            personaName = "林晚",
            nowMs = t0
        )
        assertFalse(item.isCoolDownComplete(t0 + 60_000L))
        assertTrue(item.formatCountdownLabel(t0 + 60_000L).contains("9分"))
        assertTrue(item.isCoolDownComplete(t0 + 10 * 60_000L))
        assertTrue(item.formatCountdownLabel(t0 + 10 * 60_000L).contains("已冷静完成"))

        assertNotNull(CoolDownHoldStore.peek(t0 + 120_000L))
        // Expires after 24h max retention
        assertNull(CoolDownHoldStore.peek(t0 + 25 * 60 * 60_000L))
    }

    @Test
    fun qualityGate_demotesFabricatedAndRiskViolatingCandidatesAndStripsEmojis() {
        val judge = JudgeResult(
            intent = "隐性试探或不满",
            confidence = 0.82f,
            subtext = "嘴上说算了，其实想看你态度",
            risk = 6,
            riskReason = "别顺着算了认怂，也别追问她哪天有空",
            pacing = "顺势升温",
            recommendedTones = listOf("温和推进")
        )
        val self = SelfProfile(
            facts = "",
            styleAndTaboos = "不用「咱俩」「亲」「宝子」",
            strictNoFabrication = true
        )
        val raw = listOf(
            ReplyCandidate("刚醒就看到这句，一下有点过意不去", fitScore = 95, angle = "清晨自曝"),
            ReplyCandidate("那家新展我也刷到过，你想哪天去？😂", fitScore = 92, angle = "顺势接话"),
            ReplyCandidate("忙归忙，展还是想看的，别替我算了😂", fitScore = 88, angle = "接住试探"),
            ReplyCandidate("咱俩周末一起去吧", fitScore = 90, angle = "直接约"),
            ReplyCandidate("看展算我一个，这周挤出时间去", fitScore = 85, angle = "温和推进")
        )

        val gated = CandidateSanitizer.applyQualityGate(
            candidates = raw,
            contextText = "[对方] 算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展",
            judge = judge,
            selfProfile = self,
            scenarioPackId = BuiltInScenarioPacks.ID_DATING,
            maxCount = 3
        )

        assertEquals(2, gated.size)
        assertTrue(gated.none { it.text.contains("刚醒") })
        assertTrue(gated.none { it.text.contains("我也刷到过") })
        assertTrue(gated.none { it.text.contains("你想哪天去") })
        assertTrue(gated.none { it.text.contains("咱俩") })
        assertTrue(gated.none { it.text.contains("😂") })
        assertEquals("忙归忙，展还是想看的，别替我算了", gated[0].text)
    }

    @Test
    fun qualityGate_enforcesDatingMaxOneQuestionAndBigramDedup() {
        val raw = listOf(
            ReplyCandidate("你想看哪个展？", fitScore = 94),
            ReplyCandidate("你想看哪个展呀？", fitScore = 91), // near-duplicate of #1
            ReplyCandidate("要不要顺便吃顿饭？", fitScore = 89), // 2nd question
            ReplyCandidate("周中晚上人少点，去逛逛挺舒服", fitScore = 86),
            ReplyCandidate("这周刚好想透透气，算我一个", fitScore = 84)
        )
        val gated = CandidateSanitizer.applyQualityGate(
            candidates = raw,
            contextText = "[对方] 这周想去看展",
            judge = null,
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPackId = BuiltInScenarioPacks.ID_DATING,
            maxCount = 3
        )
        val questionCount = gated.count { it.text.endsWith("？") || it.text.endsWith("?") }
        assertTrue("Dating must keep at most 1 question candidate, got $questionCount: $gated", questionCount <= 1)
        assertEquals(3, gated.size)
    }

    @Test
    fun singleSlotFrameCache_withLockedFrameRunsAtomically() {
        val cache = SingleSlotFrameCache<String>()
        cache.put("snap-1", capturedAtMs = 1000L)
        val cloned = cache.withLockedFrame { frame -> frame.value + "-copy" }
        assertEquals("snap-1-copy", cloned)
        cache.clear()
        assertNull(cache.withLockedFrame { it.value })
    }
}
