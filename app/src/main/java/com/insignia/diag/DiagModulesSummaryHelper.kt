package com.insignia.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagModulesSummaryHelper(
    private val context: Context,
    private val isDarkTheme: () -> Boolean = { false }
) {

    data class ModulesSnapshot(
        val connected: Boolean,
        val deviceLabel: String,
        val dtcCodes: List<String>,
        val summaryTextUi: String?,
        val moduleLines: List<String> = emptyList()
    )

    fun buildReportText(s: ModulesSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        return buildString {
            appendLine("=== RAPORT MODUŁÓW I DTC — OPEL INSIGNIA A20DTH ($ts) ===")
            appendLine("Połączenie: ${if (s.connected) "POŁĄCZONO (${s.deviceLabel})" else "BRAK POŁĄCZENIA"}")
            if (!s.summaryTextUi.isNullOrBlank()) {
                appendLine("Podsumowanie skanu: ${s.summaryTextUi}")
            }
            appendLine()
            appendLine("Kody DTC (${s.dtcCodes.size}):")
            if (s.dtcCodes.isEmpty()) {
                appendLine("• Brak wykrytych kodów DTC.")
            } else {
                s.dtcCodes.forEach { appendLine("• $it") }
            }
            appendLine()
            appendLine("Moduły:")
            if (s.moduleLines.isEmpty()) {
                appendLine("• Brak zapisanych wyników skanu modułów.")
            } else {
                s.moduleLines.take(12).forEach { appendLine("• $it") }
            }
        }.trim()
    }

    fun showSummaryDialog(snapshot: ModulesSnapshot) {
        val dark = isDarkTheme()
        val density = context.resources.displayMetrics.density
        fun dp(value: Float): Int = (value * density).toInt().coerceAtLeast(1)

        val dialogBg = Color.parseColor(if (dark) "#0B0F17" else "#F3F4F6")
        val cardBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val cardStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val textPrimary = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val textSecondary = Color.parseColor(if (dark) "#94A3B8" else "#475569")
        val accentBlue = Color.parseColor(if (dark) "#38BDF8" else "#2563EB")
        val okGreen = Color.parseColor(if (dark) "#4ADE80" else "#16A34A")
        val warnRed = Color.parseColor(if (dark) "#F87171" else "#DC2626")

        val reportText = buildReportText(snapshot)
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dialogBg)
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }

        val headerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.5f), cardStroke)
            }
        }
        headerCard.addView(TextView(context).apply {
            text = "🧩 Moduły i kody DTC"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        headerCard.addView(TextView(context).apply {
            text = "${snapshot.deviceLabel} · $ts"
            setTextColor(textSecondary)
            textSize = 12f
            setPadding(0, dp(2f), 0, 0)
        })
        root.addView(headerCard)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = dp(10f)
                bottomMargin = dp(12f)
            }
        }

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Karta DTC
        val dtcCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.5f), if (snapshot.dtcCodes.isNotEmpty()) warnRed else cardStroke)
            }
        }
        dtcCard.addView(TextView(context).apply {
            text = "KODY BŁĘDÓW DTC (${snapshot.dtcCodes.size})"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        if (snapshot.dtcCodes.isEmpty()) {
            dtcCard.addView(TextView(context).apply {
                text = "✓ Brak wykrytych kodów DTC"
                setTextColor(okGreen)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6f), 0, 0)
            })
        } else {
            snapshot.dtcCodes.forEach { code ->
                dtcCard.addView(TextView(context).apply {
                    text = "• $code"
                    setTextColor(warnRed)
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dp(6f), 0, 0)
                })
            }
        }
        contentCol.addView(dtcCard)

        // Karta modułów
        val modulesCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.5f), cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10f) }
        }
        modulesCard.addView(TextView(context).apply {
            text = "STAN MODUŁÓW"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        if (!snapshot.summaryTextUi.isNullOrBlank()) {
            modulesCard.addView(TextView(context).apply {
                text = snapshot.summaryTextUi
                setTextColor(accentBlue)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6f), 0, 0)
            })
        }
        if (snapshot.moduleLines.isEmpty()) {
            modulesCard.addView(TextView(context).apply {
                text = "Brak zapisanych wpisów z ostatniego skanu modułów."
                setTextColor(textSecondary)
                textSize = 13f
                setPadding(0, dp(6f), 0, 0)
            })
        } else {
            snapshot.moduleLines.take(12).forEach { line ->
                modulesCard.addView(TextView(context).apply {
                    text = "• $line"
                    setTextColor(textPrimary)
                    textSize = 13f
                    setPadding(0, dp(6f), 0, 0)
                })
            }
        }
        contentCol.addView(modulesCard)

        scroll.addView(contentCol)
        root.addView(scroll)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionButton(
            label: String,
            fillHex: String,
            strokeHex: String,
            textHex: String,
            onClick: () -> Unit
        ): Button = Button(context).apply {
            text = label
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            backgroundTintList = null
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor(fillHex))
                setStroke(dp(1.5f), Color.parseColor(strokeHex))
            }
            setOnClickListener { onClick() }
        }

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()

        val copyBtn = makeActionButton(
            label = "Kopiuj",
            fillHex = if (dark) "#1E293B" else "#E2E8F0",
            strokeHex = if (dark) "#475569" else "#94A3B8",
            textHex = if (dark) "#F8FAFC" else "#0F172A"
        ) {
            copyToClipboard(reportText)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                marginEnd = dp(6f)
            }
        }

        val shareBtn = makeActionButton(
            label = "Udostępnij",
            fillHex = if (dark) "#1E3A8A" else "#2563EB",
            strokeHex = if (dark) "#60A5FA" else "#1D4ED8",
            textHex = "#FFFFFF"
        ) {
            shareText(reportText)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                marginStart = dp(3f)
                marginEnd = dp(3f)
            }
        }

        val closeBtn = makeActionButton(
            label = "Zamknij",
            fillHex = if (dark) "#131A2A" else "#FFFFFF",
            strokeHex = if (dark) "#475569" else "#94A3B8",
            textHex = if (dark) "#CBD5E1" else "#334155"
        ) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                marginStart = dp(6f)
            }
        }

        actionsRow.addView(copyBtn)
        actionsRow.addView(shareBtn)
        actionsRow.addView(closeBtn)
        root.addView(actionsRow)

        dialog.show()
        dialog.window?.decorView?.setBackgroundColor(dialogBg)
    }

    fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Raport modułów i DTC — Opel Insignia A20DTH")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij raport modułów"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Raport modułów i DTC", text))
        Toast.makeText(context, "Skopiowano raport modułów do schowka", Toast.LENGTH_SHORT).show()
    }
}
