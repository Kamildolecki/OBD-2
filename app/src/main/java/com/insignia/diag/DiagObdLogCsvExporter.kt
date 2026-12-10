package com.insignia.diag

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagObdLogCsvExporter {

    private val lineRegex = Regex("^\\[(\\d{2}:\\d{2}:\\d{2})]\\s*(\\S+)?\\s*(.*)$")
    private val arrowRegex = Regex("^([0-9A-Fa-f]{2,8})\\s*(?:→|->)\\s*(.+)$")
    private val rttSuffixRegex = Regex("\\s*\\(\\d+\\s*ms\\)\\s*$")
    private val hexTokenRegex = Regex("\\b[0-9A-Fa-f]{2}\\b")
    private val hexRunRegex = Regex("[0-9A-Fa-f]{4,}")
    private val nonHexWords = setOf(
        "NO", "DATA", "STOPPED", "SEARCHING", "ERROR", "BUS", "INIT",
        "UNABLE", "TO", "CONNECT", "BUFFER", "FULL", "OK", "ALERT", "OBD"
    )

    private fun csvEscape(value: String): String {
        val sanitized = value.replace("\r", " ").replace("\n", " ")
        val escaped = sanitized.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun extractHexBytesList(text: String): List<Int> {
        val out = mutableListOf<Int>()
        val cleaned = text.replace(rttSuffixRegex, "")

        // Najpierw szukamy par hex oddzielonych spacjami / separatorami
        val spacedTokens = cleaned.split(Regex("[^0-9A-Fa-f]+"))
        var matchedSpaced = false
        for (tok in spacedTokens) {
            if (tok.length == 2 && tok.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }) {
                val upper = tok.uppercase(Locale.US)
                if (upper !in nonHexWords) {
                    tok.toIntOrNull(16)?.let {
                        out.add(it)
                        matchedSpaced = true
                    }
                }
            }
        }
        if (out.isNotEmpty() && matchedSpaced) return out

        // Awaryjnie: ciągłe bloki hex o parzystej długości (np. 7E81009417A01...)
        for (match in hexRunRegex.findAll(cleaned)) {
            val run = match.value
            if (run.length % 2 == 0) {
                var i = 0
                while (i + 1 < run.length) {
                    run.substring(i, i + 2).toIntOrNull(16)?.let { out.add(it) }
                    i += 2
                }
            }
        }
        return out
    }

    private fun decodeMessageSummary(command: String, payloadBytes: List<Int>, rawMsg: String): String {
        val cmdUpper = command.uppercase(Locale.US)
        val hexSpaced = payloadBytes.joinToString(" ") { "%02X".format(Locale.US, it) }

        if (hexSpaced.isNotEmpty()) {
            when {
                cmdUpper.endsWith("017A") || hexSpaced.contains("41 7A") -> {
                    DpfEgtDecoder.decode017ADpDiff(hexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("017C") || hexSpaced.contains("41 7C") -> {
                    DpfEgtDecoder.decode017CEgt(hexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("22303B") || hexSpaced.contains("62 30 3B") -> {
                    DpfEgtDecoder.decode22303BEgt(hexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("223275") || hexSpaced.contains("62 32 75") -> {
                    DpfEgtDecoder.decode223275Soot(hexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("223277") || hexSpaced.contains("62 32 77") -> {
                    DpfEgtDecoder.decode223277KmSinceRegen(hexSpaced)?.let { return it.formattedValue }
                }
            }

            // Próba przez InsigniaIsoTpDecoder dla standardowych DID/PID
            val map = InsigniaIsoTpDecoder.extractPayloads(hexSpaced)
            for ((k, list) in map) {
                val sample = list.lastOrNull() ?: continue
                InsigniaIsoTpDecoder.decodeSample(k, sample)?.let { dec ->
                    return "${dec.label}: ${dec.value} ${dec.unit}".trim()
                }
            }
        }

        // Jeśli w logu jest już sformatowana wartość (np. "Sadza: 42%" lub "EGT: 510°C")
        val knownMatch = Regex("([A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ_ /()-]{2,28}:\\s*-?\\d+(?:[.,]\\d+)?\\s*(?:°C|kPa|MPa|mA|%|km|V|rpm)?)")
            .find(rawMsg)
        if (knownMatch != null) return knownMatch.groupValues[1].trim()

        return if (rawMsg.contains("NO DATA", ignoreCase = true)) "NO DATA" else ""
    }

    fun buildCsvFromRawText(rawLogText: String): String {
        val lines = rawLogText.lines().filter { it.isNotBlank() }
        return buildString {
            appendLine("line_index,timestamp,tag,command,hex_bytes,u16,decoded,message,raw_line")
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                val match = lineRegex.matchEntire(trimmed)
                val ts = match?.groupValues?.getOrNull(1).orEmpty()
                val tag = match?.groupValues?.getOrNull(2).orEmpty()
                val msg = match?.groupValues?.getOrNull(3)?.ifBlank { trimmed } ?: trimmed

                val arrowMatch = arrowRegex.matchEntire(msg.replace(rttSuffixRegex, "").trim())
                val command = arrowMatch?.groupValues?.getOrNull(1)?.uppercase(Locale.US).orEmpty()
                val payloadSource = arrowMatch?.groupValues?.getOrNull(2) ?: msg

                val bytes = extractHexBytesList(payloadSource)
                val hexBytesStr = bytes.joinToString(" ") { "%02X".format(Locale.US, it) }
                val u16Val = if (bytes.size >= 2) {
                    ((bytes[bytes.size - 2] and 0xFF) shl 8) or (bytes[bytes.size - 1] and 0xFF)
                } else {
                    null
                }
                val u16Str = u16Val?.toString().orEmpty()
                val decodedStr = decodeMessageSummary(command, bytes, msg)

                appendLine(
                    listOf(
                        csvEscape((idx + 1).toString()),
                        csvEscape(ts),
                        csvEscape(tag),
                        csvEscape(command),
                        csvEscape(hexBytesStr),
                        csvEscape(u16Str),
                        csvEscape(decodedStr),
                        csvEscape(msg),
                        csvEscape(trimmed)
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
