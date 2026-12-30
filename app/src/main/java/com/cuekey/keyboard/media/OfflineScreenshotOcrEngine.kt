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

    private var inFlightCount: Int = 0
    private var pendingRelease: Boolean = false

    private fun acquireRecognizer(): com.google.mlkit.vision.text.TextRecognizer {
        return synchronized(lock) {
            pendingRelease = false
            val rec = cachedRecognizer ?: TextRecognition.getClient(
                ChineseTextRecognizerOptions.Builder().build()
            ).also { cachedRecognizer = it }
            inFlightCount++
            rec
        }
    }

    private fun releaseRecognizerRef(recognizer: com.google.mlkit.vision.text.TextRecognizer) {
        val toClose: com.google.mlkit.vision.text.TextRecognizer? = synchronized(lock) {
            inFlightCount = (inFlightCount - 1).coerceAtLeast(0)
            if (pendingRelease && inFlightCount == 0 && cachedRecognizer === recognizer) {
                pendingRelease = false
                cachedRecognizer = null
                recognizer
            } else {
                null
            }
        }
        try {
            toClose?.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Releases ML Kit native OCR resources cleanly when IME enters background or receives trimMemory.
     * If an OCR pass is currently in flight, defers close() until it finishes to prevent native UAF.
     */
    fun release() {
        val toClose: com.google.mlkit.vision.text.TextRecognizer? = synchronized(lock) {
            if (inFlightCount > 0) {
                pendingRelease = true
                null
            } else {
                pendingRelease = false
                cachedRecognizer.also { cachedRecognizer = null }
            }
        }
        try {
            toClose?.close()
        } catch (_: Exception) {
        }
    }

    suspend fun recognize(bitmap: Bitmap): OfflineOcrOutput = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val width = bitmap.width.coerceAtLeast(1).toFloat()
        val height = bitmap.height.coerceAtLeast(1).toFloat()

        val recognizer = acquireRecognizer()
        val visionText = try {
            suspendCancellableCoroutine { cont ->
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(inputImage)
                    .addOnSuccessListener { text ->
                        if (cont.isActive) cont.resume(text)
                    }
                    .addOnFailureListener { err ->
                        if (cont.isActive) cont.resumeWithException(err)
                    }
            }
        } finally {
            releaseRecognizerRef(recognizer)
        }

        // Sample targeted pixels directly into a single reusable 1-row buffer (~4 KB instead of 4-8 MB full-frame copy)
        val w = bitmap.width
        val h = bitmap.height
        val rowScratch = if (w > 0) IntArray(w) else IntArray(0)

        val canvasLuma = sampleCanvasLuma(bitmap, rowScratch, w, h)
        val isDarkCanvas = BubbleToneClassifier.isDarkCanvasLuma(canvasLuma)

        val ocrLines = mutableListOf<OcrTextLine>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val cleanText = line.text.trim()
                if (cleanText.isEmpty()) continue
                val toneHint = sampleBubbleToneHint(bitmap, rowScratch, w, h, box, isDarkCanvas)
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
     * Estimates the main chat page canvas luminance by sampling 14 sparse rows using a single
     * reusable 1-row buffer (~4 KB instead of a 4-8 MB full-frame array).
     */
    private fun sampleCanvasLuma(bitmap: Bitmap, rowScratch: IntArray, w: Int, h: Int): Int {
        if (w < 20 || h < 20 || bitmap.isRecycled || rowScratch.size < w) return 255

        val xIndices = intArrayOf(
            (0.01f * w).toInt().coerceIn(0, w - 1),
            (0.99f * w).toInt().coerceIn(0, w - 1),
            (0.50f * w).toInt().coerceIn(0, w - 1)
        )
        val samples = ArrayList<Triple<Int, Int, Int>>(42)
        for (row in 0 until 14) {
            val yRatio = 0.14f + row * (0.68f / 13f)
            val y = (yRatio * h).toInt().coerceIn(0, h - 1)
            bitmap.getPixels(rowScratch, 0, w, 0, y, w, 1)
            for (x in xIndices) {
                val px = rowScratch[x]
                samples.add(Triple(Color.red(px), Color.green(px), Color.blue(px)))
            }
        }
        return BubbleToneClassifier.estimateCanvasLuma(samples)
    }

    /**
     * Samples adaptive padding points around the text glyph bounding box using only 3 targeted
     * rows (midY, topPadY, bottomPadY) into the single reusable row buffer.
     */
    private fun sampleBubbleToneHint(
        bitmap: Bitmap,
        rowScratch: IntArray,
        w: Int,
        h: Int,
        box: Rect,
        isDarkCanvas: Boolean
    ): PixelToneHint {
        if (w < 10 || h < 10 || bitmap.isRecycled || rowScratch.size < w) return PixelToneHint.UNKNOWN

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
        val rightInteriorX = (box.right + padX * 2).coerceIn(0, w - 1)

        val votes = ArrayList<PixelToneHint>(9)
        fun voteRow(y: Int, xs: IntArray) {
            bitmap.getPixels(rowScratch, 0, w, 0, y, w, 1)
            for (x in xs) {
                val pixel = rowScratch[x]
                votes.add(
                    BubbleToneClassifier.classifyRgb(
                        r = Color.red(pixel),
                        g = Color.green(pixel),
                        b = Color.blue(pixel),
                        isDarkCanvas = isDarkCanvas,
                        isRightAligned = isRightAligned
                    )
                )
            }
        }

        val midXs = if (rightInteriorX > rightPadX && rightInteriorX < (w * 0.85f).toInt()) {
            intArrayOf(leftPadX, rightPadX, rightInteriorX)
        } else {
            intArrayOf(leftPadX, rightPadX)
        }
        voteRow(midY, midXs)
        voteRow(topPadY, intArrayOf(leftPadX, midX, rightPadX))
        voteRow(bottomPadY, intArrayOf(leftPadX, midX, rightPadX))
        return BubbleToneClassifier.aggregateVotes(votes)
    }
}
