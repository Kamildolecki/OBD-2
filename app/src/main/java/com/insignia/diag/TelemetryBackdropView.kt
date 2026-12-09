package com.insignia.diag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class TelemetryBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var isDark: Boolean = true
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setTheme(dark: Boolean) {
        isDark = dark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            if (isDark) intArrayOf(
                Color.parseColor("#080D1A"),
                Color.parseColor("#0D1526"),
                Color.parseColor("#090F1E")
            ) else intArrayOf(
                Color.parseColor("#F1F5F9"),
                Color.parseColor("#E2E8F0"),
                Color.parseColor("#F8FAFC")
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val step = 36f * resources.displayMetrics.density
        gridPaint.color = if (isDark) {
            Color.argb(24, 96, 165, 250)
        } else {
            Color.argb(28, 37, 99, 235)
        }

        var x = 0f
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, gridPaint)
            x += step
        }
        var y = 0f
        while (y < h) {
            canvas.drawLine(0f, y, w, y, gridPaint)
            y += step
        }

        glowPaint.color = if (isDark) {
            Color.argb(28, 37, 99, 235)
        } else {
            Color.argb(22, 59, 130, 246)
        }
        canvas.drawCircle(w * 0.85f, h * 0.12f, w * 0.45f, glowPaint)
    }
}
