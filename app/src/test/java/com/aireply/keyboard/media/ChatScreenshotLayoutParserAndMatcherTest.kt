package com.aireply.keyboard.media

import com.aireply.keyboard.core.ContactPersonaMatcher
import com.aireply.keyboard.model.PersonaProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScreenshotLayoutParserAndMatcherTest {

    @Test
    fun parseWeChatSingleChat_filtersNoiseMergesMultiLineAndSeparatesSpeakers() {
        val lines = listOf(
            // Status bar (should be filtered)
            OcrTextLine("21:45", 0.05f, 0.01f, 0.16f, 0.032f),
            OcrTextLine("5G 82%", 0.80f, 0.01f, 0.95f, 0.032f),
            // Top bar contact name
            OcrTextLine("<", 0.03f, 0.065f, 0.07f, 0.095f),
            OcrTextLine("林晚", 0.15f, 0.065f, 0.30f, 0.098f),
            OcrTextLine("...", 0.90f, 0.065f, 0.96f, 0.095f),
            // Centered timestamp & system notice (filtered)
            OcrTextLine("昨天 13:07", 0.40f, 0.15f, 0.60f, 0.172f),
            OcrTextLine("对方撤回了一条消息", 0.33f, 0.19f, 0.67f, 0.212f),
            // Multi-line left bubble ([对方])
            OcrTextLine("刚刚忙完加班回到家，", 0.16f, 0.24f, 0.72f, 0.268f, PixelToneHint.OTHER_TINT),
            OcrTextLine("今天方案又被临时推翻了好累", 0.16f, 0.274f, 0.70f, 0.302f, PixelToneHint.OTHER_TINT),
            // Right bubble ([我])
            OcrTextLine("辛苦了，先吃点东西早点休息", 0.28f, 0.35f, 0.84f, 0.378f, PixelToneHint.SELF_TINT),
            // Centered timestamp (filtered)
            OcrTextLine("21:42", 0.44f, 0.41f, 0.56f, 0.432f),
            // Another left bubble
            OcrTextLine("算了，这周本来还想约你看展", 0.16f, 0.46f, 0.75f, 0.488f, PixelToneHint.OTHER_TINT),
            // Bottom input bar noise (filtered)
            OcrTextLine("按住说话", 0.35f, 0.91f, 0.65f, 0.945f),
            OcrTextLine("发送", 0.84f, 0.91f, 0.96f, 0.945f)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("林晚", parsed.detectedContactName)
        assertEquals(3, parsed.messages.size)
        assertFalse(parsed.looksLikeImageHeavy)

        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals("刚刚忙完加班回到家，今天方案又被临时推翻了好累", parsed.messages[0].text)

        assertEquals(MessageSpeaker.SELF, parsed.messages[1].speaker)
        assertEquals("辛苦了，先吃点东西早点休息", parsed.messages[1].text)

        assertEquals(MessageSpeaker.OTHER, parsed.messages[2].speaker)
        assertEquals("算了，这周本来还想约你看展", parsed.messages[2].text)

        assertTrue(parsed.formattedTranscript.contains("聊天对象：林晚"))
        assertTrue(parsed.formattedTranscript.contains("[对方] 刚刚忙完加班回到家，今天方案又被临时推翻了好累"))
        assertTrue(parsed.formattedTranscript.contains("[我] 辛苦了，先吃点东西早点休息"))
        assertFalse(parsed.formattedTranscript.contains("按住说话"))
        assertFalse(parsed.formattedTranscript.contains("昨天 13:07"))
    }

    @Test
    fun parseSingleCharMessages_usesPositionAndPixelToneWithoutFlipping() {
        val lines = listOf(
            OcrTextLine("林晚", 0.42f, 0.065f, 0.58f, 0.095f),
            // Short 1-char message from OTHER on left
            OcrTextLine("嗯", 0.17f, 0.25f, 0.23f, 0.28f, PixelToneHint.OTHER_TINT),
            // Short 1-char message from SELF on right
            OcrTextLine("好", 0.77f, 0.34f, 0.83f, 0.37f, PixelToneHint.SELF_TINT),
            // Ambiguous near-center 1-char resolved by green SELF_TINT
            OcrTextLine("行", 0.47f, 0.43f, 0.53f, 0.46f, PixelToneHint.SELF_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(3, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals("嗯", parsed.messages[0].text)
        assertEquals(MessageSpeaker.SELF, parsed.messages[1].speaker)
        assertEquals("好", parsed.messages[1].text)
        assertEquals(MessageSpeaker.SELF, parsed.messages[2].speaker)
        assertEquals("行", parsed.messages[2].text)
    }

    @Test
    fun parseGroupChat_stripsCountFromTitleAndExtractsGroupSenderNickname() {
        val lines = listOf(
            OcrTextLine("产品研发群 (12)", 0.20f, 0.065f, 0.62f, 0.098f),
            // Small group sender name right above left bubble
            OcrTextLine("张伟", 0.16f, 0.22f, 0.26f, 0.240f, PixelToneHint.UNKNOWN),
            OcrTextLine("下午三点会议室过一下方案", 0.16f, 0.248f, 0.74f, 0.280f, PixelToneHint.OTHER_TINT),
            // Self reply
            OcrTextLine("收到，我准时到", 0.48f, 0.34f, 0.84f, 0.372f, PixelToneHint.SELF_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("产品研发群", parsed.detectedContactName)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals("张伟", parsed.messages[0].senderName)
        assertEquals("下午三点会议室过一下方案", parsed.messages[0].text)
        assertTrue(parsed.formattedTranscript.contains("[对方·张伟] 下午三点会议室过一下方案"))
        assertTrue(parsed.formattedTranscript.contains("[我] 收到，我准时到"))
    }

    @Test
    fun parseImageHeavyScreenshot_flagsLowCharCountForVlFallback() {
        val lines = listOf(
            OcrTextLine("10:02", 0.05f, 0.01f, 0.15f, 0.03f),
            OcrTextLine("林晚", 0.42f, 0.065f, 0.58f, 0.095f),
            OcrTextLine("哈哈", 0.17f, 0.30f, 0.26f, 0.33f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertTrue(parsed.totalCharCount < ChatScreenshotLayoutParser.IMAGE_HEAVY_CHAR_THRESHOLD)
        assertTrue(parsed.looksLikeImageHeavy)
    }

    @Test
    fun contactPersonaMatcher_matchesCoreNameFuzzyAndAvoidsFalsePositives() {
        val personas = PersonaProfile.defaults() // 默认朋友, 林晚（好感期）, 重要同事/客户

        // Exact core match: "林晚" -> "林晚（好感期）"
        val exact = ContactPersonaMatcher.match("林晚", personas)
        assertEquals("crush_linwan", exact.matchedPersona?.id)

        // Fuzzy contains match: "林晚-杭州" -> "林晚（好感期）"
        val fuzzy = ContactPersonaMatcher.match("林晚 杭州", personas)
        assertEquals("crush_linwan", fuzzy.matchedPersona?.id)

        // Unmatched contact -> returns null (never forces wrong switch)
        val unknown = ContactPersonaMatcher.match("陈默", personas)
        assertEquals("陈默", unknown.detectedName)
        assertNull(unknown.matchedPersona)
    }
}
