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

class DiagEngineHealthHelper(
    private val context: Context,
    private val isDarkTheme: () -> Boolean = { false }
) {

    data class EngineHealthSnapshot(
        val connected: Boolean,
        val rpm: Double,
        val speedKmh: Int,
        val boostBar: Double?,
        val mapKpa: Int?,
        val baroKpa: Int?,
        val mafGs: Double?,
        val intakeTempC: Int?,
        val railBar: Double?,
        val egrPct: Double?,
        val coolantC: Int?,
        val oilTempC: Int?,
        val voltageV: Double?,
        val minCrankVoltageV: Double?
    )

    fun evaluateAssessment(s: EngineHealthSnapshot): Pair<String, Boolean> {
        if (!s.connected && s.rpm <= 1.0 && s.voltageV == null) {
            return "Brak danych na żywo — połącz ELM327" to false
        }
        val issues = mutableListOf<String>()
        if (s.voltageV != null && s.voltageV < 13.4 && s.rpm > 700.0) {
            issues.add("niskie ładowanie")
        }
        if (s.minCrankVoltageV != null && s.minCrankVoltageV < 9.6) {
            issues.add("spadek napięcia przy rozruchu")
        }
        if (s.coolantC != null && s.coolantC >= 102) {
            issues.add("wysoka temp. płynu")
        }
        if (s.oilTempC != null && s.oilTempC >= 125) {
            issues.add("wysoka temp. oleju")
        }
        if (s.boostBar != null && s.boostBar > 1.85) {
            issues.add("wysokie doładowanie")
        }
        return if (issues.isEmpty()) {
            "✓ Parametry pracy silnika i osprzętu w normie" to false
        } else {
            "⚠️ Uwaga: ${issues.joinToString(", ")}" to true
        }
    }

    fun buildReportText(s: EngineHealthSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val (verdict, _) = evaluateAssessment(s)
        val boostStr = s.boostBar?.let { "%.2f bar".format(it).replace('.', ',') } ?: "—"
        val mafStr = s.mafGs?.let { "%.1f g/s".format(it).replace('.', ',') } ?: "—"
        val railStr = s.railBar?.let { "${it.toInt()} bar" } ?: "—"
        val egrStr = s.egrPct?.let { "${it.toInt()}%" } ?: "—"
        val iatStr = s.intakeTempC?.let { "$it °C" } ?: "—"
        val mapBaroStr = "${s.mapKpa?.let { "$it kPa" } ?: "—"} / ${s.baroKpa?.let { "$it kPa" } ?: "—"}"
        val voltStr = s.voltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"
        val crankStr = s.minCrankVoltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"

        return buildString {
            appendLine("=== KONDYCJA SILNIKA A20DTH ($ts) ===")
            appendLine("Ocena: $verdict")
            appendLine("Obroty: ${s.rpm.toInt()} obr./min | Prędkość: ${s.speedKmh} km/h")
            appendLine("Doładowanie: $boostStr | MAP / Baro: $mapBaroStr")
            appendLine("MAF: $mafStr | EGR: $egrStr | IAT: $iatStr")
            appendLine("Rail: $railStr | Płyn: ${s.coolantC?.let { "$it °C" } ?: "—"} | Olej: ${s.oilTempC?.let { "$it °C" } ?: "—"}")
            appendLine("Napięcie: $voltStr | Min. rozruch: $crankStr")
        }.trim()
    }

    fun showHealthDialog(snapshot: EngineHealthSnapshot) {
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

        val (verdictText, isWarning) = evaluateAssessment(snapshot)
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
                setStroke(dp(1.5f), if (isWarning) warnOrange else cardStroke)
            }
        }
        headerCard.addView(TextView(context).apply {
            text = "⚙️ Kondycja silnika A20DTH"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        headerCard.addView(TextView(context).apply {
            text = "$verdictText · $ts"
            setTextColor(if (isWarning) warnOrange else okGreen)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3f), 0, 0)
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

        fun addRow(parent: LinearLayout, label: String, value: String, color: Int = textPrimary) {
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
            row.addView(TextView(context).apply {
                text = value
                setTextColor(color)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            })
            parent.addView(row)
        }

        val boostCard = makeCard(topMarginDp = 0f)
        boostCard.addView(TextView(context).apply {
            text = "DOŁADOWANIE I DOLOT"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        addRow(
            boostCard,
            "Ciśnienie doładowania",
            snapshot.boostBar?.let { "%.2f bar".format(it).replace('.', ',') } ?: "—",
            accentBlue
        )
        addRow(
            boostCard,
            "MAP / Ciśn. barometryczne",
            "${snapshot.mapKpa?.let { "$it kPa" } ?: "—"} / ${snapshot.baroKpa?.let { "$it kPa" } ?: "—"}"
        )
        addRow(
            boostCard,
            "Przepływ powietrza (MAF)",
            snapshot.mafGs?.let { "%.1f g/s".format(it).replace('.', ',') } ?: "—"
        )
        addRow(
            boostCard,
            "Zawór EGR / Temp. dolotu",
            "${snapshot.egrPct?.let { "${it.toInt()}%" } ?: "—"} · ${snapshot.intakeTempC?.let { "$it °C" } ?: "—"}"
        )
        contentCol.addView(boostCard)

        val fuelPowerCard = makeCard()
        fuelPowerCard.addView(TextView(context).apply {
            text = "PALIWO, TERMIKA I ZASILANIE"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        addRow(fuelPowerCard, "Ciśnienie Rail", snapshot.railBar?.let { "${it.toInt()} bar" } ?: "—")
        addRow(
            fuelPowerCard,
            "Płyn / Olej",
            "${snapshot.coolantC?.let { "$it °C" } ?: "—"} / ${snapshot.oilTempC?.let { "$it °C" } ?: "—"}"
        )
        addRow(
            fuelPowerCard,
            "Napięcie / Min. rozruch",
            "${snapshot.voltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"} / " +
                "${snapshot.minCrankVoltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"}"
        )
        contentCol.addView(fuelPowerCard)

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
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(6f) }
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
            putExtra(Intent.EXTRA_SUBJECT, "Kondycja silnika A20DTH — OBD-2")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij raport silnika"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Kondycja silnika A20DTH", text))
        Toast.makeText(context, "Skopiowano raport silnika do schowka", Toast.LENGTH_SHORT).show()
    }
}
