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
import android.os.SystemClock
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
        val minCrankVoltageV: Double?,
        val lastElmUpdateMs: Long? = null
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

    fun formatLastElmRefresh(lastElmUpdateMs: Long?): String {
        if (lastElmUpdateMs == null || lastElmUpdateMs <= 0L) {
            return "brak odczytu z ELM327"
        }
        val elapsedSec = ((SystemClock.elapsedRealtime() - lastElmUpdateMs) / 1000L)
            .coerceAtLeast(0L)
        val approxTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            .format(Date(System.currentTimeMillis() - elapsedSec * 1000L))
        val ageLabel = when {
            elapsedSec < 2L -> "przed chwilą"
            elapsedSec < 60L -> "${elapsedSec} s temu"
            else -> "${elapsedSec / 60L} min temu"
        }
        return "$approxTime ($ageLabel)"
    }

    fun buildReportText(s: EngineHealthSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val (verdict, _) = evaluateAssessment(s)
        val boostStr = s.boostBar?.let { "%.2f bar".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"
        val mafStr = s.mafGs?.let { "%.1f g/s".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"
        val railStr = s.railBar?.let { "${it.toInt()} bar" } ?: "—"
        val egrStr = s.egrPct?.let { "${it.toInt()}%" } ?: "—"
        val iatStr = s.intakeTempC?.let { "$it °C" } ?: "—"
        val mapBaroStr = "${s.mapKpa?.let { "$it kPa" } ?: "—"} / ${s.baroKpa?.let { "$it kPa" } ?: "—"}"
        val voltStr = s.voltageV?.let { "%.1f V".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"
        val crankStr = s.minCrankVoltageV?.let { "%.1f V".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"

        return buildString {
            appendLine("=== KONDYCJA SILNIKA A20DTH ($ts) ===")
            appendLine("Ocena: $verdict")
            appendLine("Ostatni odczyt ELM327: ${formatLastElmRefresh(s.lastElmUpdateMs)}")
            appendLine("Obroty: ${s.rpm.toInt()} obr./min | Prędkość: ${s.speedKmh} km/h")
            appendLine("Doładowanie: $boostStr | MAP / Baro: $mapBaroStr")
            appendLine("MAF: $mafStr | EGR: $egrStr | IAT: $iatStr")
            appendLine("Rail: $railStr | Płyn: ${s.coolantC?.let { "$it °C" } ?: "—"} | Olej: ${s.oilTempC?.let { "$it °C" } ?: "—"}")
            appendLine("Napięcie: $voltStr | Min. rozruch: $crankStr")
        }.trim()
    }

    fun showHealthDialog(
        snapshot: EngineHealthSnapshot,
        snapshotProvider: (() -> EngineHealthSnapshot)? = null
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
            text = "⚙️ Kondycja silnika A20DTH"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        val tvStatusLine = TextView(context).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(3f), 0, 0)
        }
        val tvLastRefreshLine = TextView(context).apply {
            setTextColor(textSecondary)
            textSize = 12f
            setPadding(0, dp(2f), 0, 0)
        }
        headerCard.addView(tvStatusLine)
        headerCard.addView(tvLastRefreshLine)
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

        val boostCard = makeCard(topMarginDp = 0f)
        boostCard.addView(TextView(context).apply {
            text = "DOŁADOWANIE I DOLOT"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        val tvBoostVal = addValueRow(boostCard, "Ciśnienie doładowania", accentBlue)
        val tvMapBaroVal = addValueRow(boostCard, "MAP / Ciśn. barometryczne")
        val tvMafVal = addValueRow(boostCard, "Przepływ powietrza (MAF)")
        val tvEgrIatVal = addValueRow(boostCard, "Zawór EGR / Temp. dolotu")
        contentCol.addView(boostCard)

        val fuelPowerCard = makeCard()
        fuelPowerCard.addView(TextView(context).apply {
            text = "PALIWO, TERMIKA I ZASILANIE"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        val tvRailVal = addValueRow(fuelPowerCard, "Ciśnienie Rail")
        val tvCoolantOilVal = addValueRow(fuelPowerCard, "Płyn / Olej")
        val tvVoltCrankVal = addValueRow(fuelPowerCard, "Napięcie / Min. rozruch")
        contentCol.addView(fuelPowerCard)

        scroll.addView(contentCol)
        root.addView(scroll)

        var currentReportText = buildReportText(snapshot)

        fun renderSnapshot(s: EngineHealthSnapshot) {
            val (verdictText, isWarning) = evaluateAssessment(s)
            val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
            headerStrokeDrawable.setStroke(dp(1.5f), if (isWarning) warnOrange else cardStroke)
            tvStatusLine.text = "$verdictText · $ts"
            tvStatusLine.setTextColor(if (isWarning) warnOrange else okGreen)
            tvLastRefreshLine.text = "Ostatni odczyt ELM327: ${formatLastElmRefresh(s.lastElmUpdateMs)}"

            tvBoostVal.text = s.boostBar?.let { "%.2f bar".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"
            tvMapBaroVal.text = "${s.mapKpa?.let { "$it kPa" } ?: "—"} / ${s.baroKpa?.let { "$it kPa" } ?: "—"}"
            tvMafVal.text = s.mafGs?.let { "%.1f g/s".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"
            tvEgrIatVal.text = "${s.egrPct?.let { "${it.toInt()}%" } ?: "—"} · ${s.intakeTempC?.let { "$it °C" } ?: "—"}"

            tvRailVal.text = s.railBar?.let { "${it.toInt()} bar" } ?: "—"
            tvCoolantOilVal.text = "${s.coolantC?.let { "$it °C" } ?: "—"} / ${s.oilTempC?.let { "$it °C" } ?: "—"}"
            tvVoltCrankVal.text = "${s.voltageV?.let { "%.1f V".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"} / " +
                "${s.minCrankVoltageV?.let { "%.1f V".format(Locale.getDefault(), it).replace('.', ',') } ?: "—"}"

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
