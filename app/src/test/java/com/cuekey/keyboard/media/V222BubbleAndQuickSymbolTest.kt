package com.cuekey.keyboard.media

import com.cuekey.keyboard.ime.QuickSymbolCatalog
import com.cuekey.keyboard.ime.QuickSymbolKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V222BubbleAndQuickSymbolTest {

    // =========================================================================
    // Problem 2: WeChat Dark Mode Bubble Tone & Speaker Attribution Fixes
    // =========================================================================

    @Test
    fun bubbleToneClassifier_detectsWeChatDarkAndLightGreenAndNeutralOtherBubbles() {
        // WeChat dark-mode green variants (#2AAE67, #3EB575, #49BF88, #286446)
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x2A, 0xAE, 0x67))
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x3E, 0xB5, 0x75))
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x49, 0xBF, 0x88))
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x28, 0x64, 0x46))
        // WeChat light-mode green (#95EC69) & WhatsApp dark green (#005C4B)
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x95, 0xEC, 0x69))
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x00, 0x5C, 0x4B))
        // Feishu / iMessage blue self bubbles (light & dark)
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0xCC, 0xE4, 0xFF))
        assertEquals(PixelToneHint.SELF_TINT, BubbleToneClassifier.classifyRgb(0x1E, 0x5A, 0xA8))

        // Neutral dark-mode gray incoming bubbles & quote bar (#3A3A3A, #2C2C2C, #2F2F2F)
        assertEquals(PixelToneHint.OTHER_TINT, BubbleToneClassifier.classifyRgb(0x3A, 0x3A, 0x3A))
        assertEquals(PixelToneHint.OTHER_TINT, BubbleToneClassifier.classifyRgb(0x2C, 0x2C, 0x2C))
        assertEquals(PixelToneHint.OTHER_TINT, BubbleToneClassifier.classifyRgb(0x2F, 0x2F, 0x2F))
        // Light-mode white incoming bubble
        assertEquals(PixelToneHint.OTHER_TINT, BubbleToneClassifier.classifyRgb(0xFF, 0xFF, 0xFF))

        // Pure dark chat canvas (#151515, #111111) must stay UNKNOWN so it never skews votes
        assertEquals(PixelToneHint.UNKNOWN, BubbleToneClassifier.classifyRgb(0x15, 0x15, 0x15))
        assertEquals(PixelToneHint.UNKNOWN, BubbleToneClassifier.classifyRgb(0x11, 0x11, 0x11))

        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.aggregateVotes(
                listOf(
                    PixelToneHint.SELF_TINT,
                    PixelToneHint.SELF_TINT,
                    PixelToneHint.UNKNOWN,
                    PixelToneHint.OTHER_TINT
                )
            )
        )
    }

    @Test
    fun parseDarkModeMultiLineRightGreenBubbleWithShortTailAndRightGrayQuoteBar_keepsSelfOwnership() {
        // Synthetic dark-mode WeChat conversation reproducing:
        // - Left voice bubble ("3\"") + left dark-gray text bubble
        // - Right 2-line green bubble whose 2nd short line is left-aligned inside the bubble (centerX = 0.405 < 0.5)
        // - Right-aligned dark-gray quote bar immediately underneath ("Alex: https://example.test/demo/")
        val lines = listOf(
            OcrTextLine("11:01", 0.04f, 0.01f, 0.14f, 0.030f),
            OcrTextLine("<", 0.03f, 0.064f, 0.06f, 0.092f),
            OcrTextLine("128", 0.08f, 0.064f, 0.16f, 0.092f),
            OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.095f),
            OcrTextLine("...", 0.90f, 0.064f, 0.96f, 0.092f),
            // Early SELF green link bubble
            OcrTextLine("https://example.test/demo/", 0.40f, 0.130f, 0.85f, 0.152f, PixelToneHint.SELF_TINT),
            // OTHER voice bubble (dark gray) + OTHER text bubble (dark gray)
            OcrTextLine("3\"", 0.18f, 0.185f, 0.25f, 0.205f, PixelToneHint.OTHER_TINT),
            OcrTextLine("收到收到，我这就看一看。", 0.16f, 0.228f, 0.72f, 0.250f, PixelToneHint.OTHER_TINT),
            // SELF green reply
            OcrTextLine("欢迎提建议呀", 0.46f, 0.280f, 0.85f, 0.302f, PixelToneHint.SELF_TINT),
            // Centered timestamp
            OcrTextLine("10:38", 0.46f, 0.340f, 0.54f, 0.356f),
            // SELF 2-line green bubble: line 1 wide, line 2 short & left-aligned -> centerX = 0.405 < 0.5!
            OcrTextLine("https://docs.example.test/p/", 0.32f, 0.388f, 0.84f, 0.406f, PixelToneHint.SELF_TINT),
            OcrTextLine("AbCd9X", 0.32f, 0.410f, 0.49f, 0.427f, PixelToneHint.SELF_TINT),
            // Right-aligned dark-gray quote bar directly under the green bubble (OTHER_TINT background!)
            OcrTextLine("Alex: https://example.test/demo/", 0.41f, 0.449f, 0.84f, 0.463f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("林晚", parsed.detectedContactName)
        assertEquals(5, parsed.messages.size)

        assertEquals(MessageSpeaker.SELF, parsed.messages[0].speaker)
        assertEquals("https://example.test/demo/", parsed.messages[0].text)

        assertEquals(MessageSpeaker.OTHER, parsed.messages[1].speaker)
        assertEquals("3\"", parsed.messages[1].text)

        assertEquals(MessageSpeaker.OTHER, parsed.messages[2].speaker)
        assertEquals("收到收到，我这就看一看。", parsed.messages[2].text)

        assertEquals(MessageSpeaker.SELF, parsed.messages[3].speaker)
        assertEquals("欢迎提建议呀", parsed.messages[3].text)

        // Critical invariant: short 2nd line merges into SELF bubble and quote bar folds into same SELF message
        val lastMsg = parsed.messages.last()
        assertEquals(MessageSpeaker.SELF, lastMsg.speaker)
        assertEquals("https://docs.example.test/p/AbCd9X（引用：Alex: https://example.test/demo/）", lastMsg.text)

        assertFalse("Short trailing line must never be attributed to [对方]", parsed.formattedTranscript.contains("[对方] AbCd9X"))
        assertTrue(
            parsed.formattedTranscript.endsWith(
                "[我] https://docs.example.test/p/AbCd9X（引用：Alex: https://example.test/demo/）"
            )
        )
    }

    @Test
    fun parseMultiLineRightBubbleWithUnknownToneHint_reconcilesShortTrailingLineViaVerticalAlignment() {
        // Even if OCR color sampling returns UNKNOWN on the short trailing line, tight vertical
        // adjacency + shared left edge with the parent SELF bubble must keep it as SELF.
        val lines = listOf(
            OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.095f),
            OcrTextLine("周末下午有空一起喝咖啡吗", 0.16f, 0.22f, 0.72f, 0.245f, PixelToneHint.OTHER_TINT),
            OcrTextLine("https://docs.example.test/guide/", 0.30f, 0.310f, 0.84f, 0.330f, PixelToneHint.UNKNOWN),
            OcrTextLine("v2026", 0.30f, 0.335f, 0.44f, 0.354f, PixelToneHint.UNKNOWN)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals(MessageSpeaker.SELF, parsed.messages[1].speaker)
        assertEquals("https://docs.example.test/guide/v2026", parsed.messages[1].text)
    }

    @Test
    fun parseRightAlignedQuoteBarQuotingContactName_doesNotFlipToOtherSpeaker() {
        // When SELF replies by quoting the contact ("林晚: 明天几点碰面"), the right-aligned gray quote bar
        // begins with "${contactName}:" — it must fold into the SELF bubble, NOT become a fake [对方] turn!
        val lines = listOf(
            OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.095f),
            OcrTextLine("明天几点碰面比较好", 0.16f, 0.220f, 0.62f, 0.244f, PixelToneHint.OTHER_TINT),
            OcrTextLine("下午三点老地方见", 0.44f, 0.310f, 0.84f, 0.334f, PixelToneHint.SELF_TINT),
            OcrTextLine("林晚: 明天几点碰面比较好", 0.40f, 0.354f, 0.84f, 0.370f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals(MessageSpeaker.SELF, parsed.messages[1].speaker)
        assertEquals("下午三点老地方见（引用：林晚: 明天几点碰面比较好）", parsed.messages[1].text)
    }

    @Test
    fun parseTwoSeparateSelfGreenBubbles_doesNotMistakeSecondColonBubbleForQuoteBar() {
        // Two independent SELF green bubbles where the second happens to have a colon must remain 2 messages.
        val lines = listOf(
            OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.095f),
            OcrTextLine("刚刚发你的文件收到了吗", 0.36f, 0.240f, 0.84f, 0.264f, PixelToneHint.SELF_TINT),
            OcrTextLine("备注：密码是六个八", 0.44f, 0.295f, 0.84f, 0.319f, PixelToneHint.SELF_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals("刚刚发你的文件收到了吗", parsed.messages[0].text)
        assertEquals("备注：密码是六个八", parsed.messages[1].text)
    }

    @Test
    fun looksLikeQuoteBarText_excludesUrlsAndTimestamps() {
        assertTrue(ChatScreenshotLayoutParser.looksLikeQuoteBarText("Alex: https://example.test/demo/"))
        assertTrue(ChatScreenshotLayoutParser.looksLikeQuoteBarText("林晚：明天见"))
        assertFalse(ChatScreenshotLayoutParser.looksLikeQuoteBarText("https://example.test/demo/"))
        assertFalse(ChatScreenshotLayoutParser.looksLikeQuoteBarText("10:38"))
    }

    // =========================================================================
    // Problem 1: Quick Punctuation & @ Mention Symbol Catalog & Undo Invariant
    // =========================================================================

    @Test
    fun quickSymbolCatalog_placesAtFirstAndCoversAllRequiredHighFrequencySymbols() {
        val items = QuickSymbolCatalog.items
        assertTrue(items.isNotEmpty())
        assertEquals("@", items.first().commitText)
        assertTrue(items.first().isPrimary)

        val committedTexts = items.map { it.commitText }.toSet()
        val required = listOf("@", "，", "。", "？", "！", "、", "：", "；", "……", "（", "）", "「", "」", " ", "\n")
        for (sym in required) {
            assertTrue("Missing required quick symbol: $sym", sym in committedTexts)
        }
        assertTrue(items.any { it.kind == QuickSymbolKind.SPACE && it.commitText == " " })
        assertTrue(items.any { it.kind == QuickSymbolKind.NEWLINE && it.commitText == "\n" })
    }

    @Test
    fun quickSymbolCommit_callsCommitTextWithCursor1AndPreservesLastCommittedTextUndoBuffer() {
        val calls = mutableListOf<Pair<String, Int>>()
        val originalCandidate = "好的，下午三点见"

        val (ok, preservedUndo) = QuickSymbolCatalog.commitPreservingUndoState(
            symbol = "@",
            currentLastCommittedText = originalCandidate,
            commitText = { text, pos ->
                calls.add(text.toString() to pos)
                true
            }
        )

        assertTrue(ok)
        assertEquals(listOf("@" to 1), calls)
        assertEquals(
            "Single punctuation/@ commit must NOT overwrite candidate lastCommittedText undo state",
            originalCandidate,
            preservedUndo
        )
    }
}
