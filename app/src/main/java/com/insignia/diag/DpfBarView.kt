package com.insignia.diag

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

class DpfBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var targetPercent = 0
    private var animatedPercent = 0f
    private var thresholdPercent = 85
    private var regenActive = false

    private var animator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#16A34A")
        style = Paint.Style.FILL
    }

    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#374151")
        strokeWidth = 3f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val barRect = RectF()
    private val fillRect = RectF()

    fun setDpfPercent(value: Int, threshold: Int = 85, isRegenActive: Boolean = false, animate: Boolean = true) {
        val clamped = value.coerceIn(0, 100)
        thresholdPercent = threshold.coerceIn(10, 99)
        regenActive = isRegenActive

        fillPaint.color = resolveFillColor(clamped, thresholdPercent, regenActive)

        if (targetPercent == clamped && !animate) {
            animatedPercent = clamped.toFloat()
            invalidate()
            return
        }

        targetPercent = clamped
        animator?.cancel()

        if (!animate || clamped == 0) {
            animatedPercent = clamped.toFloat()
            invalidate()
            return
        }

        val startVal = animatedPercent
        animator = ValueAnimator.ofFloat(startVal, clamped.toFloat()).apply {
            duration = 350L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                animatedPercent = (va.animatedValue as Float).coerceIn(0f, 100f)
                fillPaint.color = resolveFillColor(
                    pct = animatedPercent.toInt(),
                    threshold = thresholdPercent,
                    activeRegen = regenActive
                )
                invalidate()
            }
            start()
        }
    }

    private fun resolveFillColor(pct: Int, threshold: Int, activeRegen: Boolean): Int = when {
        activeRegen -> Color.parseColor("#F59E0B")
        pct >= threshold -> Color.parseColor("#DC2626")
        pct >= 70 -> Color.parseColor("#EA580C")
        else -> Color.parseColor("#16A34A")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = borderPaint.strokeWidth / 2f
        val radius = ((h - borderPaint.strokeWidth) / 2f).coerceAtLeast(1f)

        barRect.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(barRect, radius, radius, trackPaint)
        canvas.drawRoundRect(barRect, radius, radius, borderPaint)

        val fraction = (animatedPercent / 100f).coerceIn(0f, 1f)
        if (fraction > 0f) {
            val usableWidth = (w - borderPaint.strokeWidth).coerceAtLeast(1f)
            // Minimalna szerokość tak, aby nawet małe % (np. 12%) były wyraźnie widoczne
            val minFillWidth = (h * 0.85f).coerceAtMost(usableWidth)
            val fillWidth = (usableWidth * fraction).coerceAtLeast(minFillWidth).coerceAtMost(usableWidth)
            fillRect.set(inset, inset, inset + fillWidth, h - inset)
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
        }

        val markerX = inset + ((w - borderPaint.strokeWidth) * (thresholdPercent / 100f))
        canvas.drawLine(markerX, inset + 2f, markerX, h - inset - 2f, markerPaint)

        val shownPct = animatedPercent.toInt().coerceIn(0, 100)
        textPaint.textSize = (h * 0.50f).coerceIn(20f, 34f)
        val textY = h / 2f - ((textPaint.descent() + textPaint.ascent()) / 2f)

        if (shownPct >= 8) {
            val currentRight = fillRect.right.takeIf { fraction > 0f } ?: (inset + h)
            val labelX = (currentRight / 2f).coerceIn(inset + radius + 16f, w - inset - radius - 16f)
            canvas.drawText("$shownPct%", labelX, textY, textPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
