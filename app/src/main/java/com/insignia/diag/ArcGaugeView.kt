package com.insignia.diag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class ArcGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var minValue = 0f
    private var maxValue = 5000f
    private var currentValue = 0f
    private var isDarkTheme = false

    private var activeColor = Color.parseColor("#111827")
    private var trackColor = Color.parseColor("#E5E7EB")
    private var dangerColor = Color.parseColor("#FCA5A5")
    private var showDangerZone = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val dangerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111827")
        strokeCap = Paint.Cap.ROUND
    }

    private val pivotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111827")
        style = Paint.Style.FILL
    }

    private val arcRect = RectF()

    fun configure(
        min: Float,
        max: Float,
        activeHex: String,
        dangerZone: Boolean = false
    ) {
        minValue = min
        maxValue = max.coerceAtLeast(min + 1f)
        activeColor = if (isDarkTheme && activeHex.equals("#111827", ignoreCase = true)) {
            Color.parseColor("#38BDF8")
        } else {
            Color.parseColor(activeHex)
        }
        showDangerZone = dangerZone
        invalidate()
    }

    fun setDarkMode(dark: Boolean) {
        isDarkTheme = dark
        if (dark) {
            trackColor = Color.parseColor("#334155")
            dangerColor = Color.parseColor("#F87171")
            needlePaint.color = Color.parseColor("#F8FAFC")
            pivotPaint.color = Color.parseColor("#F8FAFC")
            if (activeColor == Color.parseColor("#111827")) {
                activeColor = Color.parseColor("#38BDF8")
            }
        } else {
            trackColor = Color.parseColor("#E5E7EB")
            dangerColor = Color.parseColor("#FCA5A5")
            needlePaint.color = Color.parseColor("#111827")
            pivotPaint.color = Color.parseColor("#111827")
            if (activeColor == Color.parseColor("#38BDF8")) {
                activeColor = Color.parseColor("#111827")
            }
        }
        invalidate()
    }

    fun setValue(value: Float) {
        currentValue = value.coerceIn(minValue, maxValue)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val strokeWidth = (min(width, height) * 0.12f).coerceAtLeast(8f)
        val pad = strokeWidth / 2f + 6f

        val diameter = min(width - pad * 2f, (height - pad * 2f) * 1.45f).coerceAtLeast(24f)
        val left = (width - diameter) / 2f
        val top = pad + 2f
        arcRect.set(left, top, left + diameter, top + diameter)

        val startAngle = 150f
        val sweepTotal = 240f

        trackPaint.color = trackColor
        trackPaint.strokeWidth = strokeWidth
        canvas.drawArc(arcRect, startAngle, sweepTotal, false, trackPaint)

        if (showDangerZone) {
            dangerPaint.color = dangerColor
            dangerPaint.strokeWidth = strokeWidth
            val dangerSweep = sweepTotal * 0.22f
            canvas.drawArc(
                arcRect,
                startAngle + sweepTotal - dangerSweep,
                dangerSweep,
                false,
                dangerPaint
            )
        }

        val ratio = ((currentValue - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        val valueSweep = sweepTotal * ratio
        progressPaint.color = activeColor
        progressPaint.strokeWidth = strokeWidth
        canvas.drawArc(arcRect, startAngle, valueSweep, false, progressPaint)

        // Wskazówka
        val cx = arcRect.centerX()
        val cy = arcRect.centerY()
        val needleLength = diameter * 0.34f
        val angleRad = Math.toRadians((startAngle + valueSweep).toDouble())
        val nx = cx + needleLength * cos(angleRad).toFloat()
        val ny = cy + needleLength * sin(angleRad).toFloat()

        needlePaint.strokeWidth = (strokeWidth * 0.32f).coerceAtLeast(3f)
        canvas.drawLine(cx, cy, nx, ny, needlePaint)
        canvas.drawCircle(cx, cy, (strokeWidth * 0.38f).coerceAtLeast(4f), pivotPaint)
    }
}
