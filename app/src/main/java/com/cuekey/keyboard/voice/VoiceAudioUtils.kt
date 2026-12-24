package com.cuekey.keyboard.voice

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin local PCM speech energy & Voice Activity Detection (VAD) summary.
 * Prevents silent / pure-noise recordings from ever consuming cloud ASR or LLM tokens.
 */
data class PcmSpeechEnergy(
    val peakAmplitude: Int,
    val rms: Double,
    val totalDurationMs: Long,
    val voicedDurationMs: Long,
    val voicedFrameCount: Int,
    val totalFrameCount: Int,
    val hasEffectiveSpeech: Boolean
)

/**
 * Pure-Kotlin 16-bit mono PCM energy analyzer & local silence filter.
 */
object VoiceActivityDetector {

    const val FRAME_DURATION_MS = 20
    // Calibrated for cross-OEM Android microphones (including lower-gain ROMs without aggressive AGC):
    // Blocks true all-zero silence, ultra-quiet floor noise, and brief single-tap clicks,
    // while reliably passing soft / low-gain human speech.
    const val DEFAULT_MIN_PEAK_AMPLITUDE = 180
    const val DEFAULT_FRAME_RMS_THRESHOLD = 70.0
    const val DEFAULT_MIN_OVERALL_RMS = 35.0
    const val DEFAULT_MIN_VOICED_DURATION_MS = 60L

    /**
     * Analyzes 16-bit little-endian mono PCM bytes using 20ms frame RMS, overall RMS, and peak amplitude.
     */
    fun analyzePcmSpeechEnergy(
        pcmBytes: ByteArray,
        sampleRate: Int = WavEncoder.DEFAULT_SAMPLE_RATE,
        minPeakAmplitude: Int = DEFAULT_MIN_PEAK_AMPLITUDE,
        frameRmsThreshold: Double = DEFAULT_FRAME_RMS_THRESHOLD,
        minOverallRms: Double = DEFAULT_MIN_OVERALL_RMS,
        minVoicedDurationMs: Long = DEFAULT_MIN_VOICED_DURATION_MS
    ): PcmSpeechEnergy {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0 || sampleRate <= 0) {
            return PcmSpeechEnergy(
                peakAmplitude = 0,
                rms = 0.0,
                totalDurationMs = 0L,
                voicedDurationMs = 0L,
                voicedFrameCount = 0,
                totalFrameCount = 0,
                hasEffectiveSpeech = false
            )
        }

        val samplesPerFrame = ((sampleRate * FRAME_DURATION_MS) / 1000).coerceAtLeast(1)
        var peak = 0
        var totalSumSquares = 0.0
        var frameSumSquares = 0.0
        var frameSampleCount = 0
        var voicedFrameCount = 0
        var totalFrameCount = 0

        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            val absSample = abs(sample)
            if (absSample > peak) peak = absSample

            val d = sample.toDouble()
            val sq = d * d
            totalSumSquares += sq
            frameSumSquares += sq
            frameSampleCount++

            if (frameSampleCount == samplesPerFrame) {
                totalFrameCount++
                val frameRms = sqrt(frameSumSquares / frameSampleCount)
                if (frameRms >= frameRmsThreshold) {
                    voicedFrameCount++
                }
                frameSumSquares = 0.0
                frameSampleCount = 0
            }
        }

        // Trailing partial frame (count if at least half a frame)
        if (frameSampleCount >= samplesPerFrame / 2) {
            totalFrameCount++
            val frameRms = sqrt(frameSumSquares / frameSampleCount)
            if (frameRms >= frameRmsThreshold) {
                voicedFrameCount++
            }
        }

        val overallRms = sqrt(totalSumSquares / sampleCount)
        val totalDurationMs = (sampleCount.toLong() * 1000L) / sampleRate.toLong()
        val voicedDurationMs = voicedFrameCount.toLong() * FRAME_DURATION_MS.toLong()

        val hasSpeech = peak >= minPeakAmplitude &&
            overallRms >= minOverallRms &&
            voicedDurationMs >= minVoicedDurationMs

        return PcmSpeechEnergy(
            peakAmplitude = peak,
            rms = overallRms,
            totalDurationMs = totalDurationMs,
            voicedDurationMs = voicedDurationMs,
            voicedFrameCount = voicedFrameCount,
            totalFrameCount = totalFrameCount,
            hasEffectiveSpeech = hasSpeech
        )
    }

    /**
     * Computes instantaneous normalized loudness (0f..1f) and dBFS (-60..0) for live recording meter feedback.
     */
    fun computeChunkLevel(pcmBytes: ByteArray, validLength: Int = pcmBytes.size): Pair<Float, Int> {
        val sampleCount = (validLength.coerceAtMost(pcmBytes.size)) / 2
        if (sampleCount <= 0) return 0f to -60
        var sumSq = 0.0
        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val s = ((hi shl 8) or lo).toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / sampleCount)
        val dbfs = if (rms < 1.0) {
            -60
        } else {
            (20.0 * log10(rms / 32768.0)).toInt().coerceIn(-60, 0)
        }
        val level01 = ((dbfs + 52f) / 40f).coerceIn(0f, 1f)
        return level01 to dbfs
    }

    /**
     * Renders a crisp 5-step ASCII loudness meter (e.g. "▂▄▆██") for compact voice status badges.
     */
    fun formatLevelBars(level01: Float): String {
        val clamped = level01.coerceIn(0f, 1f)
        val activeCount = (clamped * 5f + 0.35f).toInt().coerceIn(0, 5)
        val glyphs = charArrayOf('▂', '▃', '▅', '▆', '█')
        val sb = StringBuilder(5)
        for (i in 0 until 5) {
            sb.append(if (i < activeCount) glyphs[i] else '▁')
        }
        return sb.toString()
    }
}

/**
 * Deterministic voice UI status state machine for unit-tested, never-silent user feedback.
 */
enum class VoiceUiStage {
    IDLE,
    RECORDING,
    CANCELLING,
    TRANSCRIBING,
    WARNING_FEEDBACK,
    DONE_FEEDBACK
}

data class VoiceUiBanner(
    val stage: VoiceUiStage,
    val title: String,
    val subtitle: String,
    val badge: String,
    val topBanner: String,
    val showSpinner: Boolean
)

object VoiceStatusFormatter {

    fun recording(elapsedMs: Long, level01: Float, dbfs: Int): VoiceUiBanner {
        val sec = String.format("%.1fs", (elapsedMs.coerceAtLeast(0L)) / 1000f)
        val bars = VoiceActivityDetector.formatLevelBars(level01)
        return VoiceUiBanner(
            stage = VoiceUiStage.RECORDING,
            title = "正在听 · $sec  $bars",
            subtitle = "${dbfs} dB · 上滑取消",
            badge = "REC $sec",
            topBanner = "正在听 · $sec $bars（上滑取消）",
            showSpinner = false
        )
    }

    fun cancelling(elapsedMs: Long, cancelLabel: String): VoiceUiBanner {
        val sec = String.format("%.1fs", (elapsedMs.coerceAtLeast(0L)) / 1000f)
        return VoiceUiBanner(
            stage = VoiceUiStage.CANCELLING,
            title = cancelLabel,
            subtitle = "● $sec",
            badge = cancelLabel,
            topBanner = cancelLabel,
            showSpinner = false
        )
    }

    fun transcribing(durationMs: Long, transcribingLabel: String): VoiceUiBanner {
        val sec = String.format("%.1fs", (durationMs.coerceAtLeast(0L)) / 1000f)
        return VoiceUiBanner(
            stage = VoiceUiStage.TRANSCRIBING,
            title = transcribingLabel,
            subtitle = "已录 $sec · 云端语音转写中，请稍候…",
            badge = "处理中…",
            topBanner = "$transcribingLabel（$sec）",
            showSpinner = true
        )
    }

    fun warningFeedback(idleTitle: String, reason: String, badge: String = "未识别"): VoiceUiBanner {
        return VoiceUiBanner(
            stage = VoiceUiStage.WARNING_FEEDBACK,
            title = idleTitle,
            subtitle = reason,
            badge = badge,
            topBanner = reason,
            showSpinner = false
        )
    }

    fun doneFeedback(idleTitle: String, detail: String, badge: String = "已上屏"): VoiceUiBanner {
        return VoiceUiBanner(
            stage = VoiceUiStage.DONE_FEEDBACK,
            title = idleTitle,
            subtitle = detail,
            badge = badge,
            topBanner = detail,
            showSpinner = false
        )
    }
}

/**
 * Pure-Kotlin WAV encoder wrapping 16kHz 16-bit mono PCM bytes with a standard 44-byte RIFF/WAVE header.
 */
object WavEncoder {

    const val DEFAULT_SAMPLE_RATE = 16_000
    const val CHANNELS_MONO = 1
    const val BITS_PER_SAMPLE = 16
    const val HEADER_SIZE_BYTES = 44

    fun encodePcm16MonoToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE
    ): ByteArray {
        val dataSize = pcmBytes.size
        val chunkSize = 36 + dataSize
        val byteRate = sampleRate * CHANNELS_MONO * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS_MONO * (BITS_PER_SAMPLE / 8)

        val out = ByteArrayOutputStream(HEADER_SIZE_BYTES + dataSize)
        // RIFF header
        out.write(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        writeIntLE(out, chunkSize)
        out.write(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))

        // fmt subchunk
        out.write(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        writeIntLE(out, 16) // PCM subchunk size
        writeShortLE(out, 1) // AudioFormat = 1 (PCM)
        writeShortLE(out, CHANNELS_MONO)
        writeIntLE(out, sampleRate)
        writeIntLE(out, byteRate)
        writeShortLE(out, blockAlign)
        writeShortLE(out, BITS_PER_SAMPLE)

        // data subchunk
        out.write(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        writeIntLE(out, dataSize)
        out.write(pcmBytes)
        return out.toByteArray()
    }

    /**
     * Converts 16-bit little-endian signed mono PCM bytes into normalized [-1.0f, 1.0f] Float32 samples
     * required by Sherpa-ONNX OfflineStream.acceptWaveform().
     */
    fun pcm16LeToFloatArray(pcmBytes: ByteArray): FloatArray {
        val sampleCount = pcmBytes.size / 2
        val floats = FloatArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            floats[i] = (sample / 32768.0f).coerceIn(-1.0f, 1.0f)
        }
        return floats
    }

    /**
     * Parses a standard 16-bit mono WAV byte array (locating the "data" subchunk) into Float32 samples.
     */
    fun wavBytesToFloatArray(wavBytes: ByteArray): FloatArray {
        if (wavBytes.size < HEADER_SIZE_BYTES) return pcm16LeToFloatArray(wavBytes)
        val isRiff = wavBytes[0] == 'R'.code.toByte() &&
            wavBytes[1] == 'I'.code.toByte() &&
            wavBytes[2] == 'F'.code.toByte() &&
            wavBytes[3] == 'F'.code.toByte()
        if (!isRiff) return pcm16LeToFloatArray(wavBytes)
        var offset = 12
        while (offset + 8 <= wavBytes.size) {
            val isData = wavBytes[offset] == 'd'.code.toByte() &&
                wavBytes[offset + 1] == 'a'.code.toByte() &&
                wavBytes[offset + 2] == 't'.code.toByte() &&
                wavBytes[offset + 3] == 'a'.code.toByte()
            val chunkSize = (wavBytes[offset + 4].toInt() and 0xFF) or
                ((wavBytes[offset + 5].toInt() and 0xFF) shl 8) or
                ((wavBytes[offset + 6].toInt() and 0xFF) shl 16) or
                ((wavBytes[offset + 7].toInt() and 0xFF) shl 24)
            offset += 8
            if (isData) {
                val end = (offset + chunkSize).coerceAtMost(wavBytes.size)
                return pcm16LeToFloatArray(wavBytes.copyOfRange(offset, end))
            }
            if (chunkSize <= 0) break
            offset += chunkSize
        }
        return pcm16LeToFloatArray(wavBytes.copyOfRange(HEADER_SIZE_BYTES, wavBytes.size))
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }
}

/**
 * Pure-Kotlin conservative speech-to-text filler cleaner.
 * Strips SenseVoice/ASR meta tags (e.g. <|zh|><|NEUTRAL|>) and obvious standalone hesitation fillers
 * ("嗯、", "呃，", "那个，", "就是说，") without mangling legitimate phrases like "那个方案" or "嗯好".
 */
object VoiceFillerCleaner {

    private val asrMetaTagRegex = Regex("<\\|[^|>]+\\|>")
    private val leadingFillerRegex = Regex(
        "^(?:(?:嗯+|呃+|额+|啊+|那个|就是说|然后呢)[，,、。…\\s]+)+"
    )
    private val midSentenceFillerRegex = Regex(
        "([，,。！？?!；;])\\s*(?:(?:呃+|额+|嗯+|啊+|那个|就是说)[，,、…\\s]+)+"
    )
    private val duplicateCommaRegex = Regex("[，,]{2,}")
    private val leadingPunctuationRegex = Regex("^[，,、；;\\s]+")
    private val multiSpaceRegex = Regex("[ \\t]{2,}")

    fun stripAsrTagsOnly(rawText: String): String {
        return asrMetaTagRegex.replace(rawText, "").trim()
    }

    fun clean(rawText: String): String {
        val withoutTags = stripAsrTagsOnly(rawText)
        if (withoutTags.isEmpty()) return ""

        var text = withoutTags
        // Repeat pass in case multiple chained leading/mid fillers exist
        repeat(2) {
            text = leadingFillerRegex.replace(text, "")
            text = midSentenceFillerRegex.replace(text, "$1")
        }
        text = duplicateCommaRegex.replace(text, "，")
        text = leadingPunctuationRegex.replace(text, "")
        text = multiSpaceRegex.replace(text, " ").trim()

        // Safety fallback: if the utterance was ONLY a short reply like "嗯。" or "好的", never return empty
        return text.ifEmpty { withoutTags }
    }
}
