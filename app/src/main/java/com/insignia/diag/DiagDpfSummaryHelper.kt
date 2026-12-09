package com.insignia.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagDpfSummaryHelper(
    private val context: Context,
    private val isDarkTheme: () -> Boolean = { false }
) {

    data class DpfSnapshot(
        val sootPct: Int?,
        val distanceSinceRegenKm: Int?,
        val diffPressureKpa: Int?,
        val egtC: Int?,
        val regenActive: Boolean,
        val activeElapsedLabel: String?,
        val historyEntries: List<String> = emptyList()
    )

    fun buildSummaryText(s: DpfSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val statusText = when {
            s.regenActive && !s.activeElapsedLabel.isNullOrBlank() -> "AKTYWNE (${s.activeElapsedLabel})"
            s.regenActive -> "AKTYWNE"
            else -> "nieaktywne"
        }

        return buildString {
            appendLine("=== RAPORT DPF — OPEL INSIGNIA A20DTH ($ts) ===")
            appendLine("Status wypalania: $statusText")
            appendLine(
                "Sadza: ${s.sootPct?.let { "$it%" } ?: "—"} | " +
                    "Od wypalania: ${s.distanceSinceRegenKm?.let { "$it km" } ?: "—"} | " +
                    "Różnica ciśnień: ${s.diffPressureKpa?.let { "$it kPa" } ?: "—"}"
            )
            appendLine("Temperatura EGT: ${s.egtC?.let { "$it °C" } ?: "—"}")
            appendLine()
            appendLine("Ostatnie wypalania:")
            if (s.historyEntries.isEmpty()) {
                appendLine("• Brak zapisanych wpisów w historii lub brak dostępu do listy.")
            } else {
                s.historyEntries.take(5).forEach { appendLine("• $it") }
            }
        }.trim()
    }

    fun showSummaryDialog(snapshot: DpfSnapshot) {
        val dark = isDarkTheme()
        val density = context.resources.displayMetrics.density
        fun dp(value: Float): Int = (value * density).toInt().coerceAtLeast(1)

        val dialogBg = Color.parseColor(if (dark) "#0B0F17" else "#F3F4F6")
        val cardBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val cardStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val textPrimary = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val textSecondary = Color.parseColor(if (dark) "#94A3B8" else "#475569")
        val accentBlue = Color.parseColor(if (dark) "#38BDF8" else "#2563EB")
        val activeOrange = Color.parseColor("#EA580C")
        val okGreen = Color.parseColor(if (dark) "#4ADE80" else "#16A34A")

        val summaryText = buildSummaryText(snapshot)
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dialogBg)
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }

        // Nagłówek w stylu karty interfejsu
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
            text = "🛡️ Stan i historia DPF"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        headerCard.addView(TextView(context).apply {
            text = "Opel Insignia A20DTH · $ts"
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

        // Karta statusu wypalania
        val statusCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.5f), if (snapshot.regenActive) activeOrange else cardStroke)
            }
        }
        val statusLabel = when {
            snapshot.regenActive && !snapshot.activeElapsedLabel.isNullOrBlank() ->
                "🔥 Wypalanie aktywne (${snapshot.activeElapsedLabel})"
            snapshot.regenActive -> "🔥 Wypalanie aktywne"
            else -> "● Wypalanie nieaktywne"
        }
        statusCard.addView(TextView(context).apply {
            text = "STATUS FILTRA DPF"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        statusCard.addView(TextView(context).apply {
            text = statusLabel
            setTextColor(if (snapshot.regenActive) activeOrange else okGreen)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4f), 0, 0)
        })
        contentCol.addView(statusCard)

        // Karta parametrów na żywo
        val metricsCard = LinearLayout(context).apply {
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
        metricsCard.addView(TextView(context).apply {
            text = "PARAMETRY BIEŻĄCE"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })

        fun addMetricRow(label: String, value: String, valueColor: Int = textPrimary) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6f), 0, 0)
            }
            row.addView(TextView(context).apply {
                text = label
                setTextColor(textSecondary)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(context).apply {
                text = value
                setTextColor(valueColor)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            })
            metricsCard.addView(row)
        }

        addMetricRow("Zapełnienie (sadza)", snapshot.sootPct?.let { "$it%" } ?: "—", accentBlue)
        addMetricRow("Dystans od wypalania", snapshot.distanceSinceRegenKm?.let { "$it km" } ?: "—")
        addMetricRow("Ciśnienie różnicowe", snapshot.diffPressureKpa?.let { "$it kPa" } ?: "—")
        addMetricRow("Temperatura spalin (EGT)", snapshot.egtC?.let { "$it °C" } ?: "—")
        contentCol.addView(metricsCard)

        // Karta historii wypalań
        val historyCard = LinearLayout(context).apply {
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
        historyCard.addView(TextView(context).apply {
            text = "OSTATNIE WYPALANIA"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        if (snapshot.historyEntries.isEmpty()) {
            historyCard.addView(TextView(context).apply {
                text = "Brak zapisanych wpisów w historii lub brak dostępu do listy."
                setTextColor(textSecondary)
                textSize = 13f
                setPadding(0, dp(6f), 0, 0)
            })
        } else {
            snapshot.historyEntries.take(5).forEach { entry ->
                historyCard.addView(TextView(context).apply {
                    text = "• $entry"
                    setTextColor(textPrimary)
                    textSize = 13f
                    setPadding(0, dp(6f), 0, 0)
                })
            }
        }
        contentCol.addView(historyCard)

        scroll.addView(contentCol)
        root.addView(scroll)

        // Przyciski akcji na dole w stylu aplikacji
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
            copyToClipboard(summaryText)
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
            shareText(summaryText)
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
            putExtra(Intent.EXTRA_SUBJECT, "Raport DPF — Opel Insignia A20DTH")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij raport DPF"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Raport DPF", text))
        Toast.makeText(context, "Skopiowano raport DPF do schowka", Toast.LENGTH_SHORT).show()
    }
}
