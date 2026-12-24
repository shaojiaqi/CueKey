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
    fun blocksLowAmplitudeWhiteNoisePcm() {
        // Simulate quiet room mic self-noise / gentle AC hum: peak <= 220
        val rng = Random(42)
        val samples = ShortArray(sampleRate) {
            rng.nextInt(-220, 221).toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Noise peak should stay under 250", energy.peakAmplitude <= 250)
        assertEquals(0L, energy.voicedDurationMs)
        assertFalse("Low-amplitude white noise must be blocked locally", energy.hasEffectiveSpeech)
    }

    @Test
    fun blocksShortTransientClickUnderVoicedDurationThreshold() {
        // 1000ms recording containing only a single 40ms loud desk tap (peak 6000) -> 2 frames < 5 frames (100ms)
        val samples = ShortArray(sampleRate)
        val tapSamples = (sampleRate * 40) / 1000 // 40ms
        for (i in 0 until tapSamples) {
            val angle = 2.0 * PI * 400.0 * i / sampleRate
            samples[i] = (sin(angle) * 6000.0).roundToInt().toShort()
        }
        val pcm = shortsToPcm16LE(samples)
        val energy = VoiceActivityDetector.analyzePcmSpeechEnergy(pcm, sampleRate)

        assertTrue("Transient tap should have high peak", energy.peakAmplitude >= 5500)
        assertTrue("Voiced duration should stay under 100ms threshold", energy.voicedDurationMs < 100L)
        assertFalse("Single transient click/tap must be blocked", energy.hasEffectiveSpeech)
    }

    @Test
    fun allowsNormalHumanSpeechWaveform() {
        // 800ms recording: 100ms leading silence + 500ms 300Hz human-speech-like sine wave (amp 3500) + 200ms silence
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
        // Construct exact 100ms (5 frames) sine wave whose RMS & peak sit right above vs just below thresholds
        val totalSamples = (sampleRate * 100) / 1000 // 5 frames = 100ms
        // For sine wave: peak = A, RMS = A / sqrt(2) ≈ 0.7071 * A
        // At A = 700 -> peak=700 (>= 650), RMS ≈ 495 (>= 280 & >= 140), voiced=100ms (>= 100ms) => PASS
        val passingSamples = ShortArray(totalSamples) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 700.0).roundToInt().toShort()
        }
        val passing = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(passingSamples), sampleRate)
        assertTrue("Signal just above all thresholds should pass", passing.hasEffectiveSpeech)

        // At A = 600 -> peak=600 (< 650) => BLOCK even though RMS ≈ 424
        val lowPeakSamples = ShortArray(totalSamples) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 600.0).roundToInt().toShort()
        }
        val lowPeak = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(lowPeakSamples), sampleRate)
        assertFalse("Signal below minPeakAmplitude must be blocked", lowPeak.hasEffectiveSpeech)

        // Only 80ms (4 frames) at A = 1200 -> voiced=80ms (< 100ms) => BLOCK
        val shortSamples = ShortArray((sampleRate * 80) / 1000) { i ->
            (sin(2.0 * PI * 250.0 * i / sampleRate) * 1200.0).roundToInt().toShort()
        }
        val tooShortVoiced = VoiceActivityDetector.analyzePcmSpeechEnergy(shortsToPcm16LE(shortSamples), sampleRate)
        assertEquals(80L, tooShortVoiced.voicedDurationMs)
        assertFalse("80ms voiced duration below 100ms boundary must be blocked", tooShortVoiced.hasEffectiveSpeech)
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
