package com.cuekey.keyboard.media

import com.cuekey.keyboard.core.PromptBuilder
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ToneStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sanitized unit tests for CueKey v2.3.1:
 * - Dynamic bottom input bar cutoff & 0.925f fallback preserving bottom-most replies (y ~ 0.88-0.91)
 * - Canvas-luminance-aware bubble tone classification for dark-mode social apps (light SELF / dark-gray OTHER)
 *   with zero regression on WeChat light & dark modes
 * - Narrowed "发送" / delivery-status ("已发送" / "已读" / "Sent" / "Delivered" / "Read") filtering
 * - Trailing-[我] anti-double-text guard, Stage-1 caution hard obedience, and dating ScenarioPack rules
 */
class V231TinderAndDatingPackTest {

    // =========================================================================
    // 1. Dynamic Bottom Cutoff & 0.925f Fallback
    // =========================================================================

    @Test
    fun parseBottomMostReplyAt0888_preservedWithDynamicInputBarAt094() {
        val lines = listOf(
            OcrTextLine("09:15", 0.04f, 0.018f, 0.13f, 0.032f),
            OcrTextLine("陈默", 0.24f, 0.075f, 0.35f, 0.090f),
            OcrTextLine("今天 下午6:10", 0.42f, 0.480f, 0.58f, 0.492f),
            OcrTextLine("周末新开的咖啡馆去过吗", 0.30f, 0.785f, 0.94f, 0.802f, PixelToneHint.SELF_TINT),
            OcrTextLine("已发送", 0.90f, 0.848f, 0.96f, 0.861f, PixelToneHint.UNKNOWN),
            // Bottom-most incoming reply sitting at y = 0.888 after one-tap capture hides IME
            OcrTextLine("还没去过", 0.15f, 0.888f, 0.25f, 0.901f, PixelToneHint.OTHER_TINT),
            // Slim input bar placeholder at y = 0.940
            OcrTextLine("信息...", 0.14f, 0.940f, 0.22f, 0.956f, PixelToneHint.UNKNOWN)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("陈默", parsed.detectedContactName)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.SELF, parsed.messages[0].speaker)
        assertEquals("周末新开的咖啡馆去过吗", parsed.messages[0].text)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[1].speaker)
        assertEquals("还没去过", parsed.messages[1].text)
        assertTrue(parsed.formattedTranscript.endsWith("[对方] 还没去过"))
        assertFalse(parsed.formattedTranscript.contains("已发送"))
        assertFalse(parsed.formattedTranscript.contains("信息..."))
    }

    @Test
    fun parseBottomMostReplyAt0888_preservedWithoutInputPlaceholderUsing0925Fallback() {
        val lines = listOf(
            OcrTextLine("陈默", 0.24f, 0.075f, 0.35f, 0.090f),
            OcrTextLine("晚上有空去江边散步吗", 0.34f, 0.790f, 0.94f, 0.806f, PixelToneHint.SELF_TINT),
            // No OCR placeholder detected in bottom input bar -> 0.925f fallback must keep y = 0.888
            OcrTextLine("刚好在附近", 0.15f, 0.888f, 0.28f, 0.902f, PixelToneHint.OTHER_TINT),
            // Unlabeled bottom chrome at y = 0.942 must still be cropped by 0.925f fallback
            OcrTextLine("底部无标签元素", 0.15f, 0.942f, 0.38f, 0.956f, PixelToneHint.UNKNOWN)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[1].speaker)
        assertEquals("刚好在附近", parsed.messages[1].text)
        assertFalse(parsed.formattedTranscript.contains("底部无标签元素"))
    }

    @Test
    fun parseDynamicInputBar_filtersEnglishPlaceholderAndOpenKeyboardInputBar() {
        val lines = listOf(
            OcrTextLine("Alex", 0.25f, 0.075f, 0.36f, 0.090f),
            OcrTextLine("Are you free this Friday?", 0.34f, 0.400f, 0.94f, 0.416f, PixelToneHint.SELF_TINT),
            OcrTextLine("Sounds good!", 0.15f, 0.452f, 0.34f, 0.466f, PixelToneHint.OTHER_TINT),
            // Input bar right above open CueKey IME
            OcrTextLine("Type a message", 0.14f, 0.506f, 0.36f, 0.522f, PixelToneHint.UNKNOWN),
            OcrTextLine("回消息", 0.03f, 0.552f, 0.12f, 0.574f),
            OcrTextLine("清屏", 0.80f, 0.552f, 0.88f, 0.574f)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals("Sounds good!", parsed.messages[1].text)
        assertFalse(parsed.formattedTranscript.contains("Type a message"))
    }

    // =========================================================================
    // 2. Canvas-Luminance-Aware Bubble Tone Classifier (Dark Social Apps + WeChat Regression)
    // =========================================================================

    @Test
    fun bubbleToneClassifier_darkCanvasClassifiesRightLightSelfAndLeftDarkOther() {
        val darkCanvasSamples = listOf(
            Triple(18, 17, 15),
            Triple(17, 16, 15),
            Triple(18, 17, 15)
        )
        val darkCanvasLuma = BubbleToneClassifier.estimateCanvasLuma(darkCanvasSamples)
        assertTrue("Dark canvas luma should be < 85", BubbleToneClassifier.isDarkCanvasLuma(darkCanvasLuma))

        // Right-aligned high-luminance off-white / pure-white SELF bubbles on dark canvas -> SELF_TINT
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0xEA, 0xDE, 0xDE, isDarkCanvas = true, isRightAligned = true)
        )
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0xFF, 0xFF, 0xFF, isDarkCanvas = true, isRightAligned = true)
        )
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0xD8, 0xD8, 0xD8, isDarkCanvas = true, isRightAligned = true)
        )

        // Left-aligned white card/element on dark canvas must NOT falsely flip to SELF_TINT
        assertEquals(
            PixelToneHint.UNKNOWN,
            BubbleToneClassifier.classifyRgb(0xFF, 0xFF, 0xFF, isDarkCanvas = true, isRightAligned = false)
        )

        // Left-aligned dark-gray incoming bubbles (#24201F, #2C2C2C, #3A3A3A) -> OTHER_TINT
        assertEquals(
            PixelToneHint.OTHER_TINT,
            BubbleToneClassifier.classifyRgb(0x24, 0x20, 0x1F, isDarkCanvas = true, isRightAligned = false)
        )
        assertEquals(
            PixelToneHint.OTHER_TINT,
            BubbleToneClassifier.classifyRgb(0x2C, 0x2C, 0x2C, isDarkCanvas = true, isRightAligned = false)
        )

        // Pure dark canvas (#12110F, #111111) remains UNKNOWN
        assertEquals(
            PixelToneHint.UNKNOWN,
            BubbleToneClassifier.classifyRgb(0x12, 0x11, 0x0F, isDarkCanvas = true, isRightAligned = false)
        )
        assertEquals(
            PixelToneHint.UNKNOWN,
            BubbleToneClassifier.classifyRgb(0x11, 0x11, 0x11, isDarkCanvas = true, isRightAligned = true)
        )
    }

    @Test
    fun bubbleToneClassifier_lightCanvasAndWeChatDarkGreenHaveZeroRegression() {
        val lightCanvasLuma = BubbleToneClassifier.estimateCanvasLuma(
            listOf(Triple(237, 237, 237), Triple(255, 255, 255), Triple(245, 245, 245))
        )
        assertFalse("Light canvas must not trigger dark canvas mode", BubbleToneClassifier.isDarkCanvasLuma(lightCanvasLuma))

        // Light canvas: white/light-gray stays OTHER_TINT even if right-aligned; green/blue stays SELF_TINT
        assertEquals(
            PixelToneHint.OTHER_TINT,
            BubbleToneClassifier.classifyRgb(0xFF, 0xFF, 0xFF, isDarkCanvas = false, isRightAligned = false)
        )
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0x95, 0xEC, 0x69, isDarkCanvas = false, isRightAligned = true)
        )
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0x10, 0x7B, 0xFF, isDarkCanvas = false, isRightAligned = true)
        )

        // WeChat dark mode green self bubbles & dark gray other bubbles still classify identically on dark canvas
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0x2A, 0xAE, 0x67, isDarkCanvas = true, isRightAligned = true)
        )
        assertEquals(
            PixelToneHint.SELF_TINT,
            BubbleToneClassifier.classifyRgb(0x3E, 0xB5, 0x75, isDarkCanvas = true, isRightAligned = false)
        )
        assertEquals(
            PixelToneHint.OTHER_TINT,
            BubbleToneClassifier.classifyRgb(0x3A, 0x3A, 0x3A, isDarkCanvas = true, isRightAligned = false)
        )
    }

    // =========================================================================
    // 3. Narrowed "发送" Filtering & Bubble Delivery Status Filtering
    // =========================================================================

    @Test
    fun parseChatBodyContainingSendWord_isPreservedWhileDeliveryStatusAndBottomSendFiltered() {
        val lines = listOf(
            OcrTextLine("林晓", 0.42f, 0.068f, 0.58f, 0.092f),
            // Real chat messages containing "发送" must NEVER be dropped
            OcrTextLine("合同刚刚发送给你了，方便查收一下", 0.16f, 0.260f, 0.78f, 0.282f, PixelToneHint.OTHER_TINT),
            OcrTextLine("收到，我一会儿把修改版再发送过去", 0.24f, 0.360f, 0.88f, 0.382f, PixelToneHint.SELF_TINT),
            // Small right-aligned delivery receipts underneath self bubbles must be filtered
            OcrTextLine("已发送", 0.89f, 0.392f, 0.96f, 0.406f, PixelToneHint.UNKNOWN),
            OcrTextLine("Delivered", 0.84f, 0.480f, 0.96f, 0.494f, PixelToneHint.UNKNOWN),
            OcrTextLine("Read", 0.89f, 0.560f, 0.96f, 0.574f, PixelToneHint.UNKNOWN),
            OcrTextLine("Sent", 0.89f, 0.640f, 0.96f, 0.654f, PixelToneHint.UNKNOWN),
            OcrTextLine("已读", 0.90f, 0.720f, 0.96f, 0.734f, PixelToneHint.UNKNOWN),
            // Bottom input bar Send button must be filtered
            OcrTextLine("发送", 0.84f, 0.935f, 0.96f, 0.955f, PixelToneHint.UNKNOWN)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)
        assertEquals("合同刚刚发送给你了，方便查收一下", parsed.messages[0].text)
        assertEquals(MessageSpeaker.SELF, parsed.messages[1].speaker)
        assertEquals("收到，我一会儿把修改版再发送过去", parsed.messages[1].text)
        assertFalse(parsed.formattedTranscript.contains("已发送"))
        assertFalse(parsed.formattedTranscript.contains("Delivered"))
        assertFalse(parsed.formattedTranscript.contains("Read"))
        assertFalse(parsed.formattedTranscript.contains("Sent"))
        assertFalse(parsed.formattedTranscript.contains("已读"))
    }

    // =========================================================================
    // 4. Dating ScenarioPack & PromptBuilder Hard Constraints
    // =========================================================================

    @Test
    fun datingScenarioPackAndPrompts_enforceQuestionCapThreeSlotsCalibrationAntiDoubleTextAndCautionObedience() {
        val datingPack = BuiltInScenarioPacks.dating
        val guardrailsJoined = datingPack.guardrails.joinToString("\n")
        assertTrue(guardrailsJoined.contains("最多只允许 1 条以问句结尾"))
        assertTrue(guardrailsJoined.contains("3 槽位强制异构"))
        assertTrue(guardrailsJoined.contains("主动反问"))
        assertTrue(guardrailsJoined.contains("<= 20 字"))

        val judgeSystemPrompt = PromptBuilder.buildJudgeSystemPrompt(
            availableTones = datingPack.tones,
            scenarioPack = datingPack
        )
        assertTrue(judgeSystemPrompt.contains("末句归属防连发保护"))
        assertTrue(judgeSystemPrompt.contains("你刚抛出问题，建议先等对方回复，别连发追问"))
        assertTrue(judgeSystemPrompt.contains("主动反问校准"))
        assertTrue(judgeSystemPrompt.contains("正向互动信号"))

        val draftSystemPrompt = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = datingPack,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(draftSystemPrompt.contains("最高优先级硬禁令"))
        assertTrue(draftSystemPrompt.contains("末句为「[我]」未获回复防连发保护"))
        assertTrue(draftSystemPrompt.contains("最多只允许 1 条以问句结尾"))
        assertTrue(draftSystemPrompt.contains("3 槽位强制异构"))
        assertTrue(draftSystemPrompt.contains("槽位 1"))
        assertTrue(draftSystemPrompt.contains("槽位 2"))
        assertTrue(draftSystemPrompt.contains("槽位 3"))
        assertTrue(draftSystemPrompt.contains("<= 20 字"))

        val sampleJudge = JudgeResult(
            intent = "随口客套",
            confidence = 0.72f,
            subtext = "刚认识不久，先保持轻松节奏",
            risk = 7,
            riskReason = "别查户口，也别连环追问作息细节",
            pacing = "适度留白",
            recommendedTones = listOf("留白拉扯"),
            riskLabel = datingPack.judgeSchema.riskLabel
        )
        val draftUserPrompt = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = "[对方] 刚下班在路上",
            persona = PersonaProfile.defaults().first(),
            judge = sampleJudge,
            selectedTone = ToneStyle.defaults().first(),
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = datingPack,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(draftUserPrompt.contains("雷区硬禁令"))
        assertTrue(draftUserPrompt.contains("别查户口，也别连环追问作息细节"))
        assertTrue(draftUserPrompt.contains("高风险警戒"))
    }
}
