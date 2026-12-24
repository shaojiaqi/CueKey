package com.cuekey.keyboard.voice

import com.cuekey.keyboard.core.AppBackupBundle
import com.cuekey.keyboard.core.LocalBackupCodec
import com.cuekey.keyboard.model.AiConfig
import com.cuekey.keyboard.model.BuiltInScenarioPacks
import com.cuekey.keyboard.model.PersonaProfile
import com.cuekey.keyboard.model.SelfProfile
import com.cuekey.keyboard.model.VoiceEngineType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
