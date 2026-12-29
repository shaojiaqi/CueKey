package com.cuekey.keyboard.core

import com.cuekey.keyboard.media.ChatScreenshotLayoutParser
import com.cuekey.keyboard.media.MessageSpeaker
import com.cuekey.keyboard.media.OcrTextLine
import com.cuekey.keyboard.media.PixelToneHint
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.ColorPalette
import com.cuekey.keyboard.model.LocalAsrModelType
import com.cuekey.keyboard.model.OneTapCapturePreference
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.ScreenshotEngineMode
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.ThemeMode
import com.cuekey.keyboard.model.VoiceEngineType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Cross-platform Golden Corpus Differential Tests + Deterministic Property-Based Tests (Item 63).
 *
 * Loads `app/src/test/resources/shared_golden_corpus.json` (shared schemaVersion=1 with iOS)
 * to guarantee Android & iOS stay 100% aligned on OCR layout parsing, candidate sanitization,
 * backup compatibility, and invariant properties.
 */
class SharedGoldenDifferentialTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun loadCorpus(): JsonObject {
        val stream = javaClass.classLoader?.getResourceAsStream("shared_golden_corpus.json")
        assertNotNull("Missing app/src/test/resources/shared_golden_corpus.json", stream)
        val text = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = json.parseToJsonElement(text).jsonObject
        assertEquals(1, root["schemaVersion"]?.jsonPrimitive?.int)
        return root
    }

    // =========================================================================
    // 1. Cross-Platform OCR Layout Golden Differential Cases (6 cases)
    // =========================================================================

    @Test
    fun goldenCorpus_ocrLayoutCasesMatchExpectedParity() {
        val cases = loadCorpus()["ocr_layout_cases"]!!.jsonArray
        assertEquals(6, cases.size)

        for (caseElem in cases) {
            val c = caseElem.jsonObject
            val id = c["id"]!!.jsonPrimitive.content
            val lines = c["lines"]!!.jsonArray.map { lineElem ->
                val l = lineElem.jsonObject
                OcrTextLine(
                    text = l["text"]!!.jsonPrimitive.content,
                    leftRatio = l["left"]!!.jsonPrimitive.float,
                    topRatio = l["top"]!!.jsonPrimitive.float,
                    rightRatio = l["right"]!!.jsonPrimitive.float,
                    bottomRatio = l["bottom"]!!.jsonPrimitive.float,
                    pixelToneHint = PixelToneHint.valueOf(l["tone"]?.jsonPrimitive?.content ?: "UNKNOWN")
                )
            }
            val expected = c["expected"]!!.jsonObject
            val parsed = ChatScreenshotLayoutParser.parse(lines)

            expected["detectedContactName"]?.jsonPrimitive?.content?.let { expectedName ->
                assertEquals("[$id] detectedContactName mismatch", expectedName, parsed.detectedContactName)
            }
            expected["isGroupChat"]?.jsonPrimitive?.boolean?.let { expectedGroup ->
                assertEquals("[$id] isGroupChat mismatch", expectedGroup, parsed.isGroupChat)
            }
            expected["looksLikeImageHeavy"]?.jsonPrimitive?.boolean?.let { expectedHeavy ->
                assertEquals("[$id] looksLikeImageHeavy mismatch", expectedHeavy, parsed.looksLikeImageHeavy)
            }
            expected["messageCount"]?.jsonPrimitive?.int?.let { expectedCount ->
                assertEquals(
                    "[$id] messageCount mismatch; transcript=\n${parsed.formattedTranscript}",
                    expectedCount,
                    parsed.messages.size
                )
            }
            expected["lastSpeaker"]?.jsonPrimitive?.content?.let { expectedLast ->
                assertTrue("[$id] expected non-empty messages", parsed.messages.isNotEmpty())
                assertEquals(
                    "[$id] lastSpeaker mismatch",
                    MessageSpeaker.valueOf(expectedLast),
                    parsed.messages.last().speaker
                )
            }
            (expected["timestamps"] as? JsonArray)?.let { tsArr ->
                val expectedTs = tsArr.map { it.jsonPrimitive.content }
                assertEquals("[$id] timestamps mismatch", expectedTs, parsed.timestamps)
                for (ts in expectedTs) {
                    assertTrue("[$id] transcript missing timestamp $ts", parsed.formattedTranscript.contains("[时间: $ts]"))
                }
            }
            (expected["mustNotContain"] as? JsonArray)?.forEach { token ->
                val forbidden = token.jsonPrimitive.content
                assertFalse(
                    "[$id] transcript must NOT contain '$forbidden', got:\n${parsed.formattedTranscript}",
                    parsed.formattedTranscript.contains(forbidden)
                )
            }
            (expected["mustContain"] as? JsonArray)?.forEach { token ->
                val required = token.jsonPrimitive.content
                assertTrue(
                    "[$id] transcript must contain '$required', got:\n${parsed.formattedTranscript}",
                    parsed.formattedTranscript.contains(required)
                )
            }
            (expected["messages"] as? JsonArray)?.forEachIndexed { idx, msgElem ->
                val m = msgElem.jsonObject
                assertEquals(
                    "[$id] message[$idx].speaker mismatch",
                    MessageSpeaker.valueOf(m["speaker"]!!.jsonPrimitive.content),
                    parsed.messages[idx].speaker
                )
                assertEquals(
                    "[$id] message[$idx].text mismatch",
                    m["text"]!!.jsonPrimitive.content,
                    parsed.messages[idx].text
                )
            }
        }
    }

    // =========================================================================
    // 2. Cross-Platform CandidateSanitizer Golden Cases (5 cases) + PromptBuilder Parity
    // =========================================================================

    @Test
    fun goldenCorpus_sanitizerCasesMatchExpectedParity() {
        val cases = loadCorpus()["sanitizer_cases"]!!.jsonArray
        assertEquals(5, cases.size)

        for (caseElem in cases) {
            val c = caseElem.jsonObject
            val id = c["id"]!!.jsonPrimitive.content
            val packId = c["scenarioPackId"]!!.jsonPrimitive.content
            val input = c["input"]!!.jsonPrimitive.content
            val expected = c["expected"]!!.jsonPrimitive.content

            val actual = CandidateSanitizer.cleanReplyText(input, packId)
            assertEquals("[$id] cleanReplyText mismatch", expected, actual)
            assertEquals("[$id] cleanReplyText must be idempotent", actual, CandidateSanitizer.cleanReplyText(actual, packId))
        }
    }

    @Test
    fun promptBuilder_usesNaturalChinesePunctuationAndFirstPersonTrailingSelfLock() {
        val friendsPrompt = PromptBuilder.buildDraftSystemPrompt(
            scenarioPack = BuiltInScenarioPacks.friends,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(friendsPrompt.contains("保留自然的句内中文逗号「，」与问号「？」"))
        assertTrue(friendsPrompt.contains("别捧杀，我连需求都没看"))
        assertTrue(friendsPrompt.contains("先点顿好的，明天再撕"))
        assertTrue(friendsPrompt.contains("周中晚上去人少点，你想看哪个展？"))
        assertTrue(friendsPrompt.contains("第一人称续聊视角锁"))
        assertFalse("Few-Shot must not substitute spaces for natural Chinese commas", friendsPrompt.contains("别捧杀 我连需求都没看"))
        assertFalse("Few-Shot must not substitute spaces for natural Chinese commas", friendsPrompt.contains("周中晚上去人少点 你想看哪个展"))
    }

    // =========================================================================
    // 3. Cross-Platform Backup Compatibility Golden Cases (2 cases)
    // =========================================================================

    @Test
    fun goldenCorpus_backupCompatCasesDecodeLosslesslyAndRoundTrip() {
        val cases = loadCorpus()["backup_compat_cases"]!!.jsonArray
        assertEquals(2, cases.size)

        for (caseElem in cases) {
            val c = caseElem.jsonObject
            val id = c["id"]!!.jsonPrimitive.content
            val rawJson = c["json"]!!.jsonPrimitive.content
            val expected = c["expected"]!!.jsonObject

            val parsedResult = LocalBackupCodec.parseFromJson(rawJson)
            assertTrue("[$id] parseFromJson failed: ${parsedResult.exceptionOrNull()}", parsedResult.isSuccess)
            val bundle = parsedResult.getOrThrow()

            assertEquals("[$id] apiKeysExcluded", expected["apiKeysExcluded"]!!.jsonPrimitive.boolean, bundle.apiKeysExcluded)
            assertEquals("[$id] baseUrl", expected["baseUrl"]!!.jsonPrimitive.content, bundle.config.baseUrl)
            assertEquals("[$id] textModel", expected["textModel"]!!.jsonPrimitive.content, bundle.config.textModel)
            assertTrue("[$id] minPersonaCount", bundle.personas.size >= expected["minPersonaCount"]!!.jsonPrimitive.int)
            assertTrue("[$id] minScenarioPackCount", bundle.scenarioPacks.size >= expected["minScenarioPackCount"]!!.jsonPrimitive.int)

            expected["activePersonaId"]?.jsonPrimitive?.content?.let {
                assertEquals("[$id] activePersonaId", it, bundle.activePersonaId)
            }
            expected["activeScenarioPackId"]?.jsonPrimitive?.content?.let {
                assertEquals("[$id] activeScenarioPackId", it, bundle.activeScenarioPackId)
            }
            expected["keyboardHeightPercent"]?.jsonPrimitive?.int?.let {
                assertEquals("[$id] keyboardHeightPercent", it, bundle.config.keyboardHeightPercent)
            }
            expected["selfFacts"]?.jsonPrimitive?.content?.let {
                assertEquals("[$id] selfFacts", it, bundle.selfProfile.facts)
            }
            expected["hotwords"]?.jsonPrimitive?.content?.let {
                assertEquals("[$id] hotwords", it, bundle.config.voiceHotwordsAndReplacements)
            }

            // Full round-trip identity check
            val reEncoded = LocalBackupCodec.exportToJson(bundle)
            assertFalse("[$id] exported backup must never contain apiKey field", reEncoded.contains("\"apiKey\""))
            val roundTripped = LocalBackupCodec.parseFromJson(reEncoded).getOrThrow()
            assertEquals("[$id] round-trip bundle equality failed", bundle, roundTripped)
        }
    }

    // =========================================================================
    // 4. Deterministic Property-Based Tests (Fixed Seed, 100 Cases Each)
    // =========================================================================

    @Test
    fun property_localBackupCodec_100RandomConfigsRoundTripIdentity() {
        val rng = Random(20260420L)
        val baseUrls = listOf(
            AiConfig.DEFAULT_SILICONFLOW_BASE_URL,
            "https://api.openai.com/v1",
            "https://example.invalid/v1"
        )
        val models = listOf(
            AiConfig.DEFAULT_TEXT_MODEL,
            AiConfig.DEFAULT_FALLBACK_TEXT_MODEL,
            "Qwen/Qwen3-30B-A3B-Instruct-2507",
            "gpt-4o-mini"
        )
        val hotwordSamples = listOf(
            "",
            "CueKey, Odoo, Orca",
            "分词=分寸, 库key=CueKey",
            "DeepSeek, SenseVoice, 上海话=沪语"
        )

        repeat(100) { iter ->
            val rawHeight = rng.nextInt(10, 90)
            val cfg = AiConfig(
                baseUrl = baseUrls[rng.nextInt(baseUrls.size)],
                textModel = models[rng.nextInt(models.size)],
                fallbackTextModel = if (rng.nextBoolean()) models[rng.nextInt(models.size)] else "",
                visionModel = AiConfig.DEFAULT_VISION_MODEL,
                asrModel = if (rng.nextBoolean()) AiConfig.DEFAULT_ASR_MODEL else AiConfig.ALT_ASR_MODEL_QWEN3,
                voiceEngineType = VoiceEngineType.entries[rng.nextInt(VoiceEngineType.entries.size)],
                localAsrModelType = LocalAsrModelType.entries[rng.nextInt(LocalAsrModelType.entries.size)],
                voiceAutoCleanFillers = rng.nextBoolean(),
                voiceHotwordsAndReplacements = hotwordSamples[rng.nextInt(hotwordSamples.size)],
                disableThinking = rng.nextBoolean(),
                enableJevTrackB = rng.nextBoolean(),
                jevBaseUrl = if (rng.nextBoolean()) "https://jev.example.invalid" else "",
                jevModel = if (rng.nextBoolean()) "systemone" else "systemtwo",
                replyLanguage = ReplyLanguage.entries[rng.nextInt(ReplyLanguage.entries.size)],
                screenshotEngineMode = ScreenshotEngineMode.entries[rng.nextInt(ScreenshotEngineMode.entries.size)],
                oneTapCapturePreference = OneTapCapturePreference.entries[rng.nextInt(OneTapCapturePreference.entries.size)],
                keyboardHeightPercent = rawHeight,
                themeMode = ThemeMode.entries[rng.nextInt(ThemeMode.entries.size)],
                colorPalette = ColorPalette.entries[rng.nextInt(ColorPalette.entries.size)],
                appLanguage = AppLanguage.entries[rng.nextInt(AppLanguage.entries.size)],
                updateMirrorPrefix = if (rng.nextBoolean()) "https://mirror.example.invalid/" else ""
            )

            val personas = PersonaProfile.defaults()
            val packs = BuiltInScenarioPacks.all()
            val bundle = AppBackupBundle(
                schemaVersion = AppBackupBundle.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = 1_770_000_000_000L + iter * 1000L,
                apiKeysExcluded = rng.nextBoolean(),
                config = cfg,
                selfProfile = SelfProfile(
                    facts = if (rng.nextBoolean()) "常驻城市_$iter" else "",
                    styleAndTaboos = if (rng.nextBoolean()) "不用咱俩_$iter" else "",
                    strictNoFabrication = rng.nextBoolean()
                ),
                personas = personas,
                activePersonaId = personas[rng.nextInt(personas.size)].id,
                scenarioPacks = packs,
                activeScenarioPackId = packs[rng.nextInt(packs.size)].id,
                appPackageBindings = mapOf("com.example.chat$iter" to packs[rng.nextInt(packs.size)].id)
            )

            val exported = LocalBackupCodec.exportToJson(bundle)
            assertFalse("[iter=$iter] must never leak apiKey", exported.contains("\"apiKey\""))
            val decoded = LocalBackupCodec.parseFromJson(exported).getOrThrow()

            val expectedNormalized = bundle.copy(
                apiKeysExcluded = true,
                config = bundle.config.withNormalizedKeyboardHeight()
            )
            assertEquals("[iter=$iter] round-trip identity failed", expectedNormalized, decoded)
            assertTrue(
                "[iter=$iter] keyboardHeightPercent out of bounds: ${decoded.config.keyboardHeightPercent}",
                decoded.config.keyboardHeightPercent in AiConfig.MIN_KEYBOARD_HEIGHT_PERCENT..AiConfig.MAX_KEYBOARD_HEIGHT_PERCENT
            )
        }
    }

    @Test
    fun property_candidateSanitizer_100RandomDirtyStringsPreservePunctuationAndIdempotency() {
        val rng = Random(20260420L)
        val prefixes = listOf("", "1. ", "2) ", "3、", "建议1. ", "候选2：", "回复3:", "- ", "• ")
        val quotePairs = listOf("" to "", "\"" to "\"", "“" to "”", "「" to "」", "『" to "』")
        val bodies = listOf(
            "账号还找得回来吗？还是只能重来",
            "昨天睡着了，不知道在打什么，要重新注册一个",
            "收到，我下午三点前把方案发过去",
            "周中晚上去人少点，你想看哪个展？",
            "先点顿好的，明天再撕",
            "太棒了",
            "没问题，一会儿直接发你"
        )
        val suffixes = listOf("", "。", "！", "！！！", "？？", "！。", "  ")
        val scenarios = listOf(
            BuiltInScenarioPacks.ID_FRIENDS,
            BuiltInScenarioPacks.ID_DATING,
            BuiltInScenarioPacks.ID_WORKPLACE,
            null
        )

        repeat(100) { iter ->
            val prefix1 = prefixes[rng.nextInt(prefixes.size)]
            val prefix2 = if (rng.nextBoolean()) prefixes[rng.nextInt(prefixes.size)] else ""
            val (qOpen, qClose) = quotePairs[rng.nextInt(quotePairs.size)]
            val body = bodies[rng.nextInt(bodies.size)]
            val suffix = suffixes[rng.nextInt(suffixes.size)]
            val scenario = scenarios[rng.nextInt(scenarios.size)]
            val mdOpen = if (rng.nextBoolean()) "**" else ""
            val mdClose = mdOpen

            val dirty = "  $prefix1$qOpen$mdOpen$prefix2$body$suffix$mdClose$qClose  "
            val cleaned = CandidateSanitizer.cleanReplyText(dirty, scenario)

            // 1. Never crashes & strips markdown / suggestion prefixes
            assertFalse("[iter=$iter] leaked '**' in '$cleaned'", cleaned.contains("**"))
            assertFalse("[iter=$iter] leaked '__' in '$cleaned'", cleaned.contains("__"))
            assertFalse("[iter=$iter] leaked backtick in '$cleaned'", cleaned.contains("`"))
            assertFalse(
                "[iter=$iter] leaked '建议1.' prefix in '$cleaned'",
                cleaned.startsWith("建议1.") || cleaned.startsWith("建议1")
            )

            // 2. Never swallows internal Chinese comma '，' or question mark '？' present in original body
            if (body.contains("，")) {
                assertTrue("[iter=$iter] swallowed internal '，' from '$dirty' -> '$cleaned'", cleaned.contains("，"))
            }
            if (body.contains("？")) {
                assertTrue("[iter=$iter] swallowed internal '？' from '$dirty' -> '$cleaned'", cleaned.contains("？"))
            }

            // 3. No repeated '！！！' or '？？'
            assertFalse("[iter=$iter] repeated bangs remained in '$cleaned'", cleaned.contains("！！"))
            assertFalse("[iter=$iter] repeated questions remained in '$cleaned'", cleaned.contains("？？"))

            // 4. Strict idempotency: clean(clean(x)) == clean(x)
            val cleanedTwice = CandidateSanitizer.cleanReplyText(cleaned, scenario)
            assertEquals(
                "[iter=$iter] cleanReplyText not idempotent for scenario=$scenario dirty='$dirty'",
                cleaned,
                cleanedTwice
            )
        }
    }
}
