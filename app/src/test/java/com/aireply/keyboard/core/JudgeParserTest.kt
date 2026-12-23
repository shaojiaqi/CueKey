package com.aireply.keyboard.core

import com.aireply.keyboard.model.IntentCategory
import com.aireply.keyboard.model.JudgeTrack
import com.aireply.keyboard.model.PacingAdvice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JudgeParserTest {

    @Test
    fun parseTrackA_strictJson_parsesAllFields() {
        val raw = """
            {
              "intent": "隐性试探或不满",
              "confidence": 0.87,
              "subtext": "觉得你最近冷落了她，借看展试探你在不在意",
              "risk": 7,
              "riskReason": "切忌急着辩解忙或直接敷衍改天",
              "pacing": "平缓接话",
              "recommendedTones": ["情绪承接", "温和推进"]
            }
        """.trimIndent()

        val result = JudgeParser.parseTrackA(raw)
        assertEquals(IntentCategory.SUBTLE_PROBING.label, result.intent)
        assertEquals(0.87f, result.confidence, 0.001f)
        assertEquals(7, result.risk)
        assertEquals(PacingAdvice.STEADY.label, result.pacing)
        assertEquals(listOf("情绪承接", "温和推进"), result.recommendedTones)
        assertEquals(JudgeTrack.TRACK_A_LLM.label, result.track)
    }

    @Test
    fun parseTrackA_stripsThinkBlockAndMarkdownFence_andClampsOutOfRangeValues() {
        val raw = """
            <think>先分析一下对方是不是在生气...</think>
            好的，这是研判结果：
            ```json
            {
              "intent": "对方明显在求情绪安抚",
              "confidence": 92,
              "subtext": "加班委屈想被看见",
              "risk": 14,
              "riskReason": "别讲道理",
              "pacing": "适度留白",
              "recommendedTones": ["共情安抚", "自然日常", "多余第三项"]
            }
            ```
        """.trimIndent()

        val result = JudgeParser.parseTrackA(raw)
        assertEquals(IntentCategory.SEEKING_COMFORT.label, result.intent)
        assertEquals(0.92f, result.confidence, 0.001f)
        assertEquals(9, result.risk)
        assertEquals(PacingAdvice.COOL_DOWN.label, result.pacing)
        assertEquals(listOf("情绪承接", "自然接话"), result.recommendedTones)
    }

    @Test
    fun parseTrackA_invalidGarbage_returnsSafeFallbackJudge() {
        val result = JudgeParser.parseTrackA("完全不是 JSON 的乱码文本")
        assertEquals(IntentCategory.CASUAL_POLITENESS.label, result.intent)
        assertTrue(result.risk in 0..9)
        assertTrue(result.recommendedTones.isNotEmpty())
    }

    @Test
    fun parseTrackBJev_parsesProbabilitiesAndMarksTrackB() {
        val jevJson = """
            {
              "result": {
                "probs": {
                  "随口客套": 0.12,
                  "隐性试探或不满": 0.81,
                  "冷淡敷衍": 0.07
                },
                "risk": 6,
                "subtext": "略带失落的小试探",
                "risk_reason": "别敷衍",
                "pacing": "平缓接话",
                "recommended_tones": ["情绪承接", "留白拉扯"]
              }
            }
        """.trimIndent()

        val result = JudgeParser.parseTrackBJev(jevJson)
        assertNotNull(result)
        assertEquals(IntentCategory.SUBTLE_PROBING.label, result!!.intent)
        assertEquals(0.81f, result.confidence, 0.001f)
        assertEquals(6, result.risk)
        assertEquals(JudgeTrack.TRACK_B_JEV.label, result.track)
        assertEquals(listOf("情绪承接", "留白拉扯"), result.recommendedTones)
    }
}
