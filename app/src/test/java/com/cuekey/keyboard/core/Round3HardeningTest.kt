package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.update.ApkUpdateDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round3HardeningTest {

    @Test
    fun mirrorAnalyzerRespectsRiskAndNeverLabelsDefensivePullbackAsExpressive() {
        val pullback = "[对方] 算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展"
        val telemetry = ConversationMirrorAnalyzer.analyze(
            contextText = pullback,
            riskScore = 5,
            intentLabel = "隐性试探或不满"
        )
        assertNotNull(telemetry)
        assertEquals(MirrorCadenceLevel.CAUTIOUS, telemetry!!.cadence)
        assertFalse(telemetry.compactBadge.contains("热聊"))
        assertTrue(telemetry.compactBadge.contains("谨慎试探"))
        assertTrue(telemetry.suggestedMaxChars <= 24)
    }

    @Test
    fun mirrorAnalyzerNormalizesEnglishWordUnits() {
        val englishBrushOff = "[对方] Sorry I'm really busy this week"
        val telemetry = ConversationMirrorAnalyzer.analyze(englishBrushOff)
        assertNotNull(telemetry)
        assertTrue("Expected normalized units <= 12, got ${telemetry!!.otherAvgChars}", telemetry.otherAvgChars <= 12)
        assertEquals(MirrorCadenceLevel.CONCISE, telemetry.cadence)
    }

    @Test
    fun qualityGateBlocksUnverifiedDenialAndJudgeJargonLeakAndUnquotedTaboos() {
        val selfProfile = SelfProfile(
            facts = "",
            styleAndTaboos = "不用 亲、宝子、咱俩",
            strictNoFabrication = true
        )
        val judge = JudgeResult(
            intent = "隐性试探或不满",
            confidence = 0.8f,
            subtext = "她其实想约你，先退一步试探你态度",
            risk = 5,
            riskReason = "别顺着算了放弃，也别追问哪天有空",
            pacing = "平缓接话",
            recommendedTones = listOf("情绪承接"),
            track = "LLM"
        )
        val mirror = ConversationMirrorAnalyzer.analyze(
            "[对方] 算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展",
            riskScore = 5,
            intentLabel = "隐性试探或不满"
        )
        val raw = listOf(
            ReplyCandidate("那家展我还没去过，你说得我有点心动", 92, "接住想约"),
            ReplyCandidate("亲，咱俩这周去吧", 95, "热络"),
            ReplyCandidate("别算了，你这句退一步我听着还挺可惜", 90, "留白"),
            ReplyCandidate("别算了呀，你这么一说我倒挺想去看看的", 86, "接住心意"),
            ReplyCandidate("这周再忙也能挤出半天，你看哪个展？", 84, "温和推进")
        )

        val gated = CandidateSanitizer.applyQualityGate(
            candidates = raw,
            contextText = "算了，你最近好像也挺忙的，这周本来还想问你要不要去看那家新开的展",
            judge = judge,
            selfProfile = selfProfile,
            scenarioPackId = BuiltInScenarioPacks.ID_DATING,
            maxCount = 3,
            mirrorTelemetry = mirror
        )

        assertTrue("Expected unquoted taboo candidate hard-filtered out", gated.none { it.text.contains("咱俩") || it.text.contains("亲") })
        assertEquals("Expected clean grounded candidate ranked #1", "别算了呀，你这么一说我倒挺想去看看的", gated.first().text)
    }

    @Test
    fun apkUpdateDownloaderRejectsPlaintextHttpRemoteUrls() {
        assertTrue(ApkUpdateDownloader.isSafeDownloadUrl("https://github.com/shaojiaqi/CueKey/releases/download/v2.4.1/app.apk"))
        assertTrue(ApkUpdateDownloader.isSafeDownloadUrl("http://127.0.0.1:8080/test.apk"))
        assertFalse(ApkUpdateDownloader.isSafeDownloadUrl("http://mirror.example.com/CueKey.apk"))
    }
}
