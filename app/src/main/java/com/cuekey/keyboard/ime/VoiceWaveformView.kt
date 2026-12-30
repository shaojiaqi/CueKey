package com.cuekey.keyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * Lightweight, zero-allocation live voice waveform visualizer for CueKey Hero Voice Panel.
 * - Frame-rate independent (dt-normalized via SystemClock.uptimeMillis) so 60Hz, 90Hz, and
 *   120Hz displays render identical smooth organic motion.
 * - Smoothly settles back into the sculpted idle acoustic emblem when stopping.
 */
class VoiceWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, RECORDING, CANCELLING }

    private val barCount = 11
    private val barHeights = FloatArray(barCount)
    private val targetHeights = FloatArray(barCount)
    private val idleProfile = floatArrayOf(0.24f, 0.44f, 0.70f, 0.50f, 0.88f, 1.0f, 0.88f, 0.50f, 0.70f, 0.44f, 0.24f)
    private val barRect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var mode = Mode.IDLE
    private var phase = 0f
    private var currentLevel = 0f
    private var animRunning = false
    private var lastFrameMs = 0L

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animRunning) return
            val nowMs = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameMs == 0L) 0.016f else ((nowMs - lastFrameMs).coerceIn(4L, 48L) / 1000f)
            lastFrameMs = nowMs

            if (mode != Mode.IDLE) {
                phase += 8.2f * dtSec
                updateBarTargets()
            }
            // Frame-rate independent exponential smoothing (~12/sec convergence)
            val alpha = 1f - exp(-12f * dtSec)
            var needsMore = false
            for (i in 0 until barCount) {
                val diff = targetHeights[i] - barHeights[i]
                barHeights[i] += diff * alpha
                if (abs(diff) > 0.006f) needsMore = true
            }
            invalidate()
            if (mode != Mode.IDLE || needsMore) {
                postOnAnimation(this)
            } else {
                animRunning = false
                lastFrameMs = 0L
            }
        }
    }

    init {
        for (i in 0 until barCount) {
            barHeights[i] = idleProfile[i] * 0.78f
            targetHeights[i] = barHeights[i]
        }
    }

    fun setBarColor(color: Int) {
        if (paint.color != color) {
            paint.color = color
            invalidate()
        }
    }

    fun setIdle() {
        val wasActive = mode != Mode.IDLE
        mode = Mode.IDLE
        currentLevel = 0f
        for (i in 0 until barCount) {
            targetHeights[i] = idleProfile[i] * 0.78f
            if (!wasActive) {
                barHeights[i] = targetHeights[i]
            }
        }
        if (wasActive && isAttachedToWindow) {
            ensureAnimating()
        } else {
            animRunning = false
            lastFrameMs = 0L
            removeCallbacks(frameRunnable)
            invalidate()
        }
    }

    fun setRecordingLevel(level01: Float) {
        mode = Mode.RECORDING
        currentLevel = level01.coerceIn(0.06f, 1f)
        updateBarTargets()
        ensureAnimating()
    }

    fun setCancelling() {
        mode = Mode.CANCELLING
        currentLevel = 0.12f
        for (i in 0 until barCount) {
            targetHeights[i] = 0.22f
        }
        ensureAnimating()
    }

    private fun ensureAnimating() {
        if (!animRunning) {
            animRunning = true
            lastFrameMs = SystemClock.uptimeMillis()
            removeCallbacks(frameRunnable)
            postOnAnimation(frameRunnable)
        }
    }

    private fun updateBarTargets() {
        if (mode == Mode.CANCELLING) {
            for (i in 0 until barCount) targetHeights[i] = 0.20f
            return
        }
        val amp = (0.24f + currentLevel * 0.76f).coerceIn(0.20f, 1f)
        for (i in 0 until barCount) {
            val wave = (sin(phase + i * 0.72f + (i % 3) * (PI.toFloat() * 0.25f)) * 0.5f + 0.5f)
            targetHeights[i] = (idleProfile[i] * amp * (0.45f + 0.55f * wave)).coerceIn(0.16f, 1f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        if (w <= 0 || h <= 0) return

        val dp = resources.displayMetrics.density
        val barWidth = (2.8f * dp).coerceAtMost(w.toFloat() / (barCount * 2.2f))
        val gap = ((w - barWidth * barCount) / (barCount - 1).coerceAtLeast(1)).coerceAtMost(6.5f * dp)
        val totalWidth = barWidth * barCount + gap * (barCount - 1)
        val startX = paddingLeft + (w - totalWidth) / 2f
        val centerY = paddingTop + h / 2f
        val corner = barWidth / 2f

        for (i in 0 until barCount) {
            val barH = (h * barHeights[i]).coerceAtLeast(barWidth * 1.35f)
            val left = startX + i * (barWidth + gap)
            barRect.set(left, centerY - barH / 2f, left + barWidth, centerY + barH / 2f)
            canvas.drawRoundRect(barRect, corner, corner, paint)
        }
    }

    override fun onDetachedFromWindow() {
        animRunning = false
        lastFrameMs = 0L
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }
}
