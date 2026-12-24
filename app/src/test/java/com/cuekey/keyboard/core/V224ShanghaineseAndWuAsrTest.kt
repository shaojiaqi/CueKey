package com.cuekey.keyboard.core

import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.AssistMode
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.JudgeResult
import com.cuekey.keyboard.model.LocalAsrModelType
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyCandidate
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.voice.LocalAsrModelManager
import com.cuekey.keyboard.voice.LocalSenseVoiceRecognizer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class V224ShanghaineseAndWuAsrTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. ReplyLanguage.ZH_SH Definition & Authentic Shanghainese Prompts
    // =========================================================================

    @Test
    fun replyLanguageZhSh_hasAuthenticBadgeLexiconAndFewShotExamples() {
        assertEquals("上海话", ReplyLanguage.ZH_SH.label)
        assertEquals("沪", ReplyLanguage.ZH_SH.shortBadge)
        assertEquals(
            listOf(
                ReplyLanguage.AUTO,
                ReplyLanguage.ZH,
                ReplyLanguage.ZH_HK,
                ReplyLanguage.ZH_SH,
                ReplyLanguage.EN
            ),
            ReplyLanguage.entries
        )

        val instruction = ReplyLanguage.ZH_SH.promptInstruction
        val requiredVocab = listOf("侬", "阿拉", "啥事体", "伐", "覅", "晓得了", "蛮好额", "勿要紧", "哪能")
        for (word in requiredVocab) {
            assertTrue("ZH_SH promptInstruction should include '$word'", instruction.contains(word))
        }
        assertTrue(instruction.contains("普通话硬塞两个阿拉"))
        assertTrue("Should include positive/negative examples", instruction.contains("❌") && instruction.contains("✅"))
    }

    @Test
    fun promptBuilder_coversZhShAcrossJudgeDraftRefineAndVoicePolish() {
        val pack = BuiltInScenarioPacks.friends

        val judgeSystem = PromptBuilder.buildJudgeSystemPrompt(
            availableTones = pack.tones,
            scenarioPack = pack,
            uiLanguage = AppLanguage.ZH_CN
        )
        assertTrue(judgeSystem.contains("ZH_CN / ZH_HK / ZH_SH / EN"))
        assertTrue(judgeSystem.contains("上海话/吴语"))
        assertTrue(judgeSystem.contains("ZH_SH"))

        val draftSystem = PromptBuilder.buildDraftSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH_SH,
            uiLanguage = AppLanguage.ZH_CN,
            requireBackTranslation = true
        )
        assertTrue(draftSystem.contains("1. 【最高优先级 · 目标输出语言硬约束】"))
        assertTrue(draftSystem.contains("上海话"))
        assertTrue(draftSystem.contains("backTranslation"))

        val judge = JudgeResult(
            intent = "随口寒暄",
            confidence = 0.9f,
            subtext = "朋友关心你吃过晚饭没",
            risk = 1,
            riskReason = "轻松自然回应即可",
            pacing = "轻松接话",
            recommendedTones = listOf("自然接话"),
            detectedOtherLanguage = "ZH_SH",
            originalGistInUiLang = "对方问你吃过晚饭了没"
        )
        val draftUser = PromptBuilder.buildDraftUserPrompt(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "[对方] 侬晚饭吃过伐",
            persona = PersonaProfile.GENERIC,
            judge = judge,
            selectedTone = pack.tones.first(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH_SH
        )
        assertTrue(draftUser.contains("【目标输出语言】上海话"))
        assertTrue(draftUser.contains("侬吃过饭伐"))

        val refineUser = PromptBuilder.buildRefineUserPrompt(
            baseReply = "晓得了 明朝见",
            refineInstruction = "语气再轻松一点",
            contextText = "[对方] 明朝老地方碰头伐",
            persona = PersonaProfile.GENERIC,
            judge = judge,
            selectedTone = pack.tones.first(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH_SH
        )
        assertTrue(refineUser.contains("【目标输出语言】上海话"))

        val voicePolishSystem = PromptBuilder.buildVoicePolishSystemPrompt(
            selfProfile = SelfProfile(),
            scenarioPack = pack,
            replyLanguage = ReplyLanguage.ZH_SH,
            uiLanguage = AppLanguage.ZH_CN,
            requireBackTranslation = true
        )
        assertTrue(voicePolishSystem.contains("说普通话跨语言润色为地道上海话"))
        assertTrue(voicePolishSystem.contains("勿要紧额 覅客气 明朝再讲"))
        assertTrue(voicePolishSystem.contains("backTranslation"))

        val voicePolishUser = PromptBuilder.buildVoicePolishUserPrompt(
            spokenNativeThought = "告诉他没关系不用客气，明天再说",
            chatContext = "",
            persona = PersonaProfile.GENERIC,
            judge = null,
            selectedTone = pack.tones.first(),
            targetLanguage = ReplyLanguage.ZH_SH,
            scenarioPack = pack
        )
        assertTrue(voicePolishUser.contains("【目标输出语言】上海话"))
        assertTrue(voicePolishUser.contains("告诉他没关系不用客气"))
    }

    // =========================================================================
    // 2. CrossLingualResolver & Pipeline End-to-End ZH_SH Handling
    // =========================================================================

    @Test
    fun crossLingualResolver_autoFollowsZhShAndEnablesBackTranslationInAllUiLanguages() {
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("ZH_SH"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("zh-sh"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("wuu"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("Shanghainese"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("上海话"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("沪语"))
        assertEquals("ZH_SH", CrossLingualResolver.normalizeLanguageCode("吴语"))

        // AUTO follows detected ZH_SH
        assertEquals(
            ReplyLanguage.ZH_SH,
            CrossLingualResolver.resolveTargetReplyLanguage(ReplyLanguage.AUTO, "ZH_SH", AppLanguage.ZH_CN)
        )
        assertEquals(
            ReplyLanguage.ZH_SH,
            CrossLingualResolver.resolveTargetReplyLanguage(ReplyLanguage.AUTO, "上海话", AppLanguage.EN)
        )

        // Back-translation enabled for ZH_SH across ZH_CN, ZH_HK, and EN interfaces
        assertTrue(CrossLingualResolver.needsBackTranslation(ReplyLanguage.ZH_SH, AppLanguage.ZH_CN))
        assertTrue(CrossLingualResolver.needsBackTranslation(ReplyLanguage.ZH_SH, AppLanguage.ZH_HK))
        assertTrue(CrossLingualResolver.needsBackTranslation(ReplyLanguage.ZH_SH, AppLanguage.EN))

        // Original gist banner stays visible when partner sends Shanghainese
        assertTrue(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "ZH_SH",
                originalGistInUiLang = "对方问你今晚有空吃饭吗",
                uiLanguage = AppLanguage.ZH_CN
            )
        )
        assertTrue(
            CrossLingualResolver.shouldDisplayOriginalGist(
                detectedOtherLanguage = "ZH_SH",
                originalGistInUiLang = "對方問你今晚得唔得閒食飯",
                uiLanguage = AppLanguage.ZH_HK
            )
        )

        // Strict commit invariant: ONLY Shanghainese text is committed, never backTranslation
        val candidate = ReplyCandidate(
            text = "勿要紧额 覅客气 明朝再讲",
            fitScore = 94,
            angle = "随和接话",
            backTranslation = "没关系不用客气，明天再说"
        )
        assertEquals("勿要紧额 覅客气 明朝再讲", CrossLingualResolver.commitPayloadFor(candidate))
        assertFalse(CrossLingualResolver.commitPayloadFor(candidate).contains("没关系"))
    }

    @Test
    fun pipelineExecuteAndVoicePolish_flowZhShWithBackTranslation() = runTest {
        val capturedSystems = mutableListOf<String>()
        val capturedUsers = mutableListOf<String>()
        val fakeGateway = object : LlmGateway {
            var callCount = 0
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
                capturedSystems.add(systemPrompt)
                capturedUsers.add(userPrompt)
                return when (callCount) {
                    1 -> """
                        {
                          "intent": "随口寒暄",
                          "confidence": 0.92,
                          "detectedOtherLanguage": "ZH_SH",
                          "originalGistInUiLang": "对方问你今天下班早不早",
                          "subtext": "熟人轻松打招呼",
                          "risk": 1,
                          "riskReason": "自然回话即可",
                          "pacing": "轻松接话",
                          "recommendedTones": ["自然接话"]
                        }
                    """.trimIndent()
                    else -> """
                        {
                          "candidates": [
                            {
                              "text": "今朝还好 呒没加班 侬哪能",
                              "fitScore": 95,
                              "angle": "自然互问",
                              "backTranslation": "今天还好，没有加班，你怎么样"
                            }
                          ]
                        }
                    """.trimIndent()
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
                ConnectionTestResult(true, 10L, "OK")
        }

        val pipeline = JudgeDraftPipeline(fakeGateway, JudgeCache())
        val resp = pipeline.execute(
            mode = AssistMode.CLIPBOARD_REPLY,
            contextText = "[对方] 今朝下班早伐",
            persona = PersonaProfile.GENERIC,
            tones = BuiltInScenarioPacks.friends.tones,
            config = AiConfig(replyLanguage = ReplyLanguage.AUTO, appLanguage = AppLanguage.ZH_CN),
            apiKey = "test-key",
            scenarioPack = BuiltInScenarioPacks.friends,
            forceRefreshJudge = true
        )

        assertEquals("ZH_SH", resp.judge.detectedOtherLanguage)
        assertTrue(capturedSystems[1].contains("backTranslation"))
        assertTrue(capturedUsers[1].contains("【目标输出语言】上海话"))
        assertEquals("今朝还好 呒没加班 侬哪能", resp.candidates.first().text)
        assertEquals("今天还好，没有加班，你怎么样", resp.candidates.first().backTranslation)

        val voiceResp = pipeline.executeVoicePolish(
            spokenNativeThought = "今天没加班，你呢",
            chatContext = "",
            existingJudge = null,
            persona = PersonaProfile.GENERIC,
            tones = BuiltInScenarioPacks.friends.tones,
            activeToneName = null,
            config = AiConfig(replyLanguage = ReplyLanguage.ZH_SH, appLanguage = AppLanguage.ZH_CN),
            apiKey = "test-key",
            scenarioPack = BuiltInScenarioPacks.friends
        )
        assertEquals("ZH_SH", voiceResp.judge.detectedOtherLanguage)
        assertTrue(capturedSystems[2].contains("backTranslation"))
        assertTrue(capturedUsers[2].contains("【目标输出语言】上海话"))
    }

    // =========================================================================
    // 3. WenetSpeech-Wu Offline Model Spec, Extraction, Config & Serialization
    // =========================================================================

    @Test
    fun wenetSpeechWuModelSpec_pathsMirrorUrlAndTarBz2Extraction() {
        val svSpec = LocalAsrModelManager.specFor(LocalAsrModelType.SENSEVOICE_MULTI)
        val wuSpec = LocalAsrModelManager.specFor(LocalAsrModelType.WENETSPEECH_WU)

        assertNotEquals(svSpec.subdir, wuSpec.subdir)
        assertEquals("asr_models/wenetspeech_wu", wuSpec.subdir)
        assertEquals(
            "sherpa-onnx-wenetspeech-wu-u2pp-conformer-ctc-zh-int8-2026-02-03.tar.bz2",
            wuSpec.archiveFileName
        )
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-wenetspeech-wu-u2pp-conformer-ctc-zh-int8-2026-02-03.tar.bz2",
            LocalAsrModelManager.resolveDownloadUrl("", LocalAsrModelType.WENETSPEECH_WU)
        )
        assertEquals(
            "https://mirror.example.com/${wuSpec.downloadUrl}",
            LocalAsrModelManager.resolveDownloadUrl("https://mirror.example.com/", LocalAsrModelType.WENETSPEECH_WU)
        )

        val archive = tempFolder.newFile("wenetspeech-wu-test.tar.bz2")
        val targetDir = tempFolder.newFolder("wenetspeech_wu_out")
        FileOutputStream(archive).use { fos ->
            BZip2CompressorOutputStream(fos).use { bz2 ->
                TarArchiveOutputStream(bz2).use { tar ->
                    fun addEntry(path: String, bytes: ByteArray) {
                        val entry = TarArchiveEntry(path)
                        entry.size = bytes.size.toLong()
                        tar.putArchiveEntry(entry)
                        tar.write(bytes)
                        tar.closeArchiveEntry()
                    }
                    val root = "sherpa-onnx-wenetspeech-wu-u2pp-conformer-ctc-zh-int8-2026-02-03"
                    addEntry("$root/README.md", "wu readme".toByteArray())
                    addEntry("$root/test_wavs/1.wav", ByteArray(64))
                    addEntry("$root/model.int8.onnx", ByteArray(512) { 3 })
                    addEntry("$root/tokens.txt", "<blank> 0\n<unk> 1\n侬 2\n".toByteArray())
                }
            }
        }

        val res = LocalAsrModelManager.extractTarBz2KeepingRequired(
            archiveFile = archive,
            targetDir = targetDir,
            minModelBytes = 256L,
            minTokensBytes = 8L
        )
        assertTrue("WenetSpeech-Wu extraction must succeed", res.isSuccess)
        assertTrue(
            LocalAsrModelManager.isModelDirReady(
                dir = targetDir,
                minModelBytes = 256L,
                minTokensBytes = 8L,
                modelType = LocalAsrModelType.WENETSPEECH_WU
            )
        )
        assertFalse(File(targetDir, "README.md").exists())
        assertFalse(File(targetDir, "1.wav").exists())
    }

    @Test
    fun sherpaRecognizerConfigFactory_wiresWenetCtcForWuAndSenseVoiceForMulti() {
        val wuCfg = LocalSenseVoiceRecognizer.buildRecognizerConfig(
            modelType = LocalAsrModelType.WENETSPEECH_WU,
            modelPath = "/data/user/0/com.cuekey.keyboard/files/asr_models/wenetspeech_wu/model.int8.onnx",
            tokensPath = "/data/user/0/com.cuekey.keyboard/files/asr_models/wenetspeech_wu/tokens.txt",
            sampleRate = 16000,
            numThreads = 3
        )
        assertEquals(16000, wuCfg.featConfig.sampleRate)
        assertEquals(80, wuCfg.featConfig.featureDim)
        assertEquals("greedy_search", wuCfg.decodingMethod)
        assertEquals(
            "/data/user/0/com.cuekey.keyboard/files/asr_models/wenetspeech_wu/model.int8.onnx",
            wuCfg.modelConfig.wenetCtc.model
        )
        assertEquals("", wuCfg.modelConfig.senseVoice.model)
        assertEquals(
            "/data/user/0/com.cuekey.keyboard/files/asr_models/wenetspeech_wu/tokens.txt",
            wuCfg.modelConfig.tokens
        )
        assertEquals(3, wuCfg.modelConfig.numThreads)

        val svCfg = LocalSenseVoiceRecognizer.buildRecognizerConfig(
            modelType = LocalAsrModelType.SENSEVOICE_MULTI,
            modelPath = "/data/user/0/com.cuekey.keyboard/files/asr_models/sensevoice/model.int8.onnx",
            tokensPath = "/data/user/0/com.cuekey.keyboard/files/asr_models/sensevoice/tokens.txt",
            sampleRate = 16000,
            numThreads = 2
        )
        assertEquals(
            "/data/user/0/com.cuekey.keyboard/files/asr_models/sensevoice/model.int8.onnx",
            svCfg.modelConfig.senseVoice.model
        )
        assertEquals("", svCfg.modelConfig.wenetCtc.model)
        assertEquals("auto", svCfg.modelConfig.senseVoice.language)
        assertTrue(svCfg.modelConfig.senseVoice.useInverseTextNormalization)
    }

    @Test
    fun aiConfigAndBackup_serializeZhShAndLocalAsrModelTypeWithLegacyFallback() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val cfg = AiConfig(
            replyLanguage = ReplyLanguage.ZH_SH,
            localAsrModelType = LocalAsrModelType.WENETSPEECH_WU
        )
        val encoded = json.encodeToString(cfg)
        val decoded = json.decodeFromString<AiConfig>(encoded)
        assertEquals(ReplyLanguage.ZH_SH, decoded.replyLanguage)
        assertEquals(LocalAsrModelType.WENETSPEECH_WU, decoded.localAsrModelType)

        // Legacy backup without localAsrModelType defaults cleanly to SENSEVOICE_MULTI
        val bundle = AppBackupBundle(
            config = cfg,
            selfProfile = SelfProfile(),
            personas = PersonaProfile.defaults(),
            activePersonaId = PersonaProfile.defaults().first().id,
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_DATING
        )
        val exported = LocalBackupCodec.exportToJson(bundle)
        val legacyJson = exported.replace(Regex("\"localAsrModelType\"\\s*:\\s*\"[^\"]+\",?\\s*"), "")
        assertFalse(legacyJson.contains("localAsrModelType"))
        val restored = LocalBackupCodec.parseFromJson(legacyJson).getOrThrow()
        assertEquals(LocalAsrModelType.SENSEVOICE_MULTI, restored.config.localAsrModelType)
        assertEquals(ReplyLanguage.ZH_SH, restored.config.replyLanguage)
    }
}
