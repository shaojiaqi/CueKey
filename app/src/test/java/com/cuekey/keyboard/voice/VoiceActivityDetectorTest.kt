package com.cuekey.keyboard.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class VoiceActivityDetectorTest {

    private val sampleRate = WavEncoder.DEFAULT_SAMPLE_RATE // 16kHz

    @Test
    fun blocksAllZeroSilencePcm() {
        val oneSecondSilence = ByteArray(sampleRate * 2) // 1000ms all zeros
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(oneSecondSilence, sampleRate)

        assertEquals(0, energy.peakAmplitude)
        assertEquals(0.0, energy.rms, 0.001)
        assertEquals(0L, energy.voicedDurationMs)
        assertEquals(0, energy.voicedFrameCount)
        assertFalse("All-zero silence must be blocked locally", energy.hasEffectiveSpeech)
    }

    @Test
    fun blocksUltraQuietRoomFloorNoisePcm() {
        // True quiet-room mic floor noise: peak <= 80
        val rng = Random(42)
        val samples = ShortArray(sampleRate) {
            rng.nextInt(-80, 81).toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Noise peak should stay under 100", energy.peakAmplitude <= 100)
        assertEquals(0L, energy.voicedDurationMs)
        assertFalse("Ultra-quiet room floor noise must be blocked locally", energy.hasEffectiveSpeech)
    }

    @Test
    fun allowsLowGainOemHumanSpeechWaveform() {
        // Simulate lower-gain Chinese OEM mic (e.g. peak ~260..320, frame RMS ~180..220)
        // Must PASS so real human speech is never misclassified as silence!
        val totalSamples = (sampleRate * 700) / 1000
        val start = (sampleRate * 100) / 1000
        val end = (sampleRate * 550) / 1000
        val samples = ShortArray(totalSamples)
        for (i in start until end) {
            val angle = 2.0 * PI * 280.0 * i / sampleRate
            samples[i] = (sin(angle) * 280.0).roundToInt().toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Low-gain OEM speech peak should be around 280", energy.peakAmplitude in 250..310)
        assertTrue("Low-gain OEM speech voiced duration should be >= 400ms", energy.voicedDurationMs >= 400L)
        assertTrue("Low-gain OEM human speech must PASS local VAD", energy.hasEffectiveSpeech)
    }

    @Test
    fun blocksShortTransientClickUnderVoicedDurationThreshold() {
        // 1000ms recording containing only a single 40ms loud desk tap (peak 6000) -> 2 frames < 3 frames (60ms)
        val samples = ShortArray(sampleRate)
        val tapSamples = (sampleRate * 40) / 1000 // 40ms
        for (i in 0 until tapSamples) {
            val angle = 2.0 * PI * 400.0 * i / sampleRate
            samples[i] = (sin(angle) * 6000.0).roundToInt().toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Transient tap should have high peak", energy.peakAmplitude >= 5500)
        assertTrue("Voiced duration should stay under 60ms threshold", energy.voicedDurationMs < 60L)
        assertFalse("Single transient click/tap must be blocked", energy.hasEffectiveSpeech)
    }

    @Test
    fun allowsNormalHumanSpeechWaveform() {
        val totalSamples = (sampleRate * 800) / 1000
        val start = (sampleRate * 100) / 1000
        val end = (sampleRate * 600) / 1000
        val samples = ShortArray(totalSamples)
        for (i in start until end) {
            val angle = 2.0 * PI * 300.0 * i / sampleRate
            samples[i] = (sin(angle) * 3500.0).roundToInt().toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Peak should reflect speech amplitude", energy.peakAmplitude >= 3000)
        assertTrue("Voiced duration should be around 500ms", energy.voicedDurationMs >= 460L)
        assertTrue("Normal human speech must pass local VAD", energy.hasEffectiveSpeech)
    }

    @Test
    fun respectsExactBoundaryThresholds() {
        // 60ms = 3 frames of 20ms
        val totalSamples = (sampleRate * 60) / 1000
        // Sine amplitude 200 -> peak=200 (>= 180), RMS ≈ 141 (>= 70 & >= 35), voiced=60ms (>= 60ms) => PASS
        val passingSamples = ShortArray(totalSamples) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 200.0).roundToInt().toShort()
        }
        val passing = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(passingSamples), sampleRate)
        assertTrue("Signal just above all relaxed thresholds should pass", passing.hasEffectiveSpeech)

        // Amplitude 150 -> peak=150 (< 180) => BLOCK
        val lowPeakSamples = ShortArray(totalSamples) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 150.0).roundToInt().toShort()
        }
        val lowPeak = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(lowPeakSamples), sampleRate)
        assertFalse("Signal below minPeakAmplitude must be blocked", lowPeak.hasEffectiveSpeech)

        // Only 40ms (2 frames) at amplitude 1200 -> voiced=40ms (< 60ms) => BLOCK
        val shortSamples = ShortArray((sampleRate * 40) / 1000) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 1200.0).roundToInt().toShort()
        }
        val tooShortVoiced = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(shortSamples), sampleRate)
        assertEquals(40L, tooShortVoiced.voicedDurationMs)
        assertFalse("40ms voiced duration below 60ms boundary must be blocked", tooShortVoiced.hasEffectiveSpeech)
    }

    @Test
    fun computesLiveChunkLevelAndMeterBars() {
        val silence = ByteArray(640)
        val (silentLevel, silentDb) = VoiceActivityDetector.computeChunkLevel(silence)
        assertEquals(0f, silentLevel, 0.001f)
        assertEquals(-60, silentDb)
        assertEquals("▁▁▁▁▁", VoiceActivityDetector.formatLevelBars(silentLevel))

        val loudSamples = ShortArray(320) { i ->
            (sin(2.0 * PI * 300.0 * i / sampleRate) * 12000.0).roundToInt().toShort()
        }
        val (loudLevel, loudDb) = VoiceActivityDetector.computeChunkLevel(shortsToPcm16LE(loudSamples))
        assertTrue("Loud speech level should be high (> 0.7), got $loudLevel", loudLevel > 0.7f)
        assertTrue("Loud speech dBFS should be > -20, got $loudDb", loudDb > -20)
        assertTrue("Level bars should show strong activity", VoiceActivityDetector.formatLevelBars(loudLevel).contains("█"))
    }

    @Test
    fun voiceStatusFormatterProducesVisibleTransitionsForEveryStage() {
        val rec = VoiceStatusFormatter.recording(elapsedMs = 1400L, level01 = 0.6f, dbfs = -22)
        assertEquals(VoiceUiStage.RECORDING, rec.stage)
        assertTrue(rec.title.contains("1.4s"))
        assertTrue(rec.subtitle.contains("-22 dB"))
        assertFalse(rec.showSpinner)

        val cancel = VoiceStatusFormatter.cancelling(elapsedMs = 1400L, cancelLabel = "松手取消录音")
        assertEquals(VoiceUiStage.CANCELLING, cancel.stage)
        assertEquals("松手取消录音", cancel.title)

        val trans = VoiceStatusFormatter.transcribing(durationMs = 2100L, transcribingLabel = "正在转写语音…")
        assertEquals(VoiceUiStage.TRANSCRIBING, trans.stage)
        assertTrue(trans.showSpinner)
        assertTrue(trans.topBanner.contains("正在转写语音"))
        assertTrue(trans.subtitle.contains("2.1s"))

        val warn = VoiceStatusFormatter.warningFeedback(
            idleTitle = "按住说话 · 直出文字",
            reason = "声音太小未识别（peak=12），请贴近麦克风重试",
            badge = "声音太小"
        )
        assertEquals(VoiceUiStage.WARNING_FEEDBACK, warn.stage)
        assertFalse(warn.showSpinner)
        assertTrue(warn.subtitle.contains("peak=12"))
        assertEquals("声音太小", warn.badge)

        val done = VoiceStatusFormatter.doneFeedback(
            idleTitle = "按住说话 · 直出文字",
            detail = "已上屏（可撤销）：晚上一起吃饭吗"
        )
        assertEquals(VoiceUiStage.DONE_FEEDBACK, done.stage)
        assertEquals("已上屏", done.badge)
        assertTrue(done.subtitle.contains("晚上一起吃饭吗"))
    }

    private fun shortsToPcm16LE(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
