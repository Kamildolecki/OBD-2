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

class DiagSessionSummaryHelper(
    private val context: Context,
    private val isDarkTheme: () -> Boolean = { false }
) {

    data class SessionSnapshot(
        val deviceLabel: String,
        val connected: Boolean,
        val tripDistanceKm: Double,
        val tripFuelLiters: Double,
        val tripAvgFuel100: Double,
        val lastSpeedKmh: Int,
        val coolantC: Int?,
        val oilTempC: Int?,
        val egtC: Int?,
        val voltageV: Double?,
        val sootPct: Int?,
        val dpfDistanceKm: Int?,
        val regenActive: Boolean,
        val dtcCodes: List<String>,
        val elmRttMs: Long?,
        val elmOkCount: Int,
        val elmErrCount: Int
    )

    fun buildSummaryText(s: SessionSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val connText = if (s.connected) "Połączono (${s.deviceLabel})" else "Rozłączono (${s.deviceLabel})"
        val distStr = "%.1f km".format(s.tripDistanceKm).replace('.', ',')
        val fuelStr = "%.2f l".format(s.tripFuelLiters).replace('.', ',')
        val avgStr = "%.1f l/100km".format(s.tripAvgFuel100).replace('.', ',')
        val coolantStr = s.coolantC?.let { "$it °C" } ?: "—"
        val oilStr = s.oilTempC?.let { "$it °C" } ?: "—"
        val egtStr = s.egtC?.let { "$it °C" } ?: "—"
        val sootStr = s.sootPct?.let { "$it%" } ?: "—"
        val dpfDistStr = s.dpfDistanceKm?.let { "$it km" } ?: "—"
        val regenStr = if (s.regenActive) "aktywne" else "nieaktywne"
        val voltStr = s.voltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"
        val dtcStr = if (s.dtcCodes.isEmpty()) "Brak" else s.dtcCodes.joinToString(", ")
        val rttStr = s.elmRttMs?.let { "$it ms" } ?: "—"

        return buildString {
            appendLine("=== PODSUMOWANIE SESJI OBD-2 ($ts) ===")
            appendLine("Połączenie: $connText")
            appendLine("Trasa: $distStr | Paliwo: $fuelStr | Śr.: $avgStr")
            appendLine("Temperatury: Płyn $coolantStr | Olej $oilStr | EGT $egtStr")
            appendLine("DPF: Sadza $sootStr | Od wypalania: $dpfDistStr | Wypalanie: $regenStr")
            appendLine("Napięcie: $voltStr | Prędkość: ${s.lastSpeedKmh} km/h")
            appendLine("Kody DTC: $dtcStr")
            appendLine("ELM327: RTT $rttStr | OK: ${s.elmOkCount} / Błędy: ${s.elmErrCount}")
        }.trim()
    }

    fun showSummaryDialog(snapshot: SessionSnapshot) {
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
        val warnRed = Color.parseColor(if (dark) "#F87171" else "#DC2626")

        val summaryText = buildSummaryText(snapshot)
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dialogBg)
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }

        // Nagłówek i status połączenia
        val headerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14f).toFloat()
                setColor(cardBg)
                setStroke(dp(1.5f), if (snapshot.connected) okGreen else cardStroke)
            }
        }
        headerCard.addView(TextView(context).apply {
            text = "📊 Podsumowanie sesji OBD-2"
            setTextColor(textPrimary)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        headerCard.addView(TextView(context).apply {
            text = "${if (snapshot.connected) "● Połączono" else "● Rozłączono"} · ${snapshot.deviceLabel} · $ts"
            setTextColor(if (snapshot.connected) okGreen else textSecondary)
            textSize = 12f
            setTypeface(typeface, if (snapshot.connected) Typeface.BOLD else Typeface.NORMAL)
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

        fun makeSectionCard(strokeColor: Int = cardStroke, topMarginDp: Float = 10f): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14f).toFloat()
                    setColor(cardBg)
                    setStroke(dp(1.5f), strokeColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (topMarginDp > 0f) topMargin = dp(topMarginDp)
                }
            }
        }

        fun addMetricRow(parent: LinearLayout, label: String, value: String, valueColor: Int = textPrimary) {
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
                setTextColor(valueColor)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            })
            parent.addView(row)
        }

        // Karta 1: Trasa i paliwo
        val tripCard = makeSectionCard(topMarginDp = 0f)
        tripCard.addView(TextView(context).apply {
            text = "TRASA I PALIWO"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        addMetricRow(
            tripCard,
            "Dystans trasy",
            "%.1f km".format(snapshot.tripDistanceKm).replace('.', ','),
            accentBlue
        )
        addMetricRow(
            tripCard,
            "Zużyte paliwo",
            "%.2f l".format(snapshot.tripFuelLiters).replace('.', ',')
        )
        addMetricRow(
            tripCard,
            "Średnie spalanie",
            "%.1f l/100km".format(snapshot.tripAvgFuel100).replace('.', ',')
        )
        addMetricRow(tripCard, "Prędkość bieżąca", "${snapshot.lastSpeedKmh} km/h")
        contentCol.addView(tripCard)

        // Karta 2: Silnik i DPF
        val engineCard = makeSectionCard(
            strokeColor = if (snapshot.regenActive) warnOrange else cardStroke
        )
        engineCard.addView(TextView(context).apply {
            text = "SILNIK I FILTR DPF"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        addMetricRow(engineCard, "Temperatura płynu", snapshot.coolantC?.let { "$it °C" } ?: "—")
        addMetricRow(engineCard, "Temperatura oleju", snapshot.oilTempC?.let { "$it °C" } ?: "—")
        addMetricRow(engineCard, "Temperatura EGT", snapshot.egtC?.let { "$it °C" } ?: "—")
        addMetricRow(
            engineCard,
            "Sadza DPF / Od wypalania",
            "${snapshot.sootPct?.let { "$it%" } ?: "—"} / ${snapshot.dpfDistanceKm?.let { "$it km" } ?: "—"}"
        )
        addMetricRow(
            engineCard,
            "Wypalanie DPF",
            if (snapshot.regenActive) "🔥 Aktywne" else "Nieaktywne",
            if (snapshot.regenActive) warnOrange else okGreen
        )
        addMetricRow(
            engineCard,
            "Napięcie instalacji",
            snapshot.voltageV?.let { "%.1f V".format(it).replace('.', ',') } ?: "—"
        )
        contentCol.addView(engineCard)

        // Karta 3: DTC i komunikacja ELM327
        val diagCard = makeSectionCard(
            strokeColor = if (snapshot.dtcCodes.isNotEmpty()) warnRed else cardStroke
        )
        diagCard.addView(TextView(context).apply {
            text = "DIAGNOSTYKA DTC I ELM327"
            setTextColor(textSecondary)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        addMetricRow(
            diagCard,
            "Kody DTC",
            if (snapshot.dtcCodes.isEmpty()) "Brak" else snapshot.dtcCodes.joinToString(", "),
            if (snapshot.dtcCodes.isEmpty()) okGreen else warnRed
        )
        addMetricRow(
            diagCard,
            "Czas odpowiedzi (RTT)",
            snapshot.elmRttMs?.let { "$it ms" } ?: "—"
        )
        addMetricRow(
            diagCard,
            "Ramki OK / Błędy",
            "${snapshot.elmOkCount} / ${snapshot.elmErrCount}"
        )
        contentCol.addView(diagCard)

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
            putExtra(Intent.EXTRA_SUBJECT, "Podsumowanie sesji OBD-2 — Opel Insignia A20DTH")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij podsumowanie sesji"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Podsumowanie sesji OBD-2", text))
        Toast.makeText(context, "Skopiowano podsumowanie sesji do schowka", Toast.LENGTH_SHORT).show()
    }
}
