package com.aireply.keyboard.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

data class OfflineOcrOutput(
    val lines: List<OcrTextLine>,
    val elapsedMs: Long
)

/**
 * On-device offline Chinese OCR engine powered by bundled Google ML Kit (`text-recognition-chinese`).
 * Zero cloud traffic, zero visual tokens, screenshot bitmap never leaves the device.
 */
object OfflineScreenshotOcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun recognize(bitmap: Bitmap): OfflineOcrOutput = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val width = bitmap.width.coerceAtLeast(1).toFloat()
        val height = bitmap.height.coerceAtLeast(1).toFloat()

        val visionText = suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { text ->
                    if (cont.isActive) cont.resume(text)
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resumeWithException(err)
                }
        }

        val ocrLines = mutableListOf<OcrTextLine>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val cleanText = line.text.trim()
                if (cleanText.isEmpty()) continue
                val toneHint = sampleBubbleToneHint(bitmap, box)
                ocrLines.add(
                    OcrTextLine(
                        text = cleanText,
                        leftRatio = (box.left / width).coerceIn(0f, 1f),
                        topRatio = (box.top / height).coerceIn(0f, 1f),
                        rightRatio = (box.right / width).coerceIn(0f, 1f),
                        bottomRatio = (box.bottom / height).coerceIn(0f, 1f),
                        pixelToneHint = toneHint
                    )
                )
            }
        }

        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        OfflineOcrOutput(lines = ocrLines, elapsedMs = elapsed)
    }

    /**
     * Samples a few pixels just outside the text glyph bounding box (inside the chat bubble padding)
     * to distinguish green/blue self-bubbles from white/gray other-bubbles.
     */
    private fun sampleBubbleToneHint(bitmap: Bitmap, box: Rect): PixelToneHint {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 10 || h < 10) return PixelToneHint.UNKNOWN

        val midY = ((box.top + box.bottom) / 2).coerceIn(0, h - 1)
        val topPadY = (box.top - 6).coerceIn(0, h - 1)
        val bottomPadY = (box.bottom + 6).coerceIn(0, h - 1)
        val leftPadX = (box.left - 8).coerceIn(0, w - 1)
        val rightPadX = (box.right + 8).coerceIn(0, w - 1)
        val midX = ((box.left + box.right) / 2).coerceIn(0, w - 1)

        val points = listOf(
            leftPadX to midY,
            rightPadX to midY,
            midX to topPadY,
            midX to bottomPadY
        )

        var selfVotes = 0
        var otherVotes = 0

        for ((x, y) in points) {
            val pixel = bitmap.getPixel(x, y)
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)

            val isGreenSelf = g > r + 16 && g > b + 12 && g >= 110
            val isBlueSelf = b > r + 14 && b >= 165 && (b - r) >= 14
            val maxDiff = maxOf(abs(r - g), abs(g - b), abs(r - b))
            val luma = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
            val isNeutralBubble = maxDiff <= 10 && (luma >= 220 || luma in 30..75)

            when {
                isGreenSelf || isBlueSelf -> selfVotes++
                isNeutralBubble -> otherVotes++
            }
        }

        return when {
            selfVotes >= 2 && selfVotes > otherVotes -> PixelToneHint.SELF_TINT
            otherVotes >= 2 && otherVotes > selfVotes -> PixelToneHint.OTHER_TINT
            else -> PixelToneHint.UNKNOWN
        }
    }
}
