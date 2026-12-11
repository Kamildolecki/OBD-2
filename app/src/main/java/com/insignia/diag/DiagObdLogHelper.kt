package com.insignia.diag

import android.os.Handler
import android.os.Looper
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val obdCmdRegex = Regex("\\b(01|03|04|07|09|22)[0-9A-Fa-f]{2,6}\\b")

    fun append(message: String, tag: String = "ℹ️") {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(entries) {
            if (entries.size >= 160) {
                entries.removeFirst()
            }
            entries.addLast(LogEntry(ts, tag, message))
        }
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
        synchronized(entries) {
            entries.clear()
        }
        render()
    }

    fun render() {
        val view = logView ?: return
        val snapshot = synchronized(entries) { entries.toList() }
        val filter = currentFilter

        val filtered = snapshot.filter { entry ->
            when (filter) {
                FilterMode.ALL -> true
                FilterMode.OBD -> entry.tag == "🔌" || obdCmdRegex.containsMatchIn(entry.message)
                FilterMode.ALERTS -> entry.tag == "⚠️" ||
                    entry.message.contains("ALERT", true) ||
                    entry.message.contains("Błąd", true) ||
                    entry.message.contains("ERROR", true)
            }
        }

        val prefix = if (filter != FilterMode.ALL) {
            "[Filtr: ${filter.label}]\n"
        } else {
            ""
        }
        val outText = if (filtered.isEmpty()) {
            "${prefix}Brak wpisów dla wybranego filtra."
        } else {
            prefix + filtered.joinToString("\n") { it.formatted() }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            view.text = outText
        } else {
            mainHandler.post { view.text = outText }
        }
    }
}
