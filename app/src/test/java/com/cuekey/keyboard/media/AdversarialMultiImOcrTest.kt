package com.cuekey.keyboard.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 24-case Adversarial Real-World Multi-IM OCR Benchmark covering WeChat, Tinder, WhatsApp,
 * Xiaohongshu, Instagram, Feishu/Slack, structured cards, compound timestamps, double-bubble
 * separation, custom wallpaper fallback, and mixed text+image detection.
 */
class AdversarialMultiImOcrTest {

    data class BenchmarkCase(
        val id: String,
        val check: () -> Boolean
    )

    private fun allCases(): List<BenchmarkCase> = listOf(
        // 1. WeChat Red Packet structured card must NOT be misparsed as normal speech
        BenchmarkCase("wechat_red_packet_card") {
            val lines = listOf(
                OcrTextLine("林川", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("新年快乐呀", 0.16f, 0.220f, 0.46f, 0.246f, PixelToneHint.OTHER_TINT),
                OcrTextLine("恭喜发财，大吉大利", 0.22f, 0.290f, 0.60f, 0.314f, PixelToneHint.UNKNOWN),
                OcrTextLine("微信红包", 0.22f, 0.340f, 0.38f, 0.356f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.none { it.text.contains("微信红包") || it.text.contains("恭喜发财") } &&
                p.messages.any { it.text == "新年快乐呀" }
        },
        // 2. WeChat Transfer card filtered out
        BenchmarkCase("wechat_transfer_card") {
            val lines = listOf(
                OcrTextLine("林川", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("饭钱转你啦", 0.16f, 0.210f, 0.44f, 0.236f, PixelToneHint.OTHER_TINT),
                OcrTextLine("¥128.00", 0.22f, 0.280f, 0.44f, 0.304f, PixelToneHint.UNKNOWN),
                OcrTextLine("微信转账", 0.22f, 0.330f, 0.38f, 0.346f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.none { it.text.contains("微信转账") } &&
                p.messages.any { it.text == "饭钱转你啦" }
        },
        // 3. WeChat Voice/Video call status bubble normalized/filtered
        BenchmarkCase("wechat_call_status_noise") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("通话时长 18:20", 0.16f, 0.220f, 0.48f, 0.244f, PixelToneHint.OTHER_TINT),
                OcrTextLine("刚刚信号断了", 0.16f, 0.300f, 0.48f, 0.326f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "刚刚信号断了"
        },
        // 4. WeChat recall + "重新编辑" micro-link filtered
        BenchmarkCase("wechat_recall_and_reedit") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("你撤回了一条消息", 0.34f, 0.220f, 0.56f, 0.238f, PixelToneHint.UNKNOWN),
                OcrTextLine("重新编辑", 0.57f, 0.220f, 0.68f, 0.238f, PixelToneHint.UNKNOWN),
                OcrTextLine("没事啦，刚才发错群了", 0.38f, 0.290f, 0.84f, 0.316f, PixelToneHint.SELF_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && !p.formattedTranscript.contains("重新编辑")
        },
        // 5. Compound Chinese timestamp ("12月30日 周三 21:15") preserved as timestamp, not message
        BenchmarkCase("compound_chinese_timestamp") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("12月30日 周三 21:15", 0.33f, 0.180f, 0.67f, 0.198f, PixelToneHint.UNKNOWN),
                OcrTextLine("这周要不要去看展", 0.16f, 0.230f, 0.56f, 0.256f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.timestamps.contains("12月30日 周三 21:15") && p.messages.size == 1
        },
        // 6. Tinder match banner filtered out
        BenchmarkCase("tinder_match_banner_filtered") {
            val lines = listOf(
                OcrTextLine("Maya", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("YOU MATCHED WITH MAYA ON 12/28", 0.18f, 0.160f, 0.82f, 0.178f, PixelToneHint.UNKNOWN),
                OcrTextLine("Hey! Love your film photos", 0.14f, 0.240f, 0.68f, 0.266f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "Hey! Love your film photos"
        },
        // 7. WhatsApp inline bubble timestamp & checkmarks stripped ("14:32 ✓✓")
        BenchmarkCase("whatsapp_inline_timestamp_checkmarks") {
            val lines = listOf(
                OcrTextLine("Alex", 0.26f, 0.064f, 0.42f, 0.094f),
                OcrTextLine("See you at 7pm", 0.14f, 0.220f, 0.52f, 0.246f, PixelToneHint.OTHER_TINT),
                OcrTextLine("14:32 ✓✓", 0.72f, 0.338f, 0.86f, 0.352f, PixelToneHint.SELF_TINT),
                OcrTextLine("Sounds great, on my way", 0.36f, 0.310f, 0.84f, 0.336f, PixelToneHint.SELF_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 2 && p.messages.none { it.text.contains("✓") }
        },
        // 8. Consecutive short OTHER double-text bubbles NOT merged when separated by inter-bubble gap
        BenchmarkCase("consecutive_double_text_other_separated") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("算了", 0.16f, 0.240f, 0.26f, 0.262f, PixelToneHint.OTHER_TINT),
                // Typical WeChat inter-bubble vertical gap (~0.032) with heightRatio 0.022
                OcrTextLine("你先忙吧", 0.16f, 0.294f, 0.36f, 0.316f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 2 && p.messages[0].text == "算了" && p.messages[1].text == "你先忙吧"
        },
        // 9. Xiaohongshu / Instagram coral-pink & purple SELF bubbles classified as SELF_TINT
        BenchmarkCase("xiaohongshu_pink_and_ig_purple_self_bubbles") {
            val xhsCoral = BubbleToneClassifier.classifyRgb(255, 68, 92, isDarkCanvas = false, isRightAligned = true)
            val igPurple = BubbleToneClassifier.classifyRgb(118, 82, 245, isDarkCanvas = true, isRightAligned = true)
            val igPurpleDark = BubbleToneClassifier.classifyRgb(138, 75, 226, isDarkCanvas = false, isRightAligned = true)
            xhsCoral == PixelToneHint.SELF_TINT &&
                igPurple == PixelToneHint.SELF_TINT &&
                igPurpleDark == PixelToneHint.SELF_TINT
        },
        // 10. Mixed text + recent image bubble triggers needsVisualInspectionHint
        BenchmarkCase("mixed_text_plus_recent_image_bubble_hint") {
            val lines = listOf(
                OcrTextLine("林川", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("你看我今天拍的这张照片怎么样哈哈哈", 0.16f, 0.200f, 0.78f, 0.226f, PixelToneHint.OTHER_TINT),
                OcrTextLine("code_line_1 = foo()", 0.18f, 0.280f, 0.52f, 0.287f, PixelToneHint.UNKNOWN),
                OcrTextLine("code_line_2 = bar()", 0.18f, 0.292f, 0.52f, 0.299f, PixelToneHint.UNKNOWN),
                OcrTextLine("code_line_3 = baz()", 0.18f, 0.304f, 0.52f, 0.311f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.any { it.text == ChatScreenshotLayoutParser.IMAGE_PLACEHOLDER } &&
                p.hasRecentImageOrUncertainMedia
        },
        // 11. Custom photo wallpaper (high UNKNOWN tint ratio) flags uncertain background hint
        BenchmarkCase("custom_wallpaper_high_unknown_ratio_hint") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("今天天气真不错", 0.16f, 0.220f, 0.48f, 0.246f, PixelToneHint.UNKNOWN),
                OcrTextLine("出门散步了吗", 0.46f, 0.310f, 0.84f, 0.336f, PixelToneHint.UNKNOWN),
                OcrTextLine("刚走到江边", 0.16f, 0.400f, 0.42f, 0.426f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 3 &&
                p.messages[0].speaker == MessageSpeaker.OTHER &&
                p.messages[1].speaker == MessageSpeaker.SELF &&
                p.messages[2].speaker == MessageSpeaker.OTHER &&
                p.hasRecentImageOrUncertainMedia
        },
        // 12. WeChat "对方已拒绝" / "已取消" call status filtered
        BenchmarkCase("wechat_missed_call_filtered") {
            val lines = listOf(
                OcrTextLine("王总监", 0.42f, 0.064f, 0.58f, 0.094f),
                OcrTextLine("对方已拒绝", 0.60f, 0.240f, 0.84f, 0.264f, PixelToneHint.SELF_TINT),
                OcrTextLine("我在开会，晚点回你", 0.16f, 0.320f, 0.58f, 0.346f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "我在开会，晚点回你"
        },
        // 13. WeChat mini-program tag ("小程序") filtered
        BenchmarkCase("wechat_miniprogram_footer_filtered") {
            val lines = listOf(
                OcrTextLine("产品群(8)", 0.38f, 0.064f, 0.62f, 0.094f),
                OcrTextLine("帮我点下这个拼单", 0.16f, 0.220f, 0.52f, 0.246f, PixelToneHint.OTHER_TINT),
                OcrTextLine("小程序", 0.22f, 0.360f, 0.34f, 0.374f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.none { it.text == "小程序" } && p.messages.any { it.text == "帮我点下这个拼单" }
        },
        // 14. Group chat multiple speakers strictly isolated
        BenchmarkCase("group_chat_multi_speaker_isolation") {
            val lines = listOf(
                OcrTextLine("产品研发群(12)", 0.34f, 0.064f, 0.66f, 0.094f),
                OcrTextLine("张三", 0.16f, 0.180f, 0.25f, 0.197f, PixelToneHint.UNKNOWN),
                OcrTextLine("这个接口明天能联调吗", 0.16f, 0.205f, 0.62f, 0.231f, PixelToneHint.OTHER_TINT),
                OcrTextLine("李四", 0.16f, 0.268f, 0.25f, 0.285f, PixelToneHint.UNKNOWN),
                OcrTextLine("同问", 0.16f, 0.293f, 0.26f, 0.319f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.isGroupChat &&
                p.messages.size == 2 &&
                p.messages[0].senderName == "张三" &&
                p.messages[1].senderName == "李四"
        },
        // 15. Wide right green SELF bubble with short left-aligned wrapped tail
        BenchmarkCase("wide_self_bubble_short_tail") {
            val lines = listOf(
                OcrTextLine("林川", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("我刚刚把这份新版方案和截屏都整理好发你了你可以先", 0.185f, 0.280f, 0.80f, 0.304f, PixelToneHint.SELF_TINT),
                OcrTextLine("看看", 0.185f, 0.309f, 0.27f, 0.333f, PixelToneHint.SELF_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].speaker == MessageSpeaker.SELF
        },
        // 16. Right-aligned SELF bubble + attached gray quote bar folded cleanly
        BenchmarkCase("self_bubble_with_gray_quote_bar") {
            val lines = listOf(
                OcrTextLine("AI研发群(19)", 0.34f, 0.064f, 0.66f, 0.094f),
                OcrTextLine("明天上午十点准时评审", 0.34f, 0.320f, 0.84f, 0.346f, PixelToneHint.SELF_TINT),
                OcrTextLine("王总：评审时间定好了吗", 0.36f, 0.360f, 0.84f, 0.378f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].speaker == MessageSpeaker.SELF &&
                p.messages[0].text.contains("（引用：王总：评审时间定好了吗）")
        },
        // 17. Unread badge "(99+) 林晚" stripped cleanly to "林晚"
        BenchmarkCase("unread_badge_99plus_stripped") {
            val lines = listOf(
                OcrTextLine("(99+) 林晚", 0.22f, 0.064f, 0.58f, 0.094f),
                OcrTextLine("在干嘛呢", 0.16f, 0.240f, 0.38f, 0.266f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.detectedContactName == "林晚" && p.messages.size == 1
        },
        // 18. Own CueKey IME open in screenshot auto-cropped cleanly
        BenchmarkCase("own_ime_visible_auto_cropped") {
            val lines = listOf(
                OcrTextLine("林晚", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("周六去看展吧", 0.16f, 0.260f, 0.46f, 0.286f, PixelToneHint.OTHER_TINT),
                OcrTextLine("回消息", 0.04f, 0.550f, 0.14f, 0.574f),
                OcrTextLine("读截图", 0.10f, 0.620f, 0.24f, 0.644f),
                OcrTextLine("读剪贴板", 0.55f, 0.620f, 0.72f, 0.644f)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "周六去看展吧"
        },
        // 19. Bottom-most Tinder dark-mode reply at y=0.89 preserved
        BenchmarkCase("tinder_dark_bottom_reply_preserved") {
            val lines = listOf(
                OcrTextLine("陈默", 0.24f, 0.075f, 0.35f, 0.090f),
                OcrTextLine("周末新开的咖啡馆去过吗", 0.30f, 0.785f, 0.94f, 0.802f, PixelToneHint.SELF_TINT),
                OcrTextLine("已发送", 0.90f, 0.848f, 0.96f, 0.861f, PixelToneHint.UNKNOWN),
                OcrTextLine("还没去过", 0.15f, 0.888f, 0.28f, 0.901f, PixelToneHint.OTHER_TINT),
                OcrTextLine("信息...", 0.14f, 0.940f, 0.22f, 0.956f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 2 && p.messages.last().text == "还没去过"
        },
        // 20. Non-chat Android Settings page rejected cleanly
        BenchmarkCase("android_settings_page_rejected") {
            val lines = listOf(
                OcrTextLine("设置", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("WLAN", 0.14f, 0.180f, 0.30f, 0.206f),
                OcrTextLine("蓝牙", 0.14f, 0.250f, 0.28f, 0.276f),
                OcrTextLine("通知", 0.14f, 0.320f, 0.28f, 0.346f),
                OcrTextLine("电池", 0.14f, 0.390f, 0.28f, 0.416f)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.isEmpty() && p.looksLikeImageHeavy
        },
        // 21. Cross-day timestamps preserved and prevent false bubble merge
        BenchmarkCase("cross_day_timestamps_prevent_merge") {
            val lines = listOf(
                OcrTextLine("林川", 0.44f, 0.064f, 0.56f, 0.094f),
                OcrTextLine("昨天 23:40", 0.40f, 0.160f, 0.60f, 0.180f),
                OcrTextLine("明天一早去医院", 0.16f, 0.205f, 0.52f, 0.231f, PixelToneHint.OTHER_TINT),
                OcrTextLine("上午 7:11", 0.41f, 0.252f, 0.59f, 0.272f),
                OcrTextLine("到了吗", 0.16f, 0.285f, 0.34f, 0.311f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.timestamps.size == 2 && p.messages.size == 2
        },
        // 22. English system notice "Messages and calls are end-to-end encrypted" filtered
        BenchmarkCase("whatsapp_e2e_encryption_notice_filtered") {
            val lines = listOf(
                OcrTextLine("Sarah", 0.28f, 0.064f, 0.44f, 0.094f),
                OcrTextLine("Messages and calls are end-to-end encrypted", 0.14f, 0.160f, 0.86f, 0.182f, PixelToneHint.UNKNOWN),
                OcrTextLine("Hey, are we still on for lunch?", 0.14f, 0.240f, 0.72f, 0.266f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "Hey, are we still on for lunch?"
        },
        // 23. WeChat "修改群名为" / "移出群聊" system notice filtered
        BenchmarkCase("wechat_group_rename_system_notice_filtered") {
            val lines = listOf(
                OcrTextLine("周末局(6)", 0.38f, 0.064f, 0.62f, 0.094f),
                OcrTextLine("林川修改群名为“周六露营”", 0.22f, 0.180f, 0.78f, 0.198f, PixelToneHint.UNKNOWN),
                OcrTextLine("大家几点出发", 0.16f, 0.240f, 0.46f, 0.266f, PixelToneHint.OTHER_TINT)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "大家几点出发"
        },
        // 24. English message containing "Send" inside sentence NOT dropped
        BenchmarkCase("english_send_in_sentence_preserved") {
            val lines = listOf(
                OcrTextLine("David", 0.28f, 0.064f, 0.44f, 0.094f),
                OcrTextLine("Can you send me the deck before 5pm?", 0.14f, 0.240f, 0.78f, 0.266f, PixelToneHint.OTHER_TINT),
                OcrTextLine("Send", 0.84f, 0.940f, 0.96f, 0.958f, PixelToneHint.UNKNOWN)
            )
            val p = ChatScreenshotLayoutParser.parse(lines)
            p.messages.size == 1 && p.messages[0].text == "Can you send me the deck before 5pm?"
        }
    )

    @Test
    fun adversarialMultiImOcrBenchmark_24of24Pass() {
        val cases = allCases()
        val failed = cases.filter { !it.check() }.map { it.id }
        val passedCount = cases.size - failed.size
        println("ADVERSARIAL_OCR_BENCHMARK: $passedCount/${cases.size} (${passedCount * 100 / cases.size}%) failed=$failed")
        assertEquals("Adversarial OCR cases failed: $failed", emptyList<String>(), failed)
    }
}
