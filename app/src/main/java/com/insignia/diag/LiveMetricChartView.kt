package com.insignia.diag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class LiveMetricChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var samples: List<Float> = emptyList()
    private var barStyle: Boolean = false
    private var darkMode: Boolean = false

    private val linePath = Path()
    private val fillPath = Path()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 28f
    }

    fun setSamples(values: List<Float>) {
        samples = values
        invalidate()
    }

    fun setData(values: List<Float>) = setSamples(values)

    fun setValues(values: List<Float>) = setSamples(values)

    fun setBarStyle(isBar: Boolean) {
        barStyle = isBar
        invalidate()
    }

    fun setDarkMode(isDark: Boolean) {
        darkMode = isDark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bgColor = Color.parseColor(if (darkMode) "#0E1525" else "#F8FAFC")
        val gridColor = Color.parseColor(if (darkMode) "#1E293B" else "#E2E8F0")
        val strokeColor = Color.parseColor(if (darkMode) "#38BDF8" else "#2563EB")
        val fillColor = Color.argb(if (darkMode) 48 else 36, 37, 99, 235)
        val emptyColor = Color.parseColor(if (darkMode) "#94A3B8" else "#64748B")

        bgPaint.color = bgColor
        canvas.drawRoundRect(0f, 0f, w, h, 18f, 18f, bgPaint)

        val padX = 16f
        val padY = 16f
        val plotW = (w - padX * 2f).coerceAtLeast(1f)
        val plotH = (h - padY * 2f).coerceAtLeast(1f)

        gridPaint.color = gridColor
        for (i in 0..3) {
            val y = padY + (plotH * i / 3f)
            canvas.drawLine(padX, y, w - padX, y, gridPaint)
        }

        if (samples.size < 2) {
            textPaint.color = emptyColor
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("Zbieranie próbek wykresu...", w / 2f, h / 2f + 10f, textPaint)
            return
        }

        val minV = samples.minOrNull() ?: 0f
        val maxV = samples.maxOrNull() ?: 1f
        val span = (maxV - minV).takeIf { it > 0.0001f } ?: 1f

        val count = samples.size
        val stepX = if (count > 1) plotW / (count - 1).toFloat() else plotW

        if (barStyle) {
            barPaint.color = strokeColor
            val slotW = plotW / count.coerceAtLeast(1).toFloat()
            val barW = (slotW * 0.65f).coerceAtLeast(2f)
            for (i in 0 until count) {
                val norm = ((samples[i] - minV) / span).coerceIn(0f, 1f)
                val barH = (norm * plotH).coerceAtLeast(3f)
                val left = padX + i * slotW + (slotW - barW) / 2f
                val top = padY + plotH - barH
                canvas.drawRoundRect(left, top, left + barW, padY + plotH, 4f, 4f, barPaint)
            }
        } else {
            linePath.reset()
            fillPath.reset()
            for (i in 0 until count) {
                val norm = ((samples[i] - minV) / span).coerceIn(0f, 1f)
                val x = padX + i * stepX
                val y = padY + plotH - (norm * plotH)
                if (i == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, padY + plotH)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            val lastX = padX + (count - 1) * stepX
            fillPath.lineTo(lastX, padY + plotH)
            fillPath.close()

            fillPaint.color = fillColor
            canvas.drawPath(fillPath, fillPaint)

            linePaint.color = strokeColor
            canvas.drawPath(linePath, linePaint)
        }
    }
}
