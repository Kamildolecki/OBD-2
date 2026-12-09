package com.insignia.diag

import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagObdLogHelper(
    private val logView: TextView?
) {

    enum class FilterMode(val label: String) {
        ALL("Wszystkie"),
        OBD("Tylko OBD"),
        ALERTS("Alerty i błędy")
    }

    private data class LogEntry(
        val timestamp: String,
        val tag: String,
        val message: String
    ) {
        fun formatted(): String = "[$timestamp] $tag $message"
    }

    private val entries = ArrayDeque<LogEntry>()
    private var currentFilter: FilterMode = FilterMode.ALL

    fun append(message: String, tag: String = "ℹ️") {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        if (entries.size >= 160) {
            entries.removeFirst()
        }
        entries.addLast(LogEntry(ts, tag, message))
        render()
    }

    fun appendObdFrame(command: String, response: String, rttMs: Long) {
        val compactResp = response.replace("\n", " | ").take(90)
        append("$command → $compactResp (${rttMs} ms)", tag = "🔌")
    }

    fun cycleFilter(): FilterMode {
        currentFilter = when (currentFilter) {
            FilterMode.ALL -> FilterMode.OBD
            FilterMode.OBD -> FilterMode.ALERTS
            FilterMode.ALERTS -> FilterMode.ALL
        }
        render()
        return currentFilter
    }

    fun clear() {
        entries.clear()
        render()
    }

    fun render() {
        val view = logView ?: return
        val filtered = entries.filter { entry ->
            when (currentFilter) {
                FilterMode.ALL -> true
                FilterMode.OBD -> entry.tag == "🔌" || entry.message.contains("01") || entry.message.contains("2211")
                FilterMode.ALERTS -> entry.tag == "⚠️" ||
                    entry.message.contains("ALERT", true) ||
                    entry.message.contains("Błąd", true) ||
                    entry.message.contains("ERROR", true)
            }
        }

        val prefix = if (currentFilter != FilterMode.ALL) {
            "[Filtr: ${currentFilter.label}]\n"
        } else {
            ""
        }
        view.text = if (filtered.isEmpty()) {
            "${prefix}Brak wpisów dla wybranego filtra."
        } else {
            prefix + filtered.joinToString("\n") { it.formatted() }
        }
    }
}
