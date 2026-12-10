package com.insignia.diag

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagObdLogCsvExporter {

    private val lineRegex = Regex("^\\[(\\d{2}:\\d{2}:\\d{2})]\\s*(\\S+)?\\s*(.*)$")

    private fun csvEscape(value: String): String {
        val sanitized = value.replace("\r", " ").replace("\n", " ")
        val escaped = sanitized.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    fun buildCsvFromRawText(rawLogText: String): String {
        val lines = rawLogText.lines().filter { it.isNotBlank() }
        return buildString {
            appendLine("line_index,timestamp,tag,message,raw_line")
            lines.forEachIndexed { idx, line ->
                val match = lineRegex.matchEntire(line.trim())
                val ts = match?.groupValues?.getOrNull(1).orEmpty()
                val tag = match?.groupValues?.getOrNull(2).orEmpty()
                val msg = match?.groupValues?.getOrNull(3)?.ifBlank { line.trim() } ?: line.trim()
                appendLine(
                    listOf(
                        csvEscape((idx + 1).toString()),
                        csvEscape(ts),
                        csvEscape(tag),
                        csvEscape(msg),
                        csvEscape(line.trim())
                    ).joinToString(",")
                )
            }
        }
    }

    fun exportToCsvFile(context: Context, rawLogText: String): File {
        val dir = DiagPublicStorageHelper.getObdLogsFolder(context)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(dir, "obd_logs_$stamp.csv")
        outFile.writeText(buildCsvFromRawText(rawLogText), Charsets.UTF_8)
        DiagPublicStorageHelper.notifyFileCreated(context, outFile)
        return outFile
    }

    fun shareCsvContent(context: Context, file: File) {
        if (!file.exists()) return
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Logi OBD A20DTH — ${file.name}")
            putExtra(Intent.EXTRA_TEXT, content)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij CSV z logami OBD"))
        }
    }
}
