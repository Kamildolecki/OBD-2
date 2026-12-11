package com.insignia.diag

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

internal object DiagDialogStyleHelper {

    fun styleSurface(
        target: View,
        fillHex: String,
        strokeHex: String,
        radiusDp: Float = 12f,
        strokeWidthDp: Float = 1.2f
    ) {
        val density = target.resources.displayMetrics.density
        if (target is Button) {
            target.backgroundTintList = null
        }
        target.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    fun makeActionButton(
        context: Context,
        text: String,
        dark: Boolean,
        primary: Boolean = false,
        accent: Boolean = false,
        destructive: Boolean = false,
        compact: Boolean = false,
        onClick: () -> Unit
    ): Button {
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()

        val fillHex: String
        val strokeHex: String
        val textColor: Int

        when {
            destructive -> {
                fillHex = if (dark) "#2A1215" else "#FEF2F2"
                strokeHex = if (dark) "#7F1D1D" else "#FECACA"
                textColor = Color.parseColor(if (dark) "#FCA5A5" else "#DC2626")
            }
            primary -> {
                fillHex = "#2563EB"
                strokeHex = "#1D4ED8"
                textColor = Color.WHITE
            }
            accent -> {
                fillHex = if (dark) "#1E3A8A" else "#DBEAFE"
                strokeHex = if (dark) "#60A5FA" else "#93C5FD"
                textColor = Color.parseColor(if (dark) "#EFF6FF" else "#1D4ED8")
            }
            else -> {
                fillHex = if (dark) "#1E293B" else "#F1F5F9"
                strokeHex = if (dark) "#334155" else "#CBD5E1"
                textColor = Color.parseColor(if (dark) "#E2E8F0" else "#334155")
            }
        }

        return Button(context).apply {
            this.text = text
            textSize = if (compact) 12f else 13f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(if (compact) 40f else 44f)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            setTextColor(textColor)
            styleSurface(
                target = this,
                fillHex = fillHex,
                strokeHex = strokeHex,
                radiusDp = 10f,
                strokeWidthDp = 1.2f
            )
            setOnClickListener { onClick() }
        }
    }

    fun showDialog(
        context: Context,
        title: String,
        dark: Boolean,
        subtitle: String? = null,
        bodyView: View? = null,
        footerButtonsView: View? = null,
        positiveText: String? = null,
        positivePrimary: Boolean = true,
        positiveDestructive: Boolean = false,
        onPositive: (() -> Unit)? = null,
        neutralText: String? = null,
        neutralDestructive: Boolean = false,
        onNeutral: (() -> Unit)? = null,
        negativeText: String? = "Zamknij",
        onNegative: (() -> Unit)? = null
    ): AlertDialog {
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()

        val cardBg = Color.parseColor(if (dark) "#111827" else "#FFFFFF")
        val footerBg = Color.parseColor(if (dark) "#0F172A" else "#F8FAFC")
        val borderColor = Color.parseColor(if (dark) "#293548" else "#E2E8F0")
        val titleColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val subColor = Color.parseColor(if (dark) "#94A3B8" else "#64748B")

        val outerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.2f).coerceAtLeast(1), borderColor)
            }
            clipToOutline = true
        }

        val scrollView = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }

        val contentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(14f))
        }

        val tvTitle = TextView(context).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(titleColor)
        }
        contentContainer.addView(tvTitle)

        if (!subtitle.isNullOrBlank()) {
            val tvSub = TextView(context).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(subColor)
                setPadding(0, dp(4f), 0, dp(4f))
            }
            contentContainer.addView(tvSub)
        }

        if (bodyView != null) {
            (bodyView.parent as? ViewGroup)?.removeView(bodyView)
            contentContainer.addView(
                bodyView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10f)
                }
            )
        }

        scrollView.addView(contentContainer)
        outerContainer.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        lateinit var dialog: AlertDialog

        val hasExtraFooter = footerButtonsView != null
        val hasNeg = !negativeText.isNullOrBlank()
        val hasPos = !positiveText.isNullOrBlank()
        val hasNeut = !neutralText.isNullOrBlank()

        if (hasExtraFooter || hasNeg || hasPos || hasNeut) {
            outerContainer.addView(
                View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(1f).coerceAtLeast(1)
                    )
                    setBackgroundColor(borderColor)
                }
            )

            val footerBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(14f))
                setBackgroundColor(footerBg)
            }

            if (footerButtonsView != null) {
                (footerButtonsView.parent as? ViewGroup)?.removeView(footerButtonsView)
                footerBox.addView(
                    footerButtonsView,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            if (hasNeg || hasPos) {
                val mainRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = if (hasNeg && hasPos) 2f else 1f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (hasExtraFooter) topMargin = dp(8f)
                    }
                }

                if (hasNeg) {
                    val btnNeg = makeActionButton(
                        context = context,
                        text = negativeText!!,
                        dark = dark,
                        onClick = {
                            onNegative?.invoke()
                            dialog.dismiss()
                        }
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            if (hasPos) rightMargin = dp(5f)
                        }
                    }
                    mainRow.addView(btnNeg)
                }

                if (hasPos) {
                    val btnPos = makeActionButton(
                        context = context,
                        text = positiveText!!,
                        dark = dark,
                        primary = positivePrimary && !positiveDestructive,
                        destructive = positiveDestructive,
                        onClick = {
                            onPositive?.invoke()
                            dialog.dismiss()
                        }
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            if (hasNeg) leftMargin = dp(5f)
                        }
                    }
                    mainRow.addView(btnPos)
                }

                footerBox.addView(mainRow)
            }

            if (hasNeut) {
                val btnNeut = makeActionButton(
                    context = context,
                    text = neutralText!!,
                    dark = dark,
                    accent = !neutralDestructive,
                    destructive = neutralDestructive,
                    onClick = {
                        onNeutral?.invoke()
                        dialog.dismiss()
                    }
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (hasExtraFooter || hasNeg || hasPos) topMargin = dp(8f)
                    }
                }
                footerBox.addView(btnNeut)
            }

            outerContainer.addView(footerBox)
        }

        dialog = AlertDialog.Builder(context)
            .setView(outerContainer)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.findViewById<View>(androidx.appcompat.R.id.parentPanel)?.setBackgroundColor(Color.TRANSPARENT)
            dialog.findViewById<View>(androidx.appcompat.R.id.buttonPanel)?.visibility = View.GONE
        }
        dialog.show()
        return dialog
    }
}
