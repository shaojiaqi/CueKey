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

    private val lock = Any()

    @Volatile
    private var cachedRecognizer: com.google.mlkit.vision.text.TextRecognizer? = null

    private fun obtainRecognizer(): com.google.mlkit.vision.text.TextRecognizer {
        return cachedRecognizer ?: synchronized(lock) {
            cachedRecognizer ?: TextRecognition.getClient(
                ChineseTextRecognizerOptions.Builder().build()
            ).also { cachedRecognizer = it }
        }
    }

    /**
     * Releases ML Kit native OCR resources cleanly when IME enters background or receives trimMemory.
     * Re-created lazily on next screenshot read.
     */
    fun release() {
        synchronized(lock) {
            try {
                cachedRecognizer?.close()
            } catch (_: Exception) {
            }
            cachedRecognizer = null
        }
    }

    suspend fun recognize(bitmap: Bitmap): OfflineOcrOutput = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val width = bitmap.width.coerceAtLeast(1).toFloat()
        val height = bitmap.height.coerceAtLeast(1).toFloat()

        val recognizer = obtainRecognizer()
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

        val canvasLuma = sampleCanvasLuma(bitmap)
        val isDarkCanvas = BubbleToneClassifier.isDarkCanvasLuma(canvasLuma)

        val ocrLines = mutableListOf<OcrTextLine>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val cleanText = line.text.trim()
                if (cleanText.isEmpty()) continue
                val toneHint = sampleBubbleToneHint(bitmap, box, isDarkCanvas)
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
     * Estimates the main chat page canvas luminance by sampling sparse margin and center pixels
     * across the chat body region (`y in [0.14, 0.82]`). Median suppresses avatars and bubbles.
     */
    private fun sampleCanvasLuma(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 20 || h < 20) return 255

        val xRatios = floatArrayOf(0.01f, 0.99f, 0.50f)
        val samples = ArrayList<Triple<Int, Int, Int>>(42)
        for (row in 0 until 14) {
            val yRatio = 0.14f + row * (0.68f / 13f)
            val y = (yRatio * h).toInt().coerceIn(0, h - 1)
            for (xr in xRatios) {
                val x = (xr * w).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                samples.add(Triple(Color.red(px), Color.green(px), Color.blue(px)))
            }
        }
        return BubbleToneClassifier.estimateCanvasLuma(samples)
    }

    /**
     * Samples adaptive padding points around the text glyph bounding box (inside the chat bubble
     * padding) to distinguish self-bubbles from incoming bubbles on both light and dark canvases.
     */
    private fun sampleBubbleToneHint(
        bitmap: Bitmap,
        box: Rect,
        isDarkCanvas: Boolean
    ): PixelToneHint {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 10 || h < 10) return PixelToneHint.UNKNOWN

        val leftRatio = (box.left / w.toFloat()).coerceIn(0f, 1f)
        val rightRatio = (box.right / w.toFloat()).coerceIn(0f, 1f)
        val rightMargin = (1f - rightRatio).coerceAtLeast(0f)
        val centerXRatio = (leftRatio + rightRatio) / 2f
        val isRightAligned = centerXRatio >= 0.50f && leftRatio > rightMargin + 0.03f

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
                b = Color.blue(pixel),
                isDarkCanvas = isDarkCanvas,
                isRightAligned = isRightAligned
            )
        }
        return BubbleToneClassifier.aggregateVotes(votes)
    }
}
