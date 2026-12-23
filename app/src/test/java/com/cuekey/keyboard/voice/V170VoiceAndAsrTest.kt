package com.cuekey.keyboard.voice

import com.cuekey.keyboard.core.AiApiClient
import com.cuekey.keyboard.core.AppBackupBundle
import com.cuekey.keyboard.core.LocalBackupCodec
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.SelfProfile
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class V170VoiceAndAsrTest {

    @Test
    fun wavEncoder_writesValid44ByteRiffWave16kMonoHeader() {
        val pcm = ByteArray(3200) { (it % 127).toByte() } // 100ms @ 16kHz 16-bit mono
        val wav = WavEncoder.encodePcm16MonoToWav(pcm, sampleRate = 16_000)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("fmt ", String(wav, 12, 4))
        assertEquals("data", String(wav, 36, 4))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, buf.getInt(4))     // ChunkSize
        assertEquals(16, buf.getInt(16))               // Subchunk1Size (PCM)
        assertEquals(1.toShort(), buf.getShort(20))    // AudioFormat = PCM
        assertEquals(1.toShort(), buf.getShort(22))    // NumChannels = 1
        assertEquals(16_000, buf.getInt(24))           // SampleRate
        assertEquals(32_000, buf.getInt(28))           // ByteRate = 16000 * 1 * 2
        assertEquals(2.toShort(), buf.getShort(32))    // BlockAlign
        assertEquals(16.toShort(), buf.getShort(34))   // BitsPerSample
        assertEquals(pcm.size, buf.getInt(40))         // Subchunk2Size
    }

    @Test
    fun voiceFillerCleaner_cleansHesitationFillersWithoutHarmingValidWords() {
        // Strips SenseVoice emotion/language tags & obvious hesitation fillers
        val raw = "<|zh|><|NEUTRAL|><|Speech|>呃，那个，明天上午十点开会，就是说，我准时到。"
        assertEquals("明天上午十点开会，我准时到。", VoiceFillerCleaner.clean(raw))

        // Preserves legitimate phrases like "那个方案", "那个展", and "嗯好"
        assertEquals("那个方案我们下午再过一遍。", VoiceFillerCleaner.clean("那个方案我们下午再过一遍。"))
        assertEquals("嗯好，我一会儿就过去。", VoiceFillerCleaner.clean("嗯好，我一会儿就过去。"))

        // Short standalone reply is never wiped to empty
        assertEquals("嗯。", VoiceFillerCleaner.clean("嗯。"))
        assertEquals("好的", VoiceFillerCleaner.clean("<|zh|>好的"))
    }

    @Test
    fun aiConfigAndLocalBackup_roundTripAsrFieldsAndSupportLegacyBackups() {
        val bundle = AppBackupBundle(
            config = AiConfig(
                asrModel = AiConfig.ALT_ASR_MODEL_QWEN3,
                voiceAutoCleanFillers = false
            ),
            selfProfile = SelfProfile(facts = "常驻杭州"),
            personas = PersonaProfile.defaults(),
            activePersonaId = "crush_linwan",
            scenarioPacks = BuiltInScenarioPacks.all(),
            activeScenarioPackId = BuiltInScenarioPacks.ID_DATING
        )

        val exported = LocalBackupCodec.exportToJson(bundle)
        assertTrue(exported.contains("\"asrModel\": \"Qwen/Qwen3-ASR-1.7B\""))
        assertTrue(exported.contains("\"voiceAutoCleanFillers\": false"))

        val restored = LocalBackupCodec.parseFromJson(exported).getOrThrow()
        assertEquals(AiConfig.ALT_ASR_MODEL_QWEN3, restored.config.asrModel)
        assertFalse(restored.config.voiceAutoCleanFillers)

        // Legacy backup JSON omitting asrModel & voiceAutoCleanFillers falls back to defaults
        val legacyJson = exported
            .replace(Regex(",?\\s*\"asrModel\"\\s*:\\s*\"[^\"]+\""), "")
            .replace(Regex(",?\\s*\"voiceAutoCleanFillers\"\\s*:\\s*(true|false)"), "")
        val parsedLegacy = LocalBackupCodec.parseFromJson(legacyJson).getOrThrow()
        assertEquals(AiConfig.DEFAULT_ASR_MODEL, parsedLegacy.config.asrModel)
        assertTrue(parsedLegacy.config.voiceAutoCleanFillers)
    }

    @Test
    fun aiApiClient_transcribeAudioSendsMultipartFormAndCleansFillers() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"text":"<|zh|><|NEUTRAL|>呃，那个，帮我定明天早上的咖啡。"}""")
            )
            val client = AiApiClient()
            val config = AiConfig(
                baseUrl = server.url("/v1").toString(),
                asrModel = AiConfig.DEFAULT_ASR_MODEL,
                voiceAutoCleanFillers = true
            )
            val wav = WavEncoder.encodePcm16MonoToWav(ByteArray(3200), 16_000)

            val result = client.transcribeAudio(wav, config, "sk-dummy-asr-key")
            assertTrue(result.isSuccess)
            assertEquals("帮我定明天早上的咖啡。", result.getOrThrow())

            val req = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", req.path)
            assertEquals("Bearer sk-dummy-asr-key", req.getHeader("Authorization"))
            val bodyStr = req.body.readUtf8()
            assertTrue(bodyStr.contains("FunAudioLLM/SenseVoiceSmall"))
            assertTrue(bodyStr.contains("filename=\"voice.wav\""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun liveSiliconFlowAsrEndpoint_acceptsValid16kMonoWavMultipartRequest() = runTest {
        val apiKey = System.getenv("SILICONFLOW_API_KEY").orEmpty()
        assumeTrue("Skipping live ASR test unless SILICONFLOW_API_KEY env var is set", apiKey.isNotBlank())

        // Synthesize a 1.0s 440Hz clean sine-wave WAV (16kHz 16-bit mono) to verify live multipart API handshake
        val samples = 16_000
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val sample = (sin(2.0 * PI * 440.0 * i / 16_000.0) * 6000.0).toInt().toShort()
            pcm.putShort(sample)
        }
        val wav = WavEncoder.encodePcm16MonoToWav(pcm.array(), 16_000)

        val client = AiApiClient()
        val config = AiConfig(
            baseUrl = AiConfig.DEFAULT_SILICONFLOW_BASE_URL,
            asrModel = AiConfig.DEFAULT_ASR_MODEL,
            voiceAutoCleanFillers = true
        )
        // A pure tone returns HTTP 200 (either empty text -> our friendly "未识别到清晰人声" error, or brief text),
        // never an HTTP 400/401/404/500 protocol error!
        val result = client.transcribeAudio(wav, config, apiKey)
        if (result.isFailure) {
            val msg = result.exceptionOrNull()?.message.orEmpty()
            assertTrue(
                "Expected valid HTTP 200 handshake (empty speech on sine tone), got unexpected error: $msg",
                msg.contains("未识别到清晰人声")
            )
        }
    }
}
