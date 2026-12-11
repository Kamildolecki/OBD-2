package com.insignia.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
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
        val speedKmh: Int = 0,
        val rpm: Double = 0.0,
        val historyEntries: List<String> = emptyList()
    )

    data class DpfAssistantAdvice(
        val headline: String,
        val recommendation: String,
        val isWarning: Boolean
    )

    fun evaluateAssistant(s: DpfSnapshot): DpfAssistantAdvice {
        if (s.regenActive) {
            val timePart = s.activeElapsedLabel?.let { " (czas: $it)" }.orEmpty()
            val drivingHint = if (s.speedKmh < 55 || s.rpm < 1800.0) {
                "Jeśli możesz, utrzymaj płynną jazdę powyżej ~60 km/h / ok. 2000 obr./min i nie gaś silnika, dopóki EGT nie spadnie."
            } else {
                "Warunki na trasie sprzyjają wypalaniu — utrzymuj równą jazdę i nie przerywaj procesu."
            }
            return DpfAssistantAdvice(
                headline = "🔥 Trwa wypalanie DPF$timePart",
                recommendation = drivingHint,
                isWarning = true
            )
        }

        val soot = s.sootPct
        val egt = s.egtC
        val diff = s.diffPressureKpa

        if (soot != null && soot >= 85) {
            return DpfAssistantAdvice(
                headline = "⚠️ Krytyczne zapełnienie sadzą ($soot%)",
                recommendation = "Filtr jest bliski progu regeneracji. Unikaj krótkich odcinków i gaszenia silnika po krótkiej jeździe; zapewnij dogrzanie wydechu.",
                isWarning = true
            )
        }

        if (soot != null && soot >= 70) {
            val egtNote = if (egt != null && egt < 320) {
                " EGT wynosi obecnie $egt °C — do startu regeneracji potrzebne jest mocniejsze dogrzanie w trasie."
            } else {
                " Obserwuj temperaturę EGT i postęp trasy."
            }
            return DpfAssistantAdvice(
                headline = "🟠 Zbliża się wypalanie DPF ($soot%)",
                recommendation = "Zapełnienie jest podwyższone.$egtNote",
                isWarning = true
            )
        }

        if (diff != null && diff >= 45 && (soot == null || soot >= 40)) {
            return DpfAssistantAdvice(
                headline = "⚠️ Podwyższona różnica ciśnień ($diff kPa)",
                recommendation = "Sprawdź zachowanie układu wydechowego i czujnika różnicy ciśnień pod obciążeniem.",
                isWarning = true
            )
        }

        if (soot == null && egt == null) {
            return DpfAssistantAdvice(
                headline = "ℹ️ Brak pełnych danych DPF na żywo",
                recommendation = "Połącz ELM327 i odczekaj na odczyt sadzy (223275) oraz EGT (22303B / 017C), aby uzyskać pełną ocenę.",
                isWarning = false
            )
        }

        return DpfAssistantAdvice(
            headline = "✓ DPF w normie — brak potrzeby interwencji",
            recommendation = "Możesz jechać normalnie. Przy planowanym zjeździe z trasy zwróć uwagę tylko na ewentualny start wypalania.",
            isWarning = false
        )
    }

    fun buildReportText(s: DpfSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val advice = evaluateAssistant(s)
        val sootStr = s.sootPct?.let { "$it%" } ?: "—"
        val distStr = s.distanceSinceRegenKm?.let { "$it km" } ?: "—"
        val diffStr = s.diffPressureKpa?.let { "$it kPa" } ?: "—"
        val egtStr = s.egtC?.let { "$it °C" } ?: "—"
        val regenStr = if (s.regenActive) {
            "AKTYWNA (${s.activeElapsedLabel ?: "w toku"})"
        } else {
            "Nieaktywna"
        }

        return buildString {
            appendLine("=== ASYSTENT I PODSUMOWANIE DPF ($ts) ===")
            appendLine("Asystent: ${advice.headline}")
            appendLine("Zalecenie: ${advice.recommendation}")
            appendLine("Zapełnienie sadzą: $sootStr")
            appendLine("Wypalanie: $regenStr")
            appendLine("Dystans od wypalania: $distStr")
            appendLine("Różnica ciśnień: $diffStr")
            appendLine("Temperatura EGT: $egtStr")
            if (s.historyEntries.isNotEmpty()) {
                appendLine("Ostatnie wypalania (${s.historyEntries.size}):")
                s.historyEntries.take(5).forEach { entry ->
                    appendLine("  • $entry")
                }
            }
        }.trim()
    }

    fun showSummaryDialog(
        snapshot: DpfSnapshot,
        snapshotProvider: (() -> DpfSnapshot)? = null
    ) {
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
        val warnOrange = Color.parseColor("#EA580C")

        val headerStrokeDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f).toFloat()
            setColor(cardBg)
            setStroke(dp(1.5f), cardStroke)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dialogBg)
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }

        val headerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = headerStrokeDrawable
        }
        headerCard.addView(TextView(context).apply {
            text = "🛡️ Asystent DPF"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        val tvAdviceLine = TextView(context).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3f), 0, 0)
        }
        val tvRecommendationLine = TextView(context).apply {
            setTextColor(textPrimary)
            textSize = 13f
            setPadding(0, dp(5f), 0, 0)
        }
        headerCard.addView(tvAdviceLine)
        headerCard.addView(tvRecommendationLine)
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

        fun makeCard(topMarginDp: Float = 10f): LinearLayout = LinearLayout(context).apply {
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
            ).apply {
                if (topMarginDp > 0f) topMargin = dp(topMarginDp)
            }
        }

        fun addValueRow(parent: LinearLayout, label: String, color: Int = textPrimary): TextView {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5f), 0, 0)
            }
            row.addView(TextView(context).apply {
                text = label
                setTextColor(textSecondary)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val valueTv = TextView(context).apply {
                text = "—"
                setTextColor(color)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            }
            row.addView(valueTv)
            parent.addView(row)
            return valueTv
        }

        val statsCard = makeCard(topMarginDp = 0f)
        statsCard.addView(TextView(context).apply {
            text = "PARAMETRY FILTRA DPF"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        val tvSootVal = addValueRow(statsCard, "Zapełnienie sadzą", accentBlue)
        val tvRegenVal = addValueRow(statsCard, "Status wypalania")
        val tvDistVal = addValueRow(statsCard, "Dystans od wypalania")
        val tvDiffEgtVal = addValueRow(statsCard, "Różnica ciśnień / EGT")
        contentCol.addView(statsCard)

        val histCard = makeCard().apply {
            visibility = android.view.View.GONE
        }
        histCard.addView(TextView(context).apply {
            text = "OSTATNIE WYPALANIA"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        val histListCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        histCard.addView(histListCol)
        contentCol.addView(histCard)

        scroll.addView(contentCol)
        root.addView(scroll)

        var currentReportText = buildReportText(snapshot)

        fun renderSnapshot(s: DpfSnapshot) {
            val advice = evaluateAssistant(s)
            val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())

            headerStrokeDrawable.setStroke(dp(1.5f), if (advice.isWarning) warnOrange else cardStroke)
            tvAdviceLine.text = "${advice.headline} · $ts"
            tvAdviceLine.setTextColor(if (advice.isWarning) warnOrange else okGreen)
            tvRecommendationLine.text = advice.recommendation

            tvSootVal.text = s.sootPct?.let { "$it%" } ?: "—"
            tvRegenVal.text = if (s.regenActive) {
                "Aktywna (${s.activeElapsedLabel ?: "w toku"})"
            } else {
                "Nieaktywna"
            }
            tvRegenVal.setTextColor(if (s.regenActive) warnOrange else okGreen)
            tvDistVal.text = s.distanceSinceRegenKm?.let { "$it km" } ?: "—"
            tvDiffEgtVal.text = "${s.diffPressureKpa?.let { "$it kPa" } ?: "—"} · ${s.egtC?.let { "$it °C" } ?: "—"}"

            if (s.historyEntries.isNotEmpty()) {
                histCard.visibility = android.view.View.VISIBLE
                histListCol.removeAllViews()
                s.historyEntries.take(5).forEach { entry ->
                    histListCol.addView(TextView(context).apply {
                        text = "• $entry"
                        setTextColor(textPrimary)
                        textSize = 13f
                        setPadding(0, dp(4f), 0, 0)
                    })
                }
            } else {
                histCard.visibility = android.view.View.GONE
            }

            currentReportText = buildReportText(s)
        }

        renderSnapshot(snapshot)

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

        val refreshHandler = Handler(Looper.getMainLooper())
        val refreshRunnable = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                val nextSnapshot = snapshotProvider?.invoke() ?: snapshot
                renderSnapshot(nextSnapshot)
                refreshHandler.postDelayed(this, 1000L)
            }
        }

        dialog.setOnShowListener {
            refreshHandler.removeCallbacks(refreshRunnable)
            if (snapshotProvider != null) {
                refreshHandler.postDelayed(refreshRunnable, 1000L)
            }
        }
        dialog.setOnDismissListener {
            refreshHandler.removeCallbacks(refreshRunnable)
        }

        val copyBtn = makeActionButton(
            label = "Kopiuj",
            fillHex = if (dark) "#1E293B" else "#E2E8F0",
            strokeHex = if (dark) "#475569" else "#94A3B8",
            textHex = if (dark) "#F8FAFC" else "#0F172A"
        ) {
            copyToClipboard(currentReportText)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(6f) }
        }

        val shareBtn = makeActionButton(
            label = "Udostępnij",
            fillHex = if (dark) "#1E3A8A" else "#2563EB",
            strokeHex = if (dark) "#60A5FA" else "#1D4ED8",
            textHex = "#FFFFFF"
        ) {
            shareText(currentReportText)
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
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginStart = dp(6f) }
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
            putExtra(Intent.EXTRA_SUBJECT, "Asystent DPF A20DTH — OBD-2")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij raport DPF"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Asystent DPF A20DTH", text))
        Toast.makeText(context, "Skopiowano raport DPF do schowka", Toast.LENGTH_SHORT).show()
    }
}
