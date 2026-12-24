package com.cuekey.keyboard.media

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
     * Samples adaptive padding points around the text glyph bounding box (inside the chat bubble
     * padding) to distinguish green/blue self-bubbles from white/dark-gray other-bubbles.
     */
    private fun sampleBubbleToneHint(bitmap: Bitmap, box: Rect): PixelToneHint {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 10 || h < 10) return PixelToneHint.UNKNOWN

        val lineH = (box.bottom - box.top).coerceAtLeast(12)
        val padX = (lineH * 0.28f).toInt().coerceIn(6, 16)
        val padY = (lineH * 0.22f).toInt().coerceIn(4, 12)

        val midY = ((box.top + box.bottom) / 2).coerceIn(0, h - 1)
        val topPadY = (box.top - padY).coerceIn(0, h - 1)
        val bottomPadY = (box.bottom + padY).coerceIn(0, h - 1)
        val leftPadX = (box.left - padX).coerceIn(0, w - 1)
        val rightPadX = (box.right + padX).coerceIn(0, w - 1)
        val midX = ((box.left + box.right) / 2).coerceIn(0, w - 1)

        val points = mutableListOf(
            leftPadX to midY,
            rightPadX to midY,
            midX to topPadY,
            midX to bottomPadY,
            leftPadX to topPadY,
            leftPadX to bottomPadY,
            rightPadX to topPadY,
            rightPadX to bottomPadY
        )

        // For short trailing lines inside a wide right-aligned bubble, sample slightly further right
        // where bubble interior padding is guaranteed free of glyphs.
        val rightInteriorX = (box.right + padX * 2).coerceIn(0, w - 1)
        if (rightInteriorX > rightPadX && rightInteriorX < (w * 0.85f).toInt()) {
            points.add(rightInteriorX to midY)
        }

        val votes = points.map { (x, y) ->
            val pixel = bitmap.getPixel(x, y)
            BubbleToneClassifier.classifyRgb(
                r = Color.red(pixel),
                g = Color.green(pixel),
                b = Color.blue(pixel)
            )
        }
        return BubbleToneClassifier.aggregateVotes(votes)
    }
}
