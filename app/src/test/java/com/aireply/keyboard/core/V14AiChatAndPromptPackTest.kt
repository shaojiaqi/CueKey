package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.JudgeResult
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ReplyLanguage
import com.aireply.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14AiChatAndPromptPackTest {

    @Test
    fun aiPromptPack_hasExpectedTonesRefinesFollowUpsGuardrailsAndPromptAssembly() {
        val pack = BuiltInScenarioPacks.aiPrompt
        assertEquals(BuiltInScenarioPacks.ID_AI_PROMPT, pack.id)
        assertEquals("🤖", pack.icon)
        assertEquals(6, pack.tones.size)
        assertEquals(
            listOf("结构化Prompt", "极简直给", "批判挑刺", "方案对比", "分步拆解", "可执行代码"),
            pack.tones.map { it.name }
        )
        assertEquals(
            listOf("加背景约束", "缩成3要点", "要求先给结论", "要求举反例", "禁止编造"),
            pack.quickRefines.map { it.label }
        )
        assertEquals(5, pack.quickFollowUps.size)
        assertTrue(pack.quickFollowUps.contains("先别改代码，只做只读分析"))
        assertTrue(pack.boundPackages.contains("com.openai.chatgpt"))
        assertTrue(pack.boundPackages.contains("com.deepseek.chat"))

        val draftSys = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(strictNoFabrication = true),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(draftSys.contains("高质量提示词"))
        assertTrue(draftSys.contains("不是替目标 AI 回答原问题"))
        assertTrue(draftSys.contains("防捏造硬约束"))

        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.KEYWORD_EXPAND,
            contextText = "帮我分析下安卓卡顿，别改代码先给3个原因",
            persona = PersonaProfile.GENERIC,
            judge = JudgeResult("缺少背景上下文", 0.8f, "缺设备与场景信息", 5, "未定输出格式", "补齐背景与约束", listOf("结构化Prompt"), riskLabel = "歧义风险"),
            selectedTone = pack.tones.first(),
            scenarioPack = pack
        )
        assertTrue(draftUser.contains("高质量结构化 Prompt"))
        assertTrue(draftUser.contains("歧义风险"))
    }

    @Test
    fun askAiSession_tracksMultiTurnHistoryTrimsSlidingWindowAndInjectsSelfProfile() {
        val session = AskAiSession(maxHistoryMessages = 4)
        session.addUserTurn("第1问：什么是 IS_PENDING？", sourceTag = "输入框问")
        session.addAssistantTurn("第1答：MediaStore 写入中标记。")
        session.addUserTurn("第2问：怎么规避？", sourceTag = "追问")
        session.addAssistantTurn("第2答：过滤并短轮询重试。")
        assertEquals(4, session.history().size)
        assertEquals(2, session.turnCount())

        // Adding 3rd turn trims oldest turn while keeping window starting on a user message
        session.addUserTurn("第3问：给个单测思路", sourceTag = "追问")
        assertTrue(session.history().size <= 4)
        assertEquals(AskAiSession.ROLE_USER, session.history().first().role)
        assertEquals("第3问：给个单测思路", session.history().last().content)

        val self = SelfProfile(
            facts = "Android 工程师，常用 Kotlin",
            styleAndTaboos = "不用废话寒暄",
            strictNoFabrication = true
        )
        val reqMsgs = session.buildRequestMessages(self, ReplyLanguage.ZH)
        assertEquals(AskAiSession.ROLE_SYSTEM, reqMsgs.first().role)
        assertTrue(reqMsgs.first().content.contains("Android 工程师"))
        assertTrue(reqMsgs.first().content.contains("不用废话寒暄"))
        assertTrue(reqMsgs.first().content.contains("防捏造硬约束"))

        session.clear()
        assertTrue(session.history().isEmpty())
        assertEquals(0, session.turnCount())
    }

    @Test
    fun localBackupCodec_supportsAllSixBuiltInPacksIncludingAiPrompt() {
        val allPacks = BuiltInScenarioPacks.all()
        assertEquals(6, allPacks.size)
        assertTrue(allPacks.any { it.id == BuiltInScenarioPacks.ID_AI_PROMPT })

        val bundle = AppBackupBundle(
            config = AiConfig(),
            selfProfile = SelfProfile(facts = "常驻杭州"),
            personas = PersonaProfile.defaults(),
            activePersonaId = "crush_linwan",
            scenarioPacks = allPacks,
            activeScenarioPackId = BuiltInScenarioPacks.ID_AI_PROMPT
        )
        val exported = LocalBackupCodec.exportToJson(bundle)
        assertFalse(exported.contains("\"apiKey\""))
        val restored = LocalBackupCodec.parseFromJson(exported).getOrThrow()
        assertEquals(6, restored.scenarioPacks.size)
        val restoredAiPack = restored.scenarioPacks.first { it.id == BuiltInScenarioPacks.ID_AI_PROMPT }
        assertEquals(5, restoredAiPack.quickFollowUps.size)
    }

    @Test
    fun aiApiClient_chatCompletionMessagesSupportsMultiTurnAndFailover() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"busy"}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"IS_PENDING 表示文件正在写入尚未落盘。"}}]}"""
                )
            )
            val client = AiApiClient()
            val config = AiConfig(
                baseUrl = server.url("/v1").toString(),
                textModel = "primary/model",
                fallbackTextModel = "backup/Qwen3-30B"
            )
            val session = AskAiSession()
            session.addUserTurn("解释 IS_PENDING")
            val answer = client.chatCompletionMessages(
                config = config,
                apiKey = "sk-test-dummy",
                messages = session.buildRequestMessages()
            )
            assertTrue(answer.contains("IS_PENDING"))
            val notice = client.consumeLastFailoverNotice()
            assertNotNull(notice)
            assertTrue(notice!!.contains("Qwen3-30B"))

            val req1Body = server.takeRequest().body.readUtf8()
            val req2Body = server.takeRequest().body.readUtf8()
            assertTrue(req1Body.contains("primary/model"))
            assertTrue(req2Body.contains("backup/Qwen3-30B"))
            assertTrue(req2Body.contains("解释 IS_PENDING"))
        } finally {
            server.shutdown()
        }
    }
}
