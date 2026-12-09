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

class DiagDpfSummaryHelper(
    private val context: Context
) {

    data class DpfSnapshot(
        val sootPct: Int?,
        val distanceSinceRegenKm: Int?,
        val diffPressureKpa: Int?,
        val egtC: Int?,
        val regenActive: Boolean,
        val activeElapsedLabel: String?,
        val controller: DiagDpfController? = null
    )

    fun buildSummaryText(s: DpfSnapshot): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val statusText = when {
            s.regenActive && !s.activeElapsedLabel.isNullOrBlank() -> "AKTYWNE (${s.activeElapsedLabel})"
            s.regenActive -> "AKTYWNE"
            else -> "nieaktywne"
        }
        val historyLines = extractHistoryLines(s.controller)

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
            if (historyLines.isEmpty()) {
                appendLine("• Brak zapisanych wpisów w historii lub brak dostępu do listy.")
            } else {
                historyLines.take(5).forEach { appendLine("• $it") }
            }
        }.trim()
    }

    private fun extractHistoryLines(controller: DiagDpfController?): List<String> {
        if (controller == null) return emptyList()
        val rawItems: Any? = runCatching {
            val field = controller.javaClass.declaredFields.firstOrNull { f ->
                List::class.java.isAssignableFrom(f.type)
            }
            if (field != null) {
                field.isAccessible = true
                field.get(controller)
            } else {
                val getter = controller.javaClass.methods.firstOrNull { m ->
                    m.parameterCount == 0 && List::class.java.isAssignableFrom(m.returnType)
                }
                getter?.invoke(controller)
            }
        }.getOrNull()

        val list = rawItems as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            if (item == null) return@mapNotNull null
            val formatted = runCatching {
                item.javaClass.methods.firstOrNull { m ->
                    m.parameterCount == 0 && m.name in listOf("toSummaryString", "formatLine", "toReadableString")
                }?.invoke(item)?.toString()
            }.getOrNull()
            (formatted ?: item.toString()).trim().takeIf { it.isNotEmpty() }
        }
    }

    fun showSummaryDialog(snapshot: DpfSnapshot) {
        val text = buildSummaryText(snapshot)
        AlertDialog.Builder(context)
            .setTitle("Stan i historia DPF")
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
