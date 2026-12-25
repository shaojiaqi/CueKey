package com.cuekey.keyboard.core

import android.text.InputType
import com.cuekey.keyboard.ime.NumericInputDetector
import com.cuekey.keyboard.ime.QuickSymbolCatalog
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScenarioPack
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.voice.VoiceHotwordReplacer
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V230DailyFeelAndObservabilityTest {

    // =========================================================================
    // 1. Default ScenarioPack = Friends + Persona Defaults
    // =========================================================================

    @Test
    fun defaults_putFriendsFirstAndDefaultPersonaScenarioToFriends() {
        val allPacks = BuiltInScenarioPacks.all()
        assertEquals(BuiltInScenarioPacks.ID_FRIENDS, allPacks.first().id)
        assertTrue(allPacks.first().name.contains("日常朋友"))

        val persona = PersonaProfile(
            id = "p_new",
            name = "测试好友",
            relationshipStage = "朋友",
            preferencesAndTaboos = "自然直接",
            myPositioning = "真诚松弛"
        )
        assertEquals(BuiltInScenarioPacks.ID_FRIENDS, persona.scenarioId)
    }

    // =========================================================================
    // 2. Minimal Numeric Input Detector & Strip Undo Invariant
    // =========================================================================

    @Test
    fun numericInputDetector_matchesNumberAndPhoneClassesOnly() {
        assertTrue(NumericInputDetector.shouldAutoShowNumericPad(InputType.TYPE_CLASS_NUMBER))
        assertTrue(
            NumericInputDetector.shouldAutoShowNumericPad(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
        )
        assertTrue(
            NumericInputDetector.shouldAutoShowNumericPad(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
        assertTrue(NumericInputDetector.shouldAutoShowNumericPad(InputType.TYPE_CLASS_PHONE))

        assertFalse(NumericInputDetector.shouldAutoShowNumericPad(InputType.TYPE_NULL))
        assertFalse(NumericInputDetector.shouldAutoShowNumericPad(InputType.TYPE_CLASS_TEXT))
        assertFalse(
            NumericInputDetector.shouldAutoShowNumericPad(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
        )
    }

    @Test
    fun numericPadAndQuickSymbolNumericStrip_coverAllDigitsAndPreserveUndoBuffer() {
        val padKeys = NumericInputDetector.padRows.flatten().toSet()
        for (k in listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", ":", "-", "+", NumericInputDetector.KEY_BACKSPACE, NumericInputDetector.KEY_DONE)) {
            assertTrue("Missing numeric pad key: $k", k in padKeys)
        }

        val stripTexts = QuickSymbolCatalog.numericItems.map { it.commitText }.toSet()
        for (k in listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", ":", "-", "+")) {
            assertTrue("Missing numeric strip key: $k", k in stripTexts)
        }

        val committed = mutableListOf<String>()
        val (ok, preserved) = QuickSymbolCatalog.commitPreservingUndoState(
            symbol = "8",
            currentLastCommittedText = "原有候选文本",
            commitText = { txt, _ ->
                committed.add(txt.toString())
                true
            }
        )
        assertTrue(ok)
        assertEquals(listOf("8"), committed)
        assertEquals("原有候选文本", preserved)
    }

    // =========================================================================
    // 3. Multi-Turn RefineSession + Local Undo Stack + Prompt History
    // =========================================================================

    @Test
    fun refineSession_supportsLockingSecondCardMultiTurnHistoryAndInstantUndo() {
        val session = RefineSession(maxHistory = 5, maxUndoDepth = 8)
        val round0 = listOf(
            ReplyCandidate("候选A", 95, "自然"),
            ReplyCandidate("候选B", 90, "轻松")
        )
        val round1 = listOf(ReplyCandidate("候选B-第1轮短一点", 94, "精简"))
        val round2 = listOf(ReplyCandidate("候选B-第2轮加约饭", 96, "推进"))

        // Lock card #2 specifically
        session.selectTarget("候选B")
        assertTrue(session.isTargetSelected("候选B"))
        assertEquals("候选B", session.currentTarget(round0))
        assertFalse(session.canUndo())

        // Round 1 completed
        session.recordCompletedRefine(
            previousCandidates = round0,
            previousTone = "自然接话",
            turn = RefineTurn("短一点", "候选B"),
            newCandidates = round1
        )
        assertEquals(1, session.roundCount())
        assertEquals(listOf("短一点"), session.previousInstructions())
        assertEquals("候选B-第1轮短一点", session.currentTarget(round1))
        assertTrue(session.canUndo())

        // Round 2 completed
        session.recordCompletedRefine(
            previousCandidates = round1,
            previousTone = "自然接话",
            turn = RefineTurn("加一句周末约饭", "候选B-第1轮短一点"),
            newCandidates = round2
        )
        assertEquals(2, session.roundCount())
        assertEquals(listOf("短一点", "加一句周末约饭"), session.previousInstructions())
        assertEquals("候选B-第2轮加约饭", session.currentTarget(round2))

        // Undo back to round 1
        val snap1 = session.undo()
        assertNotNull(snap1)
        assertEquals(round1, snap1!!.candidates)
        assertEquals(1, session.roundCount())
        assertEquals(listOf("短一点"), session.previousInstructions())

        // Undo back to round 0
        val snap0 = session.undo()
        assertNotNull(snap0)
        assertEquals(round0, snap0!!.candidates)
        assertEquals(0, session.roundCount())
        assertFalse(session.canUndo())
        assertNull(session.undo())
    }

    @Test
    fun refineSession_capsHistoryAt5AndUndoStackAt8() {
        val session = RefineSession(maxHistory = 5, maxUndoDepth = 8)
        var current = listOf(ReplyCandidate("初版", 90, "初始"))
        for (i in 1..10) {
            val next = listOf(ReplyCandidate("版本$i", 90, "微调"))
            session.recordCompletedRefine(
                previousCandidates = current,
                previousTone = "自然接话",
                turn = RefineTurn("要求$i", current.first().text),
                newCandidates = next
            )
            current = next
        }
        assertEquals(5, session.previousInstructions().size)
        assertEquals(listOf("要求6", "要求7", "要求8", "要求9", "要求10"), session.previousInstructions())
        assertEquals(8, session.undoDepth())
    }

    @Test
    fun buildRefineUserPrompt_injectsPriorHistoryAndAvoidReplies() {
        val prompt = PromptBuilder.buildRefineUserPrompt(
            baseReply = "这周挺忙的，改天吧",
            refineInstruction = "加一句周六下午有空",
            contextText = "[对方] 周末有空吃饭吗",
            persona = PersonaProfile.defaults().first(),
            judge = JudgeParser.parseTrackA(
                """{"intent":"约饭邀约","confidence":0.9,"subtext":"想约饭","risk":2,"riskReason":"别敷衍","pacing":"顺势热聊","recommendedTones":["自然接话"]}""",
                BuiltInScenarioPacks.friends.tones.map { it.name },
                BuiltInScenarioPacks.friends
            ),
            selectedTone = BuiltInScenarioPacks.friends.tones.first(),
            scenarioPack = BuiltInScenarioPacks.friends,
            refineHistory = listOf("语气轻松点", "不要太客套"),
            avoidReplies = listOf("这周忙，周六下午可以")
        )
        assertTrue(prompt.contains("前序已生效微调要求"))
        assertTrue(prompt.contains("1. 语气轻松点"))
        assertTrue(prompt.contains("2. 不要太客套"))
        assertTrue(prompt.contains("本轮最新微调要求"))
        assertTrue(prompt.contains("加一句周六下午有空"))
        assertTrue(prompt.contains("换一批避重"))
    }

    // =========================================================================
    // 4. Voice Hotword Local Replacement (<1ms) + Layer-2 Typo-Fix Pipeline
    // =========================================================================

    @Test
    fun voiceHotwordReplacer_appliesRulesLongestFirstAndNormalizesAsciiHotwords() {
        val rawConfig = """
            CueKey, Odoo, Orca
            分词=分寸
            分词键盘=分寸键盘
            库key=CueKey
            奥多=>Odoo
        """.trimIndent()

        val parsed = VoiceHotwordReplacer.parse(rawConfig)
        assertEquals(listOf("CueKey", "Odoo", "Orca"), parsed.hotwords)
        assertEquals("分词键盘", parsed.rules.first().wrong) // longest first

        val fixed = VoiceHotwordReplacer.applyLocalReplacements(
            "我今天用库key和分词键盘在orca里对接奥多，cuekey体验很顺",
            parsed
        )
        assertEquals("我今天用CueKey和分寸键盘在Orca里对接Odoo，CueKey体验很顺", fixed)
    }

    @Test
    fun voiceHotwords_roundTripInLocalBackupWithoutLeakingApiKeys() {
        val bundle = AppBackupBundle(
            config = AiConfig(voiceHotwordsAndReplacements = "CueKey, Orca, 分词=分寸"),
            selfProfile = SelfProfile(),
            personas = PersonaProfile.defaults(),
            activePersonaId = PersonaProfile.defaults().first().id,
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_FRIENDS
        )
        val json = LocalBackupCodec.exportToJson(bundle)
        assertTrue(json.contains("voiceHotwordsAndReplacements"))
        assertFalse(json.contains("sk-"))

        val restored = LocalBackupCodec.parseFromJson(json).getOrThrow()
        assertEquals("CueKey, Orca, 分词=分寸", restored.config.voiceHotwordsAndReplacements)
    }

    @Test
    fun executeVoiceTypoFix_skipsJudgeStageInjectsHotwordsAndAppliesLocalRules() = runTest {
        var callCount = 0
        var capturedSystem = ""
        var capturedUser = ""
        val obs = ObservabilityStore(InMemoryTelemetryStorage())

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
                callCount++
                capturedSystem = systemPrompt
                capturedUser = userPrompt
                return "我明天用CueKey在Orca上演示分寸键盘。"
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

        val pipeline = JudgeDraftPipeline(fakeGateway, JudgeCache(), observability = obs)
        val config = AiConfig(voiceHotwordsAndReplacements = "CueKey, Orca, 分词=分寸")
        val fixed = pipeline.executeVoiceTypoFix("我明天用库key在奥卡上演示分词键盘", config, "dummy")

        assertEquals(1, callCount) // zero Stage 1 Judge call
        assertTrue(capturedSystem.contains("绝不润色改写"))
        assertTrue(capturedSystem.contains("CueKey"))
        assertTrue(capturedUser.contains("分寸键盘")) // Layer-1 pre-applied
        assertEquals("我明天用CueKey在Orca上演示分寸键盘。", fixed)

        val events = obs.getEvents()
        assertEquals(1, events.size)
        assertEquals(TelemetryEntryType.TYPO_FIX, events.first().entryType)
        assertTrue(events.first().success)
    }

    // =========================================================================
    // 5. ScenarioPack Tolerance, Friendly Chinese Errors & Community Packs
    // =========================================================================

    @Test
    fun scenarioPackCodec_acceptsMinimalJsonWithSafeDefaultsAndMarkdownFences() {
        val minimalFromLlm = """
            ```json
            {
              "name": "独立开发售后",
              "defaultLanguage": "UNKNOWN_LANG_FALLBACK",
              "judgeSchema": {
                "intents": ["功能咨询", "Bug反馈"]
              },
              "tones": [
                { "name": "直接高效" }
              ]
            }
            ```
        """.trimIndent()

        val result = ScenarioPackCodec.importFromJson(minimalFromLlm)
        assertTrue("Expected minimal JSON to import cleanly: ${result.exceptionOrNull()}", result.isSuccess)
        val pack = result.getOrThrow()
        assertEquals(ScenarioPack.CURRENT_SCHEMA_VERSION, pack.schemaVersion)
        assertTrue(pack.id.startsWith("custom_"))
        assertEquals(ScenarioPack.DEFAULT_ICON, pack.icon)
        assertEquals(ReplyLanguage.AUTO, pack.defaultLanguage)
        assertTrue(pack.description.contains("独立开发售后"))
        assertEquals("tone_1", pack.tones.first().id)
        assertTrue(pack.tones.first().guidance.isNotBlank())
        assertTrue(pack.judgeSchema.pacingOptions.isNotEmpty())
        assertTrue(pack.quickRefines.isNotEmpty())
        assertFalse(pack.builtIn)
    }

    @Test
    fun scenarioPackCodec_returnsFriendlyChineseErrorsWithoutLeakingClassNames() {
        val badSyntax = ScenarioPackCodec.importFromJson("{not valid json")
        assertTrue(badSyntax.isFailure)
        val msg1 = badSyntax.exceptionOrNull()!!.message.orEmpty()
        assertTrue(msg1.contains("JSON"))
        assertFalse(msg1.contains("com.cuekey"))

        val futureVersion = ScenarioPackCodec.importFromJson(
            """{"schemaVersion":99,"name":"未来包","judgeSchema":{"intents":["问候"]},"tones":[{"name":"自然"}]}"""
        )
        assertTrue(futureVersion.isFailure)
        assertTrue(futureVersion.exceptionOrNull()!!.message!!.contains("高于当前"))

        val missingName = ScenarioPackCodec.importFromJson(
            """{"judgeSchema":{"intents":["问候"]},"tones":[{"name":"自然"}]}"""
        )
        assertTrue(missingName.isFailure)
        assertTrue(missingName.exceptionOrNull()!!.message!!.contains("name"))

        val wrongArrayType = ScenarioPackCodec.importFromJson(
            """{"name":"错类型","judgeSchema":{"intents":"不是数组"},"tones":[{"name":"自然"}]}"""
        )
        assertTrue(wrongArrayType.isFailure)
        val msg4 = wrongArrayType.exceptionOrNull()!!.message.orEmpty()
        assertTrue(msg4.contains("方括号") || msg4.contains("结构"))
        assertFalse(msg4.contains("com.cuekey"))
    }

    @Test
    fun communityScenarioPacksAndSpecDoc_existAndPassCodecValidation() {
        val repoRoot = findRepoRoot()
        val specDoc = File(repoRoot, "docs/SCENARIO_PACK_SPEC.md")
        assertTrue("Missing docs/SCENARIO_PACK_SPEC.md", specDoc.exists())
        val specText = specDoc.readText()
        assertTrue(specText.contains("schemaVersion"))
        assertTrue(specText.contains("场景包生成提示词"))

        val packFiles = listOf(
            File(repoRoot, "community-packs/foreign-trade-followup.json"),
            File(repoRoot, "community-packs/customer-care-deescalation.json")
        )
        for (file in packFiles) {
            assertTrue("Missing community pack: ${file.path}", file.exists())
            val raw = file.readText()
            assertFalse("Community pack must not leak API key", raw.contains("sk-"))
            val parsed = ScenarioPackCodec.importFromJson(raw)
            assertTrue("Community pack failed validation (${file.name}): ${parsed.exceptionOrNull()}", parsed.isSuccess)
            val pack = parsed.getOrThrow()
            assertEquals(1, pack.schemaVersion)
            assertTrue(pack.tones.size >= 4)
            assertTrue(pack.quickRefines.size >= 4)
            assertTrue(pack.guardrails.isNotEmpty())
            assertTrue(pack.knowledgeSnippets.isNotEmpty())
        }
    }

    // =========================================================================
    // 6. Local Observability Ring Buffer, 15-min Debug Mode & Sanitized Report
    // =========================================================================

    @Test
    fun observabilityStore_enforces40EntryRingBufferAutoExpiresDebugModeAndMasksSecrets() {
        var fakeNow = 1_700_000_000_000L
        val storage = InMemoryTelemetryStorage()
        val store = ObservabilityStore(
            storage = storage,
            clockMs = { fakeNow },
            maxEvents = 40,
            debugTtlMs = 15 * 60 * 1000L
        )

        // Insert 45 events -> ring buffer keeps strictly latest 40
        for (i in 1..45) {
            store.record(
                TelemetryEvent(
                    timestampMs = fakeNow + i * 1000L,
                    entryType = if (i % 2 == 0) TelemetryEntryType.DRAFT else TelemetryEntryType.JUDGE,
                    durationMs = 100L + i,
                    model = "deepseek-ai/DeepSeek-V4.1-Flash",
                    scenarioPackId = BuiltInScenarioPacks.ID_FRIENDS,
                    promptTokens = 100,
                    completionTokens = 50,
                    httpStatus = if (i == 45) 429 else 200,
                    success = i != 45,
                    errorSummary = if (i == 45) "Bearer sk-secretToken999 failed at https://user:pass@192.168.1.10/v1?api_key=abc123" else "",
                    judgeCacheHit = i % 5 == 0
                )
            )
        }
        assertEquals(40, store.getEvents().size)
        val summary = store.summarize()
        assertEquals(40, summary.totalEvents)
        assertEquals(39, summary.successCount)
        assertEquals(1, summary.failureCount)
        assertEquals(4000, summary.totalPromptTokens)
        assertEquals(2000, summary.totalCompletionTokens)

        // Persisted JSON must NEVER contain raw secret keys or raw credentials
        val persistedJson = storage.readJson().orEmpty()
        assertFalse(persistedJson.contains("sk-secretToken999"))
        assertFalse(persistedJson.contains("user:pass"))
        assertFalse(persistedJson.contains("abc123"))

        // Debug mode: off by default, records trace only when enabled, auto-expires after 15 min
        assertFalse(store.isDebugModeActive())
        store.recordDebugTrace("IGNORED", promptSummary = "should not store")
        assertTrue(store.getDebugTraces().isEmpty())

        store.enableTemporaryDebugMode()
        assertTrue(store.isDebugModeActive())
        store.recordDebugTrace(
            label = "OCR_TEST",
            sanitizedOcrStructure = "lines=6, msgs=3",
            promptSummary = "token=sk-liveSecret12345 phone=13812345678"
        )
        assertEquals(1, store.getDebugTraces().size)

        val report = store.buildSanitizedDiagnosticReport(
            appVersion = "2.3.0",
            deviceSummary = "TestPhone / Android 15",
            activeScenarioPackId = BuiltInScenarioPacks.ID_FRIENDS,
            config = AiConfig(baseUrl = "https://user:pw@192.168.3.5:8080/v1?key=secret999")
        )
        assertTrue(report.contains("v2.3.0"))
        assertTrue(report.contains("OCR_TEST"))
        assertFalse(report.contains("sk-secretToken999"))
        assertFalse(report.contains("sk-liveSecret12345"))
        assertFalse(report.contains("13812345678"))
        assertFalse(report.contains("user:pw"))
        assertFalse(report.contains("secret999"))
        assertFalse(report.contains("192.168.3.5"))

        // Advance clock by 15 minutes -> auto-expires & wipes in-memory traces
        fakeNow += 15 * 60 * 1000L
        assertFalse(store.isDebugModeActive())
        assertTrue(store.getDebugTraces().isEmpty())

        // Re-enable then background -> wipes immediately
        store.enableTemporaryDebugMode()
        store.recordDebugTrace("BG_TEST", sanitizedOcrStructure = "lines=2")
        assertEquals(1, store.getDebugTraces().size)
        store.onAppBackgrounded()
        assertFalse(store.isDebugModeActive())
        assertTrue(store.getDebugTraces().isEmpty())
    }

    @Test
    fun aiApiClientAndPipeline_captureTokenUsageAndJudgeCacheHitInObservabilityStore() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1st execute: Judge + Draft with usage tokens
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                      "choices":[{"message":{"content":"{\"intent\":\"分享日常\",\"confidence\":0.9,\"subtext\":\"随口聊\",\"risk\":1,\"riskReason\":\"轻松接即可\",\"pacing\":\"轻松接话\",\"recommendedTones\":[\"自然接话\"]}"}}],
                      "usage":{"prompt_tokens":210,"completion_tokens":64}
                    }"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                      "choices":[{"message":{"content":"{\"candidates\":[{\"text\":\"不错呀\",\"fitScore\":95,\"angle\":\"自然接话\"}]}"}}],
                      "usage":{"prompt_tokens":340,"completion_tokens":45}
                    }"""
                )
            )
            // 2nd execute (same context -> Judge cache hit, only Draft called!)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{
                      "choices":[{"message":{"content":"{\"candidates\":[{\"text\":\"听起来挺稳的\",\"fitScore\":92,\"angle\":\"轻松调侃\"}]}"}}],
                      "usage":{"prompt_tokens":350,"completion_tokens":48}
                    }"""
                )
            )

            val obs = ObservabilityStore(InMemoryTelemetryStorage())
            val client = AiApiClient()
            val pipeline = JudgeDraftPipeline(client, JudgeCache(), observability = obs)
            val config = AiConfig(baseUrl = server.url("/v1").toString(), textModel = "test/fast-model")

            pipeline.execute(
                mode = AssistMode.CLIPBOARD_REPLY,
                contextText = "刚下班准备去吃碗面",
                persona = PersonaProfile.defaults().first(),
                tones = BuiltInScenarioPacks.friends.tones,
                config = config,
                apiKey = "sk-test-dummy-key",
                scenarioPack = BuiltInScenarioPacks.friends
            )
            pipeline.execute(
                mode = AssistMode.CLIPBOARD_REPLY,
                contextText = "刚下班准备去吃碗面",
                persona = PersonaProfile.defaults().first(),
                tones = BuiltInScenarioPacks.friends.tones,
                config = config,
                apiKey = "sk-test-dummy-key",
                scenarioPack = BuiltInScenarioPacks.friends
            )

            val events = obs.getEvents()
            assertEquals(4, events.size) // Judge(miss), Draft, Judge(hit), Draft
            assertEquals(210, events[0].promptTokens)
            assertEquals(64, events[0].completionTokens)
            assertFalse(events[0].judgeCacheHit)
            assertEquals(340, events[1].promptTokens)
            assertEquals(45, events[1].completionTokens)
            assertTrue(events[2].judgeCacheHit)
            assertEquals(350, events[3].promptTokens)
            assertTrue(events[3].judgeCacheHit)
        } finally {
            server.shutdown()
        }
    }

    private fun findRepoRoot(): File {
        val candidates = listOf(File("."), File(".."))
        return candidates.firstOrNull { File(it, "docs").isDirectory } ?: File(".")
    }
}
