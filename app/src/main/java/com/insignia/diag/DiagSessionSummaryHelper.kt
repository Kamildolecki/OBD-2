package com.insignia.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagSessionSummaryHelper(
    private val context: Context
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
        val dtcText = if (s.dtcCodes.isEmpty()) "Brak" else s.dtcCodes.joinToString(", ")

        return buildString {
            appendLine("=== PODSUMOWANIE SESJI OBD-2 ($ts) ===")
            appendLine("Połączenie: $connText")
            appendLine(
                "Trasa: ${"%.1f".format(s.tripDistanceKm).replace('.', ',')} km | " +
                    "Paliwo: ${"%.2f".format(s.tripFuelLiters).replace('.', ',')} l | " +
                    "Śr.: ${"%.1f".format(s.tripAvgFuel100).replace('.', ',')} l/100km"
            )
            appendLine(
                "Temperatury: Płyn ${s.coolantC?.let { "$it °C" } ?: "—"} | " +
                    "Olej ${s.oilTempC?.let { "$it °C" } ?: "—"} | " +
                    "EGT ${s.egtC?.let { "$it °C" } ?: "—"}"
            )
            appendLine(
                "DPF: Sadza ${s.sootPct?.let { "$it%" } ?: "—"} | " +
                    "Od wypalania: ${s.dpfDistanceKm?.let { "$it km" } ?: "—"} | " +
                    "Wypalanie: ${if (s.regenActive) "AKTYWNE" else "nieaktywne"}"
            )
            appendLine(
                "Napięcie: ${s.voltageV?.let { "${"%.1f".format(it).replace('.', ',')} V" } ?: "—"} | " +
                    "Prędkość: ${s.lastSpeedKmh} km/h"
            )
            appendLine("Kody DTC: $dtcText")
            appendLine(
                "ELM327: RTT ${s.elmRttMs?.let { "$it ms" } ?: "—"} | " +
                    "OK: ${s.elmOkCount} / Błędy: ${s.elmErrCount}"
            )
        }.trim()
    }

    fun showSummaryDialog(snapshot: SessionSnapshot) {
        val text = buildSummaryText(snapshot)
        AlertDialog.Builder(context)
            .setTitle("Podsumowanie sesji OBD-2")
            .setMessage(text)
            .setPositiveButton("Udostępnij") { _, _ ->
                shareText(text)
            }
            .setNeutralButton("Kopiuj") { _, _ ->
                copyToClipboard(text)
            }
            .setNegativeButton("Zamknij", null)
            .show()
    }

    fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Raport OBD-2 — Opel Insignia")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij podsumowanie OBD-2"))
        }
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Podsumowanie OBD-2", text))
        Toast.makeText(context, "Skopiowano podsumowanie do schowka", Toast.LENGTH_SHORT).show()
    }
}
