package com.aireply.keyboard.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CandidateSanitizerTest {

    @Test
    fun parseAndClean_jsonSortedByFitScoreAndStripsArtifacts() {
        val raw = """
            ```json
            {
              "candidates": [
                {"text": "1. “刚看到，明天有空一起去呀！！！”", "fitScore": 84, "angle": "轻推进"},
                {"text": "**其实我也挺想去的**，这周末哪天方便", "fitScore": 96, "angle": "直接接住"},
                {"text": "候选3：这几天确实忙昏头了，展还在的话我们去看看", "fitScore": 91, "angle": "自然解释"},
                {"text": "第四条会被截断", "fitScore": 70, "angle": "多余"}
              ]
            }
            ```
        """.trimIndent()

        val list = CandidateSanitizer.parseAndClean(raw)
        assertEquals(3, list.size)
        assertEquals(96, list[0].fitScore)
        assertEquals("其实我也挺想去的，这周末哪天方便", list[0].text)
        assertEquals("这几天确实忙昏头了，展还在的话我们去看看", list[1].text)
        assertEquals("刚看到，明天有空一起去呀！", list[2].text)
        assertFalse(list[0].text.contains("**"))
        assertFalse(list[2].text.contains("！！！"))
    }

    @Test
    fun parseAndClean_fallbackPlainLinesAndDeduplication() {
        val raw = """
            1. "刚刚忙完，今天确实累坏了吧"
            2. 刚刚忙完，今天确实累坏了吧！
            3. 方案又被推翻也太折磨人了，晚饭吃了吗
        """.trimIndent()

        val list = CandidateSanitizer.parseAndClean(raw)
        assertEquals(2, list.size)
        assertEquals("刚刚忙完，今天确实累坏了吧", list[0].text)
        assertEquals("方案又被推翻也太折磨人了，晚饭吃了吗", list[1].text)
    }
}
