package com.cuekey.keyboard.voice

import java.io.ByteArrayOutputStream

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
