package com.cuekey.keyboard.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.cuekey.keyboard.R

/**
 * Razor-thin semantic Tact Risk Gauge ("分寸温标") along the top of Judge Card.
 * Smoothly animates fill ratio (risk / 9f) and semantic tone (calm emerald -> warm amber -> muted crimson)
 * for instant 100ms peripheral perception of conversational heat.
 */
class TactRiskGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private var progress = 0.25f
    private var animator: ValueAnimator? = null

    init {
        trackPaint.color = ContextCompat.getColor(context, R.color.cue_hairline)
        fillPaint.color = ContextCompat.getColor(context, R.color.risk_low_text)
    }

    fun setRisk(riskScore: Int, animate: Boolean = true) {
        val clamped = riskScore.coerceIn(0, 9)
        val target = ((clamped + 1f) / 10f).coerceIn(0.12f, 1f)
        val colorRes = when {
            clamped >= 7 -> R.color.risk_high_text
            clamped >= 4 -> R.color.risk_mid_text
            else -> R.color.risk_low_text
        }
        fillPaint.color = ContextCompat.getColor(context, colorRes)
        trackPaint.color = ContextCompat.getColor(context, R.color.cue_hairline)

        animator?.cancel()
        if (!animate || !isAttachedToWindow) {
            progress = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = 280L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        val fillW = (w * progress).coerceAtLeast(h)
        rect.set(0f, 0f, fillW, h)
        canvas.drawRoundRect(rect, r, r, fillPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
