package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class V211DeAiStyleTest {

    @Test
    fun informalSanitizerStripsTrailingChinesePeriodWhilePreservingQuestionsAndFormalPacks() {
        // Friends & Dating: strip trailing Chinese full stop '。'
        assertEquals(
            "你出算力我就写",
            CandidateSanitizer.cleanReplyText("你出算力我就写。", BuiltInScenarioPacks.ID_FRIENDS)
        )
        assertEquals(
            "周中晚上去人少点",
            CandidateSanitizer.cleanReplyText("周中晚上去人少点。", BuiltInScenarioPacks.ID_DATING)
        )
        // Preserve question marks & semantic punctuation in informal mode
        assertEquals(
            "甲方又半夜发癫了？",
            CandidateSanitizer.cleanReplyText("甲方又半夜发癫了？", BuiltInScenarioPacks.ID_FRIENDS)
        )
        // Workplace & Lawyer & Nutritionist: preserve formal period
        assertEquals(
            "明天 11 点前给到联调地址。",
            CandidateSanitizer.cleanReplyText("明天 11 点前给到联调地址。", BuiltInScenarioPacks.ID_WORKPLACE)
        )
        assertEquals(
            "建议先核对合同第 5 条。",
            CandidateSanitizer.cleanReplyText("建议先核对合同第 5 条。", BuiltInScenarioPacks.ID_LAWYER)
        )
        // JSON batch parsing also respects scenarioPackId for both single & split-two segments
        val rawJson = """
            {
              "candidates": [
                {"text": "先把需求文档交了。", "fitScore": 94, "angle": "反将一军"},
                {"text": "别捧杀。\n我连需求都没看。", "segments": ["别捧杀。", "我连需求都没看。"], "fitScore": 90, "angle": "轻自嘲"}
              ]
            }
        """.trimIndent()
        val cleaned = CandidateSanitizer.parseAndClean(
            rawContent = rawJson,
            scenarioPackId = BuiltInScenarioPacks.ID_FRIENDS
        )
        assertEquals(2, cleaned.size)
        assertEquals("先把需求文档交了", cleaned[0].text)
        assertEquals(listOf("别捧杀", "我连需求都没看"), cleaned[1].segments)
        assertFalse(cleaned[1].text.endsWith("。"))
    }

    @Test
    fun draftSystemPromptContainsAllSevenDeAiHardRulesAndFewShots() {
        val friendsPrompt = PromptBuilder.buildDraftSystemPrompt(
            scenarioPack = BuiltInScenarioPacks.friends,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(friendsPrompt.contains("先锁死主语、人称与立场"))
        assertTrue(friendsPrompt.contains("零 Parroting"))
        assertTrue(friendsPrompt.contains("强制单拍输出"))
        assertTrue(friendsPrompt.contains("4～18 字"))
        assertTrue(friendsPrompt.contains("句尾严禁加中文实心句号"))
        assertTrue(friendsPrompt.contains("蹲个链接"))
        assertTrue(friendsPrompt.contains("别到时候又鸽了"))
        assertTrue(friendsPrompt.contains("明天复刻后天开源@Jiaqi"))
        assertTrue(friendsPrompt.contains("你出算力我就写"))

        val datingPrompt = PromptBuilder.buildDraftSystemPrompt(
            scenarioPack = BuiltInScenarioPacks.dating,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(datingPrompt.contains("10～25 字"))
        assertTrue(datingPrompt.contains("句尾严禁加中文实心句号"))

        val workplacePrompt = PromptBuilder.buildDraftSystemPrompt(
            scenarioPack = BuiltInScenarioPacks.workplace,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(workplacePrompt.contains("12～35 字"))
        assertTrue(workplacePrompt.contains("没问题收到"))
    }

    @Test
    fun liveSiliconFlowDeAiMentionCaseNoParrotingNoClichésNoTrailingPeriod() = runBlocking {
        val env = loadLocalDotEnv()
        val apiKey = env["SILICONFLOW_API_KEY"].orEmpty()
        assumeTrue("Skipping live test when local .env SILICONFLOW_API_KEY is absent", apiKey.isNotBlank())

        val config = AiConfig(
            baseUrl = env["SILICONFLOW_BASE_URL"] ?: AiConfig.DEFAULT_SILICONFLOW_BASE_URL,
            textModel = env["SILICONFLOW_TEXT_MODEL"] ?: AiConfig.DEFAULT_TEXT_MODEL,
            appLanguage = AppLanguage.ZH_CN,
            replyLanguage = ReplyLanguage.ZH
        )
        val pipeline = JudgeDraftPipeline(AiApiClient())
        val response = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "[对方] 明天复刻后天开源@Jiaqi",
            persona = PersonaProfile.defaults().first(), // 默认朋友
            tones = BuiltInScenarioPacks.friends.tones,
            config = config,
            apiKey = apiKey,
            selfProfile = SelfProfile(),
            scenarioPack = BuiltInScenarioPacks.friends
        )

        assertTrue("Should produce 2-3 candidates", response.candidates.size >= 2)
        println("=== V2.1.1 Live De-AI Replies for 「明天复刻后天开源@Jiaqi」 ===")
        for (c in response.candidates) {
            println("  [${c.angle} · ${c.fitScore}%] ${c.text}")
            assertFalse("Must NOT parrot original phrase: ${c.text}", c.text.contains("明天复刻后天开源"))
            assertFalse("Must NOT contain banned cliché '蹲个链接': ${c.text}", c.text.contains("蹲个链接"))
            assertFalse("Must NOT contain banned cliché '别到时候又鸽了': ${c.text}", c.text.contains("别到时候又鸽了"))
            assertFalse("Must NOT end with formal Chinese period '。': ${c.text}", c.text.endsWith("。"))
        }
    }

    private fun loadLocalDotEnv(): Map<String, String> {
        val candidates = listOf(File(".env"), File("../.env"))
        val envFile = candidates.firstOrNull { it.exists() && it.isFile } ?: return emptyMap()
        val map = LinkedHashMap<String, String>()
        envFile.forEachLine { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) return@forEachLine
            val idx = line.indexOf('=')
            val k = line.substring(0, idx).trim()
            val v = line.substring(idx + 1).trim().trim('"').trim('\'')
            if (k.isNotEmpty()) map[k] = v
        }
        return map
    }
}
