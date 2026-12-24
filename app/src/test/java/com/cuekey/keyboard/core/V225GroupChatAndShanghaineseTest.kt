package com.cuekey.keyboard.core

import com.cuekey.keyboard.media.ChatScreenshotLayoutParser
import com.cuekey.keyboard.media.MessageSpeaker
import com.cuekey.keyboard.media.OcrTextLine
import com.cuekey.keyboard.media.PixelToneHint
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V225GroupChatAndShanghaineseTest {

    // =========================================================================
    // 1. Enterprise Group Chat Nickname, Multi-Speaker Isolation & Tiny Image Text
    // =========================================================================

    @Test
    fun parseEnterpriseGroupChat_separatesMemberATextAndImageFromMemberBAndIgnoresFileCardHeader() {
        // Synthetic 4-person enterprise group chat (anonymized names & synthetic placeholder text):
        // - Top bar has a 13-char group name with count suffix "(4)" at y=0.066..0.083
        // - Earlier file card subtitle "393.3 KB 未下载" sits right below the nav bar at y=0.098..0.112
        // - Member A (14-char WeCom nickname with space & @company suffix) sends a 2-line complaint + dense tiny-font image
        // - Member B (2-char short nickname) replies only "感受了"
        val lines = listOf(
            // System status bar
            OcrTextLine("18:35", 0.04f, 0.020f, 0.14f, 0.034f),
            OcrTextLine("5G 34%", 0.80f, 0.020f, 0.95f, 0.034f),
            // Top bar nav row (y=0.066..0.083)
            OcrTextLine("<", 0.038f, 0.068f, 0.060f, 0.082f),
            OcrTextLine("249", 0.075f, 0.068f, 0.145f, 0.082f),
            OcrTextLine("Project Alpha(4)", 0.348f, 0.0665f, 0.640f, 0.0825f),
            OcrTextLine("...", 0.910f, 0.072f, 0.958f, 0.078f),
            // Earlier file card subtitle exposed right below top bar after keyboard hides
            OcrTextLine("393.3 KB 未下载", 0.240f, 0.098f, 0.560f, 0.112f, PixelToneHint.OTHER_TINT),
            // Centered timestamp
            OcrTextLine("18:34", 0.460f, 0.148f, 0.540f, 0.160f),
            // Member A (14 chars, WeCom style with space + @company) + 2-line text bubble
            OcrTextLine("陈明 Alex@示例科技", 0.141f, 0.186f, 0.421f, 0.197f, PixelToneHint.UNKNOWN),
            OcrTextLine("不看不知道，这个接口原来问题这么多", 0.164f, 0.2145f, 0.797f, 0.2310f, PixelToneHint.OTHER_TINT),
            OcrTextLine("太离谱了", 0.163f, 0.2375f, 0.233f, 0.2520f, PixelToneHint.OTHER_TINT),
            // Member A sends a dense small-font screenshot image (heightRatio ~ 0.0038 << 0.50 * 0.0155)
            OcrTextLine("陈明 Alex@示例科技", 0.141f, 0.279f, 0.421f, 0.290f, PixelToneHint.UNKNOWN),
            OcrTextLine("1. mock_config_line_alpha demo_flag=true", 0.176f, 0.300f, 0.599f, 0.304f, PixelToneHint.UNKNOWN),
            OcrTextLine("2. mock_handler_beta timeout_ms=3000", 0.188f, 0.312f, 0.608f, 0.316f, PixelToneHint.UNKNOWN),
            OcrTextLine("3. mock_service_gamma retry_limit=0", 0.188f, 0.324f, 0.620f, 0.328f, PixelToneHint.UNKNOWN),
            OcrTextLine("4. mock_stream_delta jsonrpc_stub", 0.188f, 0.336f, 0.613f, 0.340f, PixelToneHint.UNKNOWN),
            OcrTextLine("5. mock_worker_epsilon queue_depth=99", 0.188f, 0.348f, 0.586f, 0.352f, PixelToneHint.UNKNOWN),
            // Member B (2-char short nickname) + brief reaction bubble
            OcrTextLine("老周", 0.142f, 0.415f, 0.190f, 0.424f, PixelToneHint.UNKNOWN),
            OcrTextLine("感受了", 0.163f, 0.443f, 0.268f, 0.458f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)

        // Header must extract the 13-char group name, NEVER the file card status text
        assertEquals("Project Alpha", parsed.detectedContactName)
        assertTrue(parsed.isGroupChat)
        assertFalse(parsed.formattedTranscript.contains("393.3 KB"))
        assertFalse(parsed.formattedTranscript.contains("未下载"))

        // Exactly 3 chat messages after isolating the dense tiny-font image (file card at y=0.098..0.112 is NOT header;
        // if it enters chat lines below cutoff, it must not merge into Member A or Member B)
        val memberAMsgs = parsed.messages.filter { it.senderName == "陈明 Alex@示例科技" }
        val memberBMsgs = parsed.messages.filter { it.senderName == "老周" }

        assertEquals(
            "Member A should own both the text complaint and the isolated image; transcript=\n${parsed.formattedTranscript}",
            2,
            memberAMsgs.size
        )
        assertEquals("不看不知道，这个接口原来问题这么多太离谱了", memberAMsgs[0].text)
        assertEquals(ChatScreenshotLayoutParser.IMAGE_PLACEHOLDER, memberAMsgs[1].text)

        assertEquals("Member B should own only the brief reaction", 1, memberBMsgs.size)
        assertEquals("感受了", memberBMsgs[0].text)

        // None of the tiny embedded image OCR tokens may leak into the formatted transcript
        assertFalse(parsed.formattedTranscript.contains("mock_config_line_alpha"))
        assertFalse(parsed.formattedTranscript.contains("jsonrpc_stub"))
        assertTrue(parsed.formattedTranscript.contains("[对方·陈明 Alex@示例科技] 不看不知道，这个接口原来问题这么多太离谱了"))
        assertTrue(parsed.formattedTranscript.contains("[对方·陈明 Alex@示例科技] [图片]"))
        assertTrue(parsed.formattedTranscript.contains("[对方·老周] 感受了"))
    }

    @Test
    fun parseGroupChat_handlesLongEnterpriseNicknameInLightModeAndTightVerticalSpacing() {
        // Light mode where both canvas (#EDEDED) and bubble (#FFFFFF) classify as OTHER_TINT,
        // and nickname is up to 24 chars / width 0.50f
        val lines = listOf(
            OcrTextLine("前端联调协作小组 (8)", 0.28f, 0.064f, 0.72f, 0.088f, PixelToneHint.OTHER_TINT),
            OcrTextLine("林晓明 Kevin@示例云服务科技", 0.14f, 0.200f, 0.64f, 0.212f, PixelToneHint.OTHER_TINT),
            OcrTextLine("这个版本今天能先发测试包吗", 0.16f, 0.228f, 0.74f, 0.246f, PixelToneHint.OTHER_TINT),
            // Next speaker nickname tightly spaced (gap=0.018f <= 0.022f) below previous bubble must NOT be swallowed
            OcrTextLine("阿哲", 0.14f, 0.264f, 0.20f, 0.275f, PixelToneHint.UNKNOWN),
            OcrTextLine("马上好", 0.16f, 0.290f, 0.29f, 0.308f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("前端联调协作小组", parsed.detectedContactName)
        assertEquals(2, parsed.messages.size)
        assertEquals("林晓明 Kevin@示例云服务科技", parsed.messages[0].senderName)
        assertEquals("这个版本今天能先发测试包吗", parsed.messages[0].text)
        assertEquals("阿哲", parsed.messages[1].senderName)
        assertEquals("马上好", parsed.messages[1].text)
    }

    // =========================================================================
    // 2. Relative Font-Height Tiny Image Block Isolation
    // =========================================================================

    @Test
    fun parseDenseTinyImageText_collapsesEvenWhenTinyLinesOutnumberNormalBubblesAndFlagsPureImageHeavy() {
        // Even with 10 tiny lines (0.004) vs 1 normal text line (0.016), reference body height stays ~0.016
        val tinyLines = (0 until 10).map { idx ->
            val top = 0.260f + idx * 0.007f
            OcrTextLine(
                text = "tiny_log_entry_$idx payload_value_${idx * 10}",
                leftRatio = 0.18f,
                topRatio = top,
                rightRatio = 0.62f,
                bottomRatio = top + 0.004f,
                pixelToneHint = PixelToneHint.OTHER_TINT // white/gray image card background
            )
        }
        val lines = buildList {
            add(OcrTextLine("测试群 (3)", 0.38f, 0.064f, 0.62f, 0.084f))
            add(OcrTextLine("小陈", 0.14f, 0.236f, 0.21f, 0.247f, PixelToneHint.UNKNOWN))
            addAll(tinyLines)
            add(OcrTextLine("小李", 0.14f, 0.400f, 0.21f, 0.411f, PixelToneHint.UNKNOWN))
            add(OcrTextLine("收到我看下", 0.16f, 0.425f, 0.42f, 0.442f, PixelToneHint.OTHER_TINT))
        }

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(2, parsed.messages.size)
        assertEquals("小陈", parsed.messages[0].senderName)
        assertEquals(ChatScreenshotLayoutParser.IMAGE_PLACEHOLDER, parsed.messages[0].text)
        assertEquals("小李", parsed.messages[1].senderName)
        assertEquals("收到我看下", parsed.messages[1].text)
        assertFalse(parsed.formattedTranscript.contains("tiny_log_entry"))
        // Only "收到我看下" (5 chars) counts toward totalCharCount -> image-heavy flag triggers cleanly
        assertEquals(5, parsed.totalCharCount)
        assertTrue(parsed.looksLikeImageHeavy)
    }

    // =========================================================================
    // 3. Header Band Tightening & File Status Noise Filtering
    // =========================================================================

    @Test
    fun parseHeader_filtersFileSizeAndDownloadStatusNoiseAndAllowsLongerGroupTitles() {
        val noiseSamples = listOf(
            "393.3 KB 未下载",
            "12.5MB 已下载",
            "2.1 GB 已过期",
            "文件未下载",
            "查看原图"
        )
        for (noise in noiseSamples) {
            val onlyNoiseInHeader = listOf(
                OcrTextLine(noise, 0.30f, 0.070f, 0.68f, 0.088f),
                OcrTextLine("下午三点同步一下进度", 0.16f, 0.24f, 0.72f, 0.265f, PixelToneHint.OTHER_TINT)
            )
            val parsed = ChatScreenshotLayoutParser.parse(onlyNoiseInHeader)
            assertNull("File/download status '$noise' must never become detectedContactName", parsed.detectedContactName)
        }

        // Real 18-char group title in core nav band (0.066..0.084) must beat short chat line sitting at y=0.112
        val realGroupVsChatTop = listOf(
            OcrTextLine("<", 0.035f, 0.068f, 0.060f, 0.084f),
            OcrTextLine("产品技术架构评审讨论组 (16)", 0.24f, 0.066f, 0.76f, 0.085f),
            OcrTextLine("好的收到", 0.35f, 0.112f, 0.58f, 0.130f, PixelToneHint.OTHER_TINT),
            OcrTextLine("我们先把接口文档对齐一下", 0.16f, 0.22f, 0.74f, 0.245f, PixelToneHint.OTHER_TINT)
        )
        val parsedGroup = ChatScreenshotLayoutParser.parse(realGroupVsChatTop)
        assertEquals("产品技术架构评审讨论组", parsedGroup.detectedContactName)
        assertTrue(parsedGroup.isGroupChat)

        // Legitimate group names containing "MB" without a numeric file size (e.g. "MBTI交流群") must NOT be filtered
        val mbtiGroup = listOf(
            OcrTextLine("MBTI交流群 (20)", 0.32f, 0.066f, 0.68f, 0.086f),
            OcrTextLine("大家周末有什么安排", 0.16f, 0.24f, 0.68f, 0.265f, PixelToneHint.OTHER_TINT)
        )
        assertEquals("MBTI交流群", ChatScreenshotLayoutParser.parse(mbtiGroup).detectedContactName)
    }

    // =========================================================================
    // 4. PromptBuilder Group Multi-Speaker Isolation & Modern WeChat ZH_SH Rules
    // =========================================================================

    @Test
    fun promptBuilder_enforcesGroupMultiSpeakerIsolationInJudgeAndDraft() {
        val pack = BuiltInScenarioPacks.friends

        val judgeSystem = PromptBuilder.buildJudgeSystemPrompt(
            availableTones = pack.tones,
            scenarioPack = pack,
            uiLanguage = AppLanguage.ZH_CN
        )
        assertTrue(judgeSystem.contains("群聊多发言人"))
        assertTrue(judgeSystem.contains("[对方·A]") && judgeSystem.contains("[对方·B]"))
        assertTrue(judgeSystem.contains("严禁把成员 A 发的吐槽"))

        val draftSystem = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.AUTO,
            uiLanguage = AppLanguage.ZH_CN
        )
        assertTrue(draftSystem.contains("群聊多发言人"))
        assertTrue(draftSystem.contains("[对方·A]") && draftSystem.contains("[对方·B]"))
        assertTrue(draftSystem.contains("严禁把成员 A 发的吐槽"))
    }

    @Test
    fun zhShPromptInstructionAndVoicePolish_useModernWeChatSpokenLexiconBanDictionaryWordsAndHave6Examples() {
        val instruction = ReplyLanguage.ZH_SH.promptInstruction

        // Modern natural WeChat Shanghainese phrases & particles
        val modernPhrases = listOf(
            "勿大灵光", "勿来三", "一般般",
            "今朝夜里吃啥好呀", "夜里厢吃点啥",
            "迭个", "晓得了", "蛮好额", "勿要紧",
            "伐 / 啦 / 呀 / 嘛"
        )
        for (phrase in modernPhrases) {
            assertTrue("ZH_SH instruction should contain modern phrase '$phrase'", instruction.contains(phrase))
        }

        // Explicit bans on obscure dialect dictionary characters & literal calques
        assertTrue(instruction.contains("禁用「搿个」「勿哪能」「夜到」「呢」"))

        // Must contain 6 positive/negative contrast pairs
        val negCount = Regex("❌").findAll(instruction).count()
        val posCount = Regex("✅").findAll(instruction).count()
        assertTrue("Expected at least 6 negative examples, found $negCount", negCount >= 6)
        assertTrue("Expected at least 6 positive examples, found $posCount", posCount >= 6)

        // None of the ✅ positive examples may use banned tokens ("搿个", "勿哪能", "夜到", "呢")
        val positiveMatches = Regex("✅「([^」]+)」").findAll(instruction).map { it.groupValues[1] }.toList()
        assertEquals(6, positiveMatches.size)
        val bannedTokens = listOf("搿个", "勿哪能", "夜到", "呢")
        for (pos in positiveMatches) {
            for (banned in bannedTokens) {
                assertFalse("Positive example '$pos' must not use banned token '$banned'", pos.contains(banned))
            }
        }

        // Voice polish system prompt reinforces modern WeChat ZH_SH bans & examples
        val voiceSystem = PromptBuilder.buildVoicePolishSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = BuiltInScenarioPacks.friends,
            replyLanguage = ReplyLanguage.ZH_SH,
            uiLanguage = AppLanguage.ZH_CN,
            requireBackTranslation = true
        )
        assertTrue(voiceSystem.contains("今朝夜里吃啥好呀"))
        assertTrue(voiceSystem.contains("夜里厢吃点啥"))
        assertTrue(voiceSystem.contains("禁用「搿个」「勿哪能」「夜到」「呢」"))
    }
}
