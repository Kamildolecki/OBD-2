package com.insignia.diag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale

class TelemetryChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var seriesPoints: List<Float> = emptyList()
    private var unitLabel: String = ""
    private var accentColor: Int = Color.parseColor("#3B82F6")
    private var isDark: Boolean = true

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val linePath = Path()
    private val fillPath = Path()

    fun setSeries(points: List<Float>, unit: String, lineColor: Int, darkTheme: Boolean) {
        seriesPoints = points
        unitLabel = unit
        accentColor = lineColor
        isDark = darkTheme
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val radius = 12f * density
        val padLeft = 10f * density
        val padRight = 10f * density
        val padTop = 14f * density
        val padBottom = 16f * density

        bgPaint.color = Color.parseColor(if (isDark) "#0B1220" else "#F8FAFC")
        borderPaint.color = Color.parseColor(if (isDark) "#263248" else "#E2E8F0")
        gridPaint.color = Color.parseColor(if (isDark) "#1E293B" else "#E2E8F0")
        textPaint.color = Color.parseColor(if (isDark) "#94A3B8" else "#64748B")
        textPaint.textSize = 10.5f * density

        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, radius, radius, borderPaint)

        val chartW = (w - padLeft - padRight).coerceAtLeast(1f)
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        for (i in 0..3) {
            val gy = padTop + (chartH * i / 3f)
            canvas.drawLine(padLeft, gy, w - padRight, gy, gridPaint)
        }

        if (seriesPoints.isEmpty()) {
            val msg = "Oczekiwanie na próbki..."
            val tw = textPaint.measureText(msg)
            canvas.drawText(msg, (w - tw) / 2f, (h + textPaint.textSize) / 2f, textPaint)
            return
        }

        val minRaw = seriesPoints.minOrNull() ?: 0f
        val maxRaw = seriesPoints.maxOrNull() ?: 1f
        val span = (maxRaw - minRaw).let { if (it < 0.001f) 1f else it }
        val minVal = minRaw - span * 0.08f
        val maxVal = maxRaw + span * 0.08f
        val range = (maxVal - minVal).coerceAtLeast(0.001f)

        linePaint.color = accentColor
        dotPaint.color = accentColor

        linePath.reset()
        fillPath.reset()

        val count = seriesPoints.size
        var lastX = padLeft
        var lastY = padTop + chartH

        seriesPoints.forEachIndexed { idx, value ->
            val x = if (count == 1) {
                padLeft + chartW / 2f
            } else {
                padLeft + (idx.toFloat() / (count - 1).toFloat()) * chartW
            }
            val norm = ((value - minVal) / range).coerceIn(0f, 1f)
            val y = padTop + chartH * (1f - norm)

            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, padTop + chartH)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            lastX = x
            lastY = y
        }

        if (count >= 2) {
            fillPath.lineTo(lastX, padTop + chartH)
            fillPath.close()
            fillPaint.shader = LinearGradient(
                0f,
                padTop,
                0f,
                padTop + chartH,
                Color.argb(95, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.argb(5, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }

        canvas.drawCircle(lastX, lastY, 4.2f * density, dotPaint)

        val fmtMax = formatAxisValue(maxRaw)
        val fmtMin = formatAxisValue(minRaw)
        canvas.drawText(fmtMax, padLeft + 4f * density, padTop + 10f * density, textPaint)
        canvas.drawText(fmtMin, padLeft + 4f * density, padTop + chartH - 3f * density, textPaint)
    }

    private fun formatAxisValue(v: Float): String {
        val num = when (unitLabel) {
            "bar", "V", "l/100", "l/h", "g/s" -> String.format(Locale.getDefault(), "%.1f", v).replace('.', ',')
            else -> v.toInt().toString()
        }
        return if (unitLabel.isNotEmpty()) "$num $unitLabel" else num
    }
}
