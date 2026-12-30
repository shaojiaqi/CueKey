package com.cuekey.keyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight, zero-allocation live voice waveform visualizer for CueKey Hero Voice Panel.
 * - IDLE: crisp symmetric minimal acoustic emblem (zero background animation / 0% CPU).
 * - RECORDING: smoothly animates 11 organic bars driven by real-time PCM loudness level01.
 * - CANCELLING: compressed muted bars signaling release-to-cancel.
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

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animRunning || mode == Mode.IDLE) return
            phase += 0.14f
            updateBarTargets()
            var needsMore = false
            for (i in 0 until barCount) {
                val diff = targetHeights[i] - barHeights[i]
                barHeights[i] += diff * 0.22f
                if (kotlin.math.abs(diff) > 0.006f) needsMore = true
            }
            invalidate()
            if (mode != Mode.IDLE || needsMore) {
                // Run at full native display refresh rate (120Hz on Pixel 8) with zero per-frame allocations
                postOnAnimation(this)
            } else {
                animRunning = false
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
        mode = Mode.IDLE
        currentLevel = 0f
        animRunning = false
        removeCallbacks(frameRunnable)
        for (i in 0 until barCount) {
            barHeights[i] = idleProfile[i] * 0.78f
            targetHeights[i] = barHeights[i]
        }
        invalidate()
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
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }
}
