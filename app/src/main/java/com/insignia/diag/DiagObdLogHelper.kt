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

    companion object {
        // Limit wyłącznie dla widoku TextView na ekranie (zapobiega lagom UI przy tysiącach linii).
        // Pełna sesja w pamięci nie ma limitu 160 linii.
        private const val MAX_UI_RENDER_LINES = 300
    }

    private val sessionEntries = mutableListOf<LogEntry>()
    private var currentFilter: FilterMode = FilterMode.ALL
    private val mainHandler = Handler(Looper.getMainLooper())
    private val obdCmdRegex = Regex("\\b(01|03|04|07|09|22)[0-9A-Fa-f]{2,6}\\b")

    fun append(message: String, tag: String = "ℹ️") {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(sessionEntries) {
            sessionEntries.add(LogEntry(ts, tag, message))
        }
        render()
    }

    fun appendObdFrame(command: String, response: String, rttMs: Long) {
        // Nie ucinamy odpowiedzi (.take(90) usunięte), aby nie tracić końca ramek DATA=[...] / RAW=[...]
        val compactResp = response.replace("\r", " ").replace("\n", " | ").trim()
        append("$command → $compactResp (${rttMs} ms)", tag = "🔌")
    }

    /**
     * Zwraca pełny log całej sesji bez ucinania i bez aktywnego filtra UI.
     * Użyj tej metody podczas eksportu do pliku CSV.
     */
    fun getFullSessionLogText(): String {
        val snapshot = synchronized(sessionEntries) { sessionEntries.toList() }
        return snapshot.joinToString("\n") { it.formatted() }
    }

    fun getEntryCount(): Int {
        return synchronized(sessionEntries) { sessionEntries.size }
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
        synchronized(sessionEntries) {
            sessionEntries.clear()
        }
        render()
    }

    fun render() {
        val view = logView ?: return
        val snapshot = synchronized(sessionEntries) { sessionEntries.toList() }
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

        val visibleEntries = if (filtered.size > MAX_UI_RENDER_LINES) {
            filtered.takeLast(MAX_UI_RENDER_LINES)
        } else {
            filtered
        }

        val prefix = buildString {
            if (filter != FilterMode.ALL) {
                append("[Filtr: ${filter.label}]\n")
            }
            if (filtered.size > MAX_UI_RENDER_LINES) {
                append("... (wyświetlono ostatnie $MAX_UI_RENDER_LINES z ${filtered.size} wpisów; eksport CSV zapisuje całość)\n")
            }
        }

        val outText = if (visibleEntries.isEmpty()) {
            "${prefix}Brak wpisów dla wybranego filtra."
        } else {
            prefix + visibleEntries.joinToString("\n") { it.formatted() }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            view.text = outText
        } else {
            mainHandler.post { view.text = outText }
        }
    }
}
