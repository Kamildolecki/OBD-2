package com.insignia.diag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

class DpfBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var percent = 0
    private var thresholdPercent = 85

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        style = Paint.Style.FILL
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#16A34A")
        style = Paint.Style.FILL
    }

    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6B7280")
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

    fun setDpfPercent(value: Int, threshold: Int = 85) {
        percent = value.coerceIn(0, 100)
        thresholdPercent = threshold.coerceIn(10, 99)

        fillPaint.color = when {
            percent >= thresholdPercent -> Color.parseColor("#DC2626")
            percent >= 70 -> Color.parseColor("#EA580C")
            else -> Color.parseColor("#16A34A")
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        barRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(barRect, radius, radius, trackPaint)

        if (percent > 0) {
            val fillWidth = (w * (percent / 100f)).coerceAtLeast(h)
            fillRect.set(0f, 0f, fillWidth.coerceAtMost(w), h)
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
        }

        val markerX = w * (thresholdPercent / 100f)
        canvas.drawLine(markerX, 2f, markerX, h - 2f, markerPaint)

        textPaint.textSize = (h * 0.52f).coerceIn(22f, 36f)
        val textY = h / 2f - ((textPaint.descent() + textPaint.ascent()) / 2f)
        if (percent >= 12) {
            val labelX = ((w * (percent / 100f)) / 2f).coerceIn(radius + 18f, w - radius - 18f)
            canvas.drawText("$percent%", labelX, textY, textPaint)
        }
    }
}
