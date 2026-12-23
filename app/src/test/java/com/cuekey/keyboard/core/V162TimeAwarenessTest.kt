package com.cuekey.keyboard.core

import com.cuekey.keyboard.media.ChatScreenshotLayoutParser
import com.cuekey.keyboard.media.MessageSpeaker
import com.cuekey.keyboard.media.OcrTextLine
import com.cuekey.keyboard.media.PixelToneHint
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Clock
import java.time.ZoneId
import java.time.ZonedDateTime

class V162TimeAwarenessTest {

    private val morningTime: ZonedDateTime = ZonedDateTime.of(
        2026, 12, 24, 7, 16, 0, 0, ZoneId.of("Asia/Shanghai")
    )

    @Test
    fun parser_preservesChatTimestampsInChronologicalOrderWhileFilteringSystemNotices() {
        val lines = listOf(
            // Status bar
            OcrTextLine("07:13", 0.05f, 0.01f, 0.16f, 0.032f),
            // Header
            OcrTextLine("<", 0.03f, 0.064f, 0.065f, 0.094f),
            OcrTextLine("林晚", 0.43f, 0.064f, 0.57f, 0.096f),
            // Non-time system notice -> must still be filtered
            OcrTextLine("你已添加了林晚，现在可以开始聊天了", 0.22f, 0.14f, 0.78f, 0.162f),
            // Yesterday evening timestamp -> preserved
            OcrTextLine("昨天 23:40", 0.40f, 0.18f, 0.60f, 0.202f),
            OcrTextLine("明天一早还要带外婆去医院复查", 0.16f, 0.23f, 0.76f, 0.262f, PixelToneHint.OTHER_TINT),
            // Midnight timestamp -> preserved and prevents merging across bubbles
            OcrTextLine("00:14", 0.44f, 0.30f, 0.56f, 0.322f),
            OcrTextLine("行李还没收拾完，好困", 0.16f, 0.35f, 0.70f, 0.382f, PixelToneHint.OTHER_TINT),
            // AM/PM format timestamp -> preserved
            OcrTextLine("AM2:24", 0.42f, 0.42f, 0.58f, 0.442f),
            OcrTextLine("你睡了吗", 0.16f, 0.47f, 0.40f, 0.502f, PixelToneHint.OTHER_TINT),
            // Another system notice -> filtered
            OcrTextLine("对方撤回了一条消息", 0.34f, 0.53f, 0.66f, 0.552f)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals("林晚", parsed.detectedContactName)
        assertEquals(3, parsed.messages.size)
        assertEquals(listOf("昨天 23:40", "00:14", "AM2:24"), parsed.timestamps)
        assertEquals(MessageSpeaker.OTHER, parsed.messages[0].speaker)

        val transcript = parsed.formattedTranscript
        assertFalse(transcript.contains("现在可以开始聊天了"))
        assertFalse(transcript.contains("撤回了一条消息"))

        val idxTs1 = transcript.indexOf("[时间: 昨天 23:40]")
        val idxMsg1 = transcript.indexOf("[对方] 明天一早还要带外婆去医院复查")
        val idxTs2 = transcript.indexOf("[时间: 00:14]")
        val idxMsg2 = transcript.indexOf("[对方] 行李还没收拾完，好困")
        val idxTs3 = transcript.indexOf("[时间: AM2:24]")
        val idxMsg3 = transcript.indexOf("[对方] 你睡了吗")

        assertTrue("Expected ordered timeline in:\n$transcript", idxTs1 in 0 until idxMsg1)
        assertTrue(idxMsg1 < idxTs2 && idxTs2 < idxMsg2)
        assertTrue(idxMsg2 < idxTs3 && idxTs3 < idxMsg3)
    }

    @Test
    fun parser_preservesDiverseChineseTimestampFormats() {
        val lines = listOf(
            OcrTextLine("郑龙", 0.43f, 0.064f, 0.57f, 0.096f),
            OcrTextLine("前天 18:20", 0.40f, 0.18f, 0.60f, 0.20f),
            OcrTextLine("先约一下这周看房时间", 0.16f, 0.23f, 0.72f, 0.26f, PixelToneHint.OTHER_TINT),
            OcrTextLine("周三 21:00", 0.40f, 0.30f, 0.60f, 0.32f),
            OcrTextLine("周四上午十点可以", 0.36f, 0.35f, 0.84f, 0.38f, PixelToneHint.SELF_TINT),
            OcrTextLine("12月23日", 0.42f, 0.42f, 0.58f, 0.44f),
            OcrTextLine("没问题就这么定", 0.16f, 0.47f, 0.62f, 0.50f, PixelToneHint.OTHER_TINT)
        )

        val parsed = ChatScreenshotLayoutParser.parse(lines)
        assertEquals(listOf("前天 18:20", "周三 21:00", "12月23日"), parsed.timestamps)
        assertTrue(parsed.formattedTranscript.contains("[时间: 前天 18:20]"))
        assertTrue(parsed.formattedTranscript.contains("[时间: 周三 21:00]"))
        assertTrue(parsed.formattedTranscript.contains("[时间: 12月23日]"))
    }

    @Test
    fun timeContextProvider_formatsAnchorAndPeriodsDeterministically() {
        val anchor = TimeContextProvider.anchor(morningTime)
        assertEquals("2026-12-24", anchor.dateIso)
        assertEquals("周四", anchor.weekdayZh)
        assertEquals("07:16", anchor.timeHm)
        assertEquals("早上", anchor.periodZh)
        assertEquals("12月23日", anchor.yesterdayMonthDay)
        assertEquals("12月25日", anchor.tomorrowMonthDay)

        val header = anchor.formatPromptHeader()
        assertTrue(header.contains("当前真实时间：2026-12-24（周四）07:16"))
        assertTrue(header.contains("当前时段：早上"))
        assertTrue(header.contains("昨天=12月23日（周三）"))

        assertEquals("凌晨", TimeContextProvider.resolvePeriodZh(2, 30))
        assertEquals("早上", TimeContextProvider.resolvePeriodZh(7, 16))
        assertEquals("上午", TimeContextProvider.resolvePeriodZh(10, 0))
        assertEquals("中午", TimeContextProvider.resolvePeriodZh(12, 15))
        assertEquals("下午", TimeContextProvider.resolvePeriodZh(15, 30))
        assertEquals("傍晚", TimeContextProvider.resolvePeriodZh(18, 10))
        assertEquals("晚上", TimeContextProvider.resolvePeriodZh(20, 45))
        assertEquals("深夜", TimeContextProvider.resolvePeriodZh(23, 40))
    }

    @Test
    fun promptBuilderAndAskAi_injectFixedClockAnchorAndRelativeDateRules() {
        val pack = BuiltInScenarioPacks.dating
        val persona = PersonaProfile.defaults()[1]
        val context = "[时间: 昨天 23:40]\n[对方] 明天一早带外婆去医院，行李也没收拾完"

        val judgeSys = PromptBuilder.buildJudgeSystemPrompt(pack.tones, pack)
        assertTrue(judgeSys.contains("跨天相对日期换算"))
        assertTrue(judgeSys.contains("当前时段一致"))
        assertTrue(judgeSys.contains("绝对日期"))

        val judgeUser = PromptBuilder.buildJudgeUserPrompt(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = context,
            persona = persona,
            now = morningTime
        )
        assertTrue(judgeUser.contains("当前真实时间：2026-12-24（周四）07:16，当前时段：早上"))
        assertTrue(judgeUser.contains("[时间: 昨天 23:40]"))

        val draftSys = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = pack
        )
        assertTrue(draftSys.contains("真实时间与跨天换算硬规则"))
        assertTrue(draftSys.contains("大晚上"))

        val dummyJudge = JudgeResult(
            intent = "认真分享",
            confidence = 0.9f,
            subtext = "今早要带外婆去医院且昨晚没收拾完行李",
            risk = 2,
            riskReason = "别再用昨晚语境",
            pacing = "平缓接话",
            recommendedTones = listOf("情绪承接")
        )
        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = context,
            persona = persona,
            judge = dummyJudge,
            selectedTone = pack.tones.first(),
            now = morningTime
        )
        assertTrue(draftUser.contains("当前真实时间：2026-12-24（周四）07:16，当前时段：早上"))
        assertTrue(draftUser.contains("当前是「12月24日 早上（07:16）」"))

        val draftCheckUser = PromptBuilder.buildJudgeUserPrompt(
            mode = AssistMode.DRAFT_CHECK,
            contextText = "大晚上还在收拾行李，明天带外婆去医院注意休息",
            persona = persona,
            now = morningTime
        )
        assertTrue(draftCheckUser.contains("时间词是否与当前真实时段冲突"))

        val askSys = AskAiSession.buildSystemPrompt(now = morningTime)
        assertTrue(askSys.contains("当前真实时间：2026-12-24（周四）07:16，当前时段：早上"))
        assertTrue(askSys.contains("跨天相对日期换算"))
    }

    @Test
    fun liveCrossDayMorningReply_resolvesYesterdayTomorrowToTodayAndAvoidsNightPhrasing() = runTest {
        val apiKey = System.getenv("SILICONFLOW_API_KEY").orEmpty()
        assumeTrue("Skipping live test unless SILICONFLOW_API_KEY env var is set", apiKey.isNotBlank())

        val fixedClock = Clock.fixed(morningTime.toInstant(), ZoneId.of("Asia/Shanghai"))
        val pipeline = JudgeDraftPipeline(AiApiClient(), JudgeCache(), clock = fixedClock)
        val context = """
聊天对象：林晚
[时间: 昨天 23:40]
[对方] 明天一早带外婆去医院，刚刚还在收拾行李没收拾完，好累
[时间: 00:14]
[对方] 先睡了明天还要早起
""".trimIndent()

        val response = pipeline.execute(
            mode = AssistMode.SCREENSHOT_REPLY,
            contextText = context,
            persona = PersonaProfile.defaults()[1],
            tones = BuiltInScenarioPacks.dating.tones,
            config = AiConfig(),
            apiKey = apiKey,
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = BuiltInScenarioPacks.dating,
            forceRefreshJudge = true
        )

        assertTrue(response.candidates.isNotEmpty())
        val combined = response.candidates.joinToString("\n") { it.text }
        assertFalse("Morning reply must NOT say 大晚上:\n$combined", combined.contains("大晚上"))
        assertFalse("Morning reply must NOT say 明天带外婆/明天陪外婆:\n$combined", combined.contains("明天带外婆") || combined.contains("明天陪外婆"))
        assertFalse("Morning reply must NOT say 早点睡:\n$combined", combined.contains("早点睡"))
    }
}
