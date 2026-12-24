package com.cuekey.keyboard.voice

import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.AppBackupBundle
import com.cuekey.keyboard.core.JudgeDraftPipeline
import com.cuekey.keyboard.core.LocalBackupCodec
import com.cuekey.keyboard.core.PromptBuilder
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.AppLanguage
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.ReplyLanguage
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.VoiceEngineType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class V220VoiceEnginesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun voiceEngineTypeSerializationAndLegacyBackupBackwardCompatibility() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val cfg = AiConfig(voiceEngineType = VoiceEngineType.LOCAL_SHERPA_SENSEVOICE)
        val encoded = json.encodeToString(cfg)
        val decoded = json.decodeFromString<AiConfig>(encoded)
        assertEquals(VoiceEngineType.LOCAL_SHERPA_SENSEVOICE, decoded.voiceEngineType)

        // Legacy backup JSON without voiceEngineType field must default cleanly to CLOUD_ASR
        val bundle = AppBackupBundle(
            config = cfg,
            selfProfile = SelfProfile(),
            personas = PersonaProfile.defaults(),
            activePersonaId = PersonaProfile.defaults().first().id,
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_DATING
        )
        val exported = LocalBackupCodec.exportToJson(bundle)
        val legacyBackupJson = exported.replace(Regex("\"voiceEngineType\"\\s*:\\s*\"[^\"]+\",?\\s*"), "")
        assertFalse(legacyBackupJson.contains("voiceEngineType"))
        val parsed = LocalBackupCodec.parseFromJson(legacyBackupJson)
        assertTrue(parsed.isSuccess)
        assertEquals(VoiceEngineType.CLOUD_ASR, parsed.getOrThrow().config.voiceEngineType)

        // Round-trip modern backup preserves LOCAL_SHERPA_SENSEVOICE
        val reimported = LocalBackupCodec.parseFromJson(exported).getOrThrow()
        assertEquals(VoiceEngineType.LOCAL_SHERPA_SENSEVOICE, reimported.config.voiceEngineType)
    }

    @Test
    fun pcm16LeToFloat32NormalizationAndWavDecoding() {
        // Test 0, +16384 (+0.5f), -32768 (-1.0f), +32767 (~+1.0f)
        val samples = shortArrayOf(0, 16384, Short.MIN_VALUE, Short.MAX_VALUE)
        val pcm = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            pcm[i * 2] = (v and 0xFF).toByte()
            pcm[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }

        val floats = WavEncoder.pcm16LeToFloatArray(pcm)
        assertEquals(4, floats.size)
        assertEquals(0.0f, floats[0], 0.0001f)
        assertEquals(0.5f, floats[1], 0.0001f)
        assertEquals(-1.0f, floats[2], 0.0001f)
        assertEquals(32767f / 32768f, floats[3], 0.0001f)

        // Wrap in WAV header and verify wavBytesToFloatArray recovers exact float samples
        val wav = WavEncoder.encodePcm16MonoToWav(pcm, 16000)
        val fromWav = WavEncoder.wavBytesToFloatArray(wav)
        assertEquals(4, fromWav.size)
        assertEquals(0.5f, fromWav[1], 0.0001f)
        assertEquals(-1.0f, fromWav[2], 0.0001f)
    }

    @Test
    fun modelManagerDirectoryIntegrityAndMirrorUrlResolution() {
        // Mirror URL resolution
        val direct = LocalAsrModelManager.resolveDownloadUrl("")
        assertEquals(LocalAsrModelManager.DEFAULT_MODEL_DOWNLOAD_URL, direct)
        val mirrored = LocalAsrModelManager.resolveDownloadUrl("https://ghproxy.example.com")
        assertEquals("https://ghproxy.example.com/${LocalAsrModelManager.DEFAULT_MODEL_DOWNLOAD_URL}", mirrored)
        val mirroredSlash = LocalAsrModelManager.resolveDownloadUrl("https://ghproxy.example.com/")
        assertEquals(mirrored, mirroredSlash)

        // Integrity checks
        val modelDir = tempFolder.newFolder("sensevoice")
        assertFalse("Empty directory must not be ready", LocalAsrModelManager.isModelDirReady(modelDir, 100, 10))

        // Only model file (missing tokens.txt) -> not ready
        File(modelDir, LocalAsrModelManager.MODEL_FILE_NAME).writeBytes(ByteArray(200))
        assertFalse("Missing tokens.txt must not be ready", LocalAsrModelManager.isModelDirReady(modelDir, 100, 10))

        // Add tiny/corrupted tokens.txt -> not ready
        File(modelDir, LocalAsrModelManager.TOKENS_FILE_NAME).writeBytes(ByteArray(3))
        assertFalse("Tiny tokens.txt must not be ready", LocalAsrModelManager.isModelDirReady(modelDir, 100, 10))

        // Valid both files -> ready
        File(modelDir, LocalAsrModelManager.TOKENS_FILE_NAME).writeBytes(ByteArray(64))
        assertTrue("Both valid files must report ready", LocalAsrModelManager.isModelDirReady(modelDir, 100, 10))
        assertEquals(264L, LocalAsrModelManager.computeModelSizeBytes(modelDir))
    }

    @Test
    fun tarBz2ExtractorKeepsOnlyRequiredModelAndTokensFiles() {
        val archive = tempFolder.newFile("sensevoice-test.tar.bz2")
        val targetDir = tempFolder.newFolder("extracted")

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
                    addEntry("sherpa-onnx-sense-voice/README.md", "ignored readme".toByteArray())
                    addEntry("sherpa-onnx-sense-voice/model.int8.onnx", ByteArray(512) { 7 })
                    addEntry("sherpa-onnx-sense-voice/tokens.txt", "0 <blk>\n1 你\n2 好\n".toByteArray())
                    addEntry("sherpa-onnx-sense-voice/test_wavs/zh.wav", ByteArray(128))
                }
            }
        }

        val res = LocalAsrModelManager.extractTarBz2KeepingRequired(
            archiveFile = archive,
            targetDir = targetDir,
            minModelBytes = 256L,
            minTokensBytes = 8L
        )
        assertTrue("Extraction should succeed", res.isSuccess)
        assertTrue(File(targetDir, "model.int8.onnx").exists())
        assertTrue(File(targetDir, "tokens.txt").exists())
        assertFalse("Unneeded README.md must not be kept", File(targetDir, "README.md").exists())
        assertFalse("Unneeded test wavs must not be kept", File(targetDir, "zh.wav").exists())
    }

    @Test
    fun voicePolishSystemPromptEnforcesFirstPersonStanceAndNoReplyingToUser() {
        val sys = PromptBuilder.buildVoicePolishSystemPrompt(
            scenarioPack = BuiltInScenarioPacks.friends,
            replyLanguage = ReplyLanguage.ZH
        )
        assertTrue(sys.contains("严禁立场反转"))
        assertTrue(sys.contains("严禁回答、评价、附和或顺着接茬这段语音"))
        assertTrue(sys.contains("WhatsApp也能用啊"))
        assertTrue(sys.contains("第一人称"))

        val usr = PromptBuilder.buildVoicePolishUserPrompt(
            spokenNativeThought = "WhatsApp也能用啊",
            chatContext = "",
            persona = PersonaProfile.GENERIC,
            judge = null,
            selectedTone = BuiltInScenarioPacks.friends.tones.first(),
            targetLanguage = ReplyLanguage.ZH,
            scenarioPack = BuiltInScenarioPacks.friends
        )
        assertTrue(usr.contains("我（用户本人）刚说出的语音内容"))
        assertTrue(usr.contains("严禁回答这段话"))
        assertTrue(usr.contains("WhatsApp也能用啊"))
    }

    @Test
    fun localModelDownloadUiFormatterCoversAllVisiblePhasesAndErrorGuidance() {
        val conn = LocalModelDownloadUiFormatter.connecting("正在连接下载源…")
        assertTrue("Connecting phase must use indeterminate progress", conn.isIndeterminate)
        assertEquals("正在连接下载源…", conn.statusText)

        val known = LocalModelDownloadUiFormatter.downloading(
            downloadedBytes = 31L * 1024L * 1024L,
            totalBytes = 155L * 1024L * 1024L,
            percent = 20
        )
        assertFalse("Known Content-Length must use determinate progress", known.isIndeterminate)
        assertEquals(20, known.progressPercent)
        assertTrue(known.statusText.contains("20%"))
        assertTrue(known.statusText.contains("MB"))

        val unknown = LocalModelDownloadUiFormatter.downloading(
            downloadedBytes = 12L * 1024L * 1024L,
            totalBytes = -1L,
            percent = -1
        )
        assertTrue("Unknown Content-Length must stay indeterminate", unknown.isIndeterminate)
        assertTrue(unknown.statusText.contains("MB"))

        val ext = LocalModelDownloadUiFormatter.extracting("正在解压校验模型…")
        assertTrue("Extracting phase must use indeterminate progress", ext.isIndeterminate)
        assertEquals("正在解压校验模型…", ext.statusText)

        val err = LocalModelDownloadUiFormatter.failureGuidance("timeout")
        assertTrue(err.contains("timeout"))
        assertTrue(err.contains("GitHub 下载加速前缀"))
    }

    @Test
    fun liveSiliconFlowVoicePolishKeepsFirstPersonMeaningWithoutReplyingToUser() = runBlocking {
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
        val response = pipeline.executeVoicePolish(
            spokenNativeThought = "WhatsApp也能用啊",
            chatContext = "",
            existingJudge = null,
            persona = PersonaProfile.GENERIC,
            tones = BuiltInScenarioPacks.friends.tones,
            activeToneName = null,
            config = config,
            apiKey = apiKey,
            selfProfile = SelfProfile(),
            scenarioPack = BuiltInScenarioPacks.friends
        )

        assertTrue("Should produce at least 2 polished candidates", response.candidates.size >= 2)
        println("=== V2.2.0 Live Voice Polish for 「WhatsApp也能用啊」 (No Context) ===")
        val bannedResponderPhrases = listOf("这也挺方便", "挺方便的", "挺好的", "那太好了", "确实挺好", "真不错")
        for (c in response.candidates) {
            println("  [${c.angle} · ${c.fitScore}%] ${c.text}")
            assertTrue(
                "Polished candidate MUST preserve user's topic 'WhatsApp': ${c.text}",
                c.text.contains("whatsapp", ignoreCase = true)
            )
            for (bad in bannedResponderPhrases) {
                assertFalse(
                    "Must NOT reply to user's own utterance with '$bad': ${c.text}",
                    c.text.contains(bad)
                )
            }
            assertFalse("Informal Chinese voice polish must not end with '。': ${c.text}", c.text.endsWith("。"))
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
