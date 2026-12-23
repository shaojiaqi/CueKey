package com.aireply.keyboard.core

import com.aireply.keyboard.model.AiConfig
import com.aireply.keyboard.model.AssistMode
import com.aireply.keyboard.model.BuiltInScenarioPacks
import com.aireply.keyboard.model.KnowledgeMatcher
import com.aireply.keyboard.model.PersonaProfile
import com.aireply.keyboard.model.ReplyLanguage
import com.aireply.keyboard.model.ScenarioPack
import com.aireply.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenarioPackAndCoEditTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun scenarioPacks_roundTripSerializationAndBuiltInCount() {
        val packs = BuiltInScenarioPacks.all()
        assertTrue(packs.any { it.id == BuiltInScenarioPacks.ID_DATING })
        assertTrue(packs.any { it.id == BuiltInScenarioPacks.ID_WORKPLACE })
        assertTrue(packs.any { it.id == BuiltInScenarioPacks.ID_FRIENDS })

        for (pack in packs) {
            val encoded = json.encodeToString(pack)
            val decoded = json.decodeFromString<ScenarioPack>(encoded)
            assertEquals(pack, decoded)
            assertTrue(pack.tones.size >= 4)
            assertTrue(pack.quickRefines.isNotEmpty())
        }
    }

    @Test
    fun judgeParser_usesActiveScenarioPackSchemaAndSetsCautionBannerOnHighRisk() {
        val workplace = BuiltInScenarioPacks.workplace
        val raw = """
            {
              "intent": "委婉施压或甩锅",
              "confidence": 0.91,
              "subtext": "对方想把延期责任推到你这边",
              "risk": 8,
              "riskReason": "切忌情绪化互怼或口头接锅",
              "pacing": "留痕缓处理",
              "recommendedTones": ["清晰定边界", "简洁专业"],
              "extractedFacts": ["下周三需要评审"]
            }
        """.trimIndent()

        val result = JudgeParser.parseTrackA(raw, workplace.tones.map { it.name }, workplace)
        assertEquals("委婉施压或甩锅", result.intent)
        assertEquals("边界风险", result.riskLabel)
        assertEquals("留痕缓处理", result.pacing)
        assertEquals(listOf("清晰定边界", "简洁专业"), result.recommendedTones)
        assertNotNull(result.cautionBanner)
        assertEquals(listOf("下周三需要评审"), result.extractedFacts)

        val safeRaw = """
            {
              "intent": "需求确认",
              "confidence": 0.88,
              "subtext": "确认字段细节",
              "risk": 2,
              "riskReason": "说清结论即可",
              "pacing": "直接推进",
              "recommendedTones": ["简洁专业"]
            }
        """.trimIndent()
        val safeResult = JudgeParser.parseTrackA(safeRaw, workplace.tones.map { it.name }, workplace)
        assertNull(safeResult.cautionBanner)
    }

    @Test
    fun promptBuilder_handlesKeywordExpandRefineLanguageAndVisionDirections() {
        val wp = BuiltInScenarioPacks.workplace
        val self = SelfProfile(facts = "常驻杭州", strictNoFabrication = true)

        val draftSysEn = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = self,
            scenarioPack = wp,
            replyLanguage = ReplyLanguage.EN,
            splitIntoTwo = true
        )
        assertTrue(draftSysEn.contains("Respond in concise, natural"))
        assertTrue(draftSysEn.contains("segments"))
        assertTrue(draftSysEn.contains("越权承诺"))
        assertTrue(draftSysEn.contains("防捏造硬约束"))

        val visionPrompt = PromptBuilder.buildVisionExtractionPrompt()
        assertTrue(visionPrompt.contains("右侧气泡 = 我"))
        assertTrue(visionPrompt.contains("左侧气泡 = 对方"))
        assertTrue(visionPrompt.contains("资料页"))
        assertTrue(visionPrompt.contains("朋友圈"))

        val matched = KnowledgeMatcher.selectRelevant(
            contextText = "客户问海鲜过敏能不能吃虾",
            snippets = listOf("海鲜过敏客户需避开虾蟹贝类，可推荐鸡胸肉或豆腐替代。", "低碳饮食注意补充膳食纤维。")
        )
        assertEquals("海鲜过敏客户需避开虾蟹贝类，可推荐鸡胸肉或豆腐替代。", matched.first())
    }

    @Test
    fun candidateSanitizer_parsesTwoPartSegments() {
        val jsonWithSegments = """
            {
              "candidates": [
                {
                  "text": "刚看到消息\n这周六下午我正好有空",
                  "segments": ["刚看到消息", "这周六下午我正好有空"],
                  "fitScore": 94,
                  "angle": "两段短发"
                }
              ]
            }
        """.trimIndent()
        val parsed = CandidateSanitizer.parseAndClean(jsonWithSegments, expectSplitTwo = true)
        assertEquals(1, parsed.size)
        assertEquals(listOf("刚看到消息", "这周六下午我正好有空"), parsed[0].segments)

        val plainSplit = """
            {
              "candidates": [
                {"text": "今晚临时有点事脱不开身。周六下午一起吃饭怎么样？", "fitScore": 90, "angle": "婉拒改约"}
              ]
            }
        """.trimIndent()
        val autoSplit = CandidateSanitizer.parseAndClean(plainSplit, expectSplitTwo = true)
        assertEquals(2, autoSplit[0].segments.size)
        assertEquals("今晚临时有点事脱不开身。", autoSplit[0].segments[0])
    }

    @Test
    fun pipeline_emitsStagedJudgeCallbackBeforeDraftAndRefinesWithoutRejudging() = runTest {
        val events = mutableListOf<String>()
        var judgeCalls = 0
        var draftCalls = 0

        val fakeGateway = object : LlmGateway {
            override suspend fun chatCompletion(
                config: AiConfig,
                apiKey: String,
                systemPrompt: String,
                userPrompt: String,
                temperature: Double,
                maxTokens: Int,
                jsonMode: Boolean
            ): String {
                return if (systemPrompt.contains("局势研判专家")) {
                    judgeCalls++
                    events.add("gateway_judge")
                    """{"intent":"需求确认","confidence":0.9,"subtext":"对齐排期","risk":3,"riskReason":"别乱报日期","pacing":"稳妥同步","recommendedTones":["简洁专业"]}"""
                } else {
                    draftCalls++
                    events.add("gateway_draft")
                    """{"candidates":[{"text":"收到，我核实完依赖后下午同步排期。","fitScore":95,"angle":"简洁留余地"}]}"""
                }
            }

            override suspend fun visionCompletion(
                config: AiConfig,
                apiKey: String,
                prompt: String,
                base64Jpeg: String,
                maxTokens: Int
            ): String = ""

            override suspend fun jevSystemOneJudge(
                config: AiConfig,
                jevApiKey: String,
                mode: AssistMode,
                contextText: String,
                persona: PersonaProfile
            ): String = ""

            override suspend fun testConnection(config: AiConfig, apiKey: String) =
                ConnectionTestResult(true, 10, "OK")
        }

        val pipeline = JudgeDraftPipeline(fakeGateway, JudgeCache())
        val wp = BuiltInScenarioPacks.workplace
        val res = pipeline.execute(
            mode = AssistMode.KEYWORD_EXPAND,
            contextText = "收到，核实依赖后给排期",
            persona = PersonaProfile.defaults()[2],
            tones = wp.tones,
            config = AiConfig(),
            apiKey = "dummy",
            scenarioPack = wp,
            onJudgeReady = { events.add("ui_judge_ready") }
        )

        // Verify staged order: Judge -> UI callback -> Draft!
        assertEquals(listOf("gateway_judge", "ui_judge_ready", "gateway_draft"), events)
        assertEquals(1, judgeCalls)
        assertEquals(1, draftCalls)

        // Refine reuses judge with 0 extra judge calls!
        val refined = pipeline.executeRefine(
            baseReply = res.candidates.first().text,
            refineInstruction = "更简短",
            contextText = "收到，核实依赖后给排期",
            existingJudge = res.judge,
            persona = PersonaProfile.defaults()[2],
            tones = wp.tones,
            activeToneName = res.activeTone,
            config = AiConfig(),
            apiKey = "dummy",
            scenarioPack = wp,
            splitIntoTwo = true
        )
        assertEquals(1, judgeCalls)
        assertEquals(2, draftCalls)
        assertTrue(refined.judge.fromCache)
    }
}
