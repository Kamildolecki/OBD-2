package com.insignia.diag

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagObdLogCsvExporter {

    private val lineRegex = Regex("^\\[(\\d{2}:\\d{2}:\\d{2})]\\s*(\\S+)?\\s*(.*)$")
    private val didLineRegex = Regex("^DID\\s+([0-9A-Fa-f]{2,6})\\s*(?:→|->)\\s*(.+)$")
    private val arrowRegex = Regex("^([0-9A-Fa-f]{2,8})\\s*(?:→|->)\\s*(.+)$")
    private val dataBracketRegex = Regex("\\bDATA=\\[([0-9A-Fa-f ]+)]")
    private val rawBracketRegex = Regex("\\bRAW=\\[([0-9A-Fa-f ]+)]")
    private val rttSuffixRegex = Regex("\\s*\\(\\d+\\s*ms\\)\\s*$")
    private val hexRunRegex = Regex("[0-9A-Fa-f]{4,}")
    private val nonHexWords = setOf(
        "NO", "DATA", "STOPPED", "SEARCHING", "ERROR", "BUS", "INIT",
        "UNABLE", "TO", "CONNECT", "BUFFER", "FULL", "OK", "ALERT", "OBD",
        "RAW", "DEC", "U16", "DID", "PID"
    )

    private fun csvEscape(value: String): String {
        val sanitized = value.replace("\r", " ").replace("\n", " ")
        val escaped = sanitized.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun parseHexStringToBytes(hexText: String): List<Int> {
        val out = mutableListOf<Int>()
        val spacedTokens = hexText.trim().split(Regex("[^0-9A-Fa-f]+"))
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

        for (match in hexRunRegex.findAll(hexText)) {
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

    private fun extractHexBytesList(text: String): List<Int> {
        val cleaned = text.replace(rttSuffixRegex, "")

        // Jeśli w linii występuje DATA=[...], priorytetowo bierzemy czyste bajty danych z DATA
        dataBracketRegex.find(cleaned)?.let { match ->
            val dataBytes = parseHexStringToBytes(match.groupValues[1])
            if (dataBytes.isNotEmpty()) return dataBytes
        }

        // W przeciwnym razie, jeśli występuje RAW=[...], bierzemy zawartość RAW
        rawBracketRegex.find(cleaned)?.let { match ->
            val rawBytes = parseHexStringToBytes(match.groupValues[1])
            if (rawBytes.isNotEmpty()) return rawBytes
        }

        return parseHexStringToBytes(cleaned)
    }

    private fun decodeMessageSummary(
        command: String,
        payloadBytes: List<Int>,
        rawMsg: String
    ): String {
        val cmdUpper = command.uppercase(Locale.US)
        val hexSpaced = payloadBytes.joinToString(" ") { "%02X".format(Locale.US, it) }

        // Pojedynczy bajt 0xED w logach DID bez prefiksu 62 wygląda na niepełną/błędną ramkę
        if (payloadBytes.size == 1 && payloadBytes[0] == 0xED && !hexSpaced.startsWith("62")) {
            return "Niepełna/błędna ramka (0xED)"
        }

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

            // Bezpośrednie dekodowanie czystych bajtów DATA dla znanych DID-ów
            if (cmdUpper == "22303B" && payloadBytes.size >= 2) {
                val u16 = ((payloadBytes[0] and 0xFF) shl 8) or (payloadBytes[1] and 0xFF)
                val tempC = if (u16 > 1000) u16 * 0.1 - 40.0 else u16.toDouble()
                return String.format(Locale.US, "EGT / DID 22303B: %.1f °C (u16=%d)", tempC, u16)
            }
            if (cmdUpper == "223275" && payloadBytes.isNotEmpty()) {
                return "DPF sadza (223275): ${payloadBytes[0] and 0xFF}%"
            }
            if (cmdUpper == "223277" && payloadBytes.isNotEmpty()) {
                val km = when {
                    payloadBytes.size >= 3 ->
                        ((payloadBytes[0] and 0xFF) shl 16) or ((payloadBytes[1] and 0xFF) shl 8) or (payloadBytes[2] and 0xFF)
                    payloadBytes.size == 2 ->
                        ((payloadBytes[0] and 0xFF) shl 8) or (payloadBytes[1] and 0xFF)
                    else -> payloadBytes[0] and 0xFF
                }
                return "DPF km od wypalania (223277): $km km"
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

        // Jeśli w logu jest już sformatowana wartość (np. "Napięcie: 13,4 V")
        val knownMatch = Regex(
            "([A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ_ /()-]{2,32}:\\s*-?\\d+(?:[.,]\\d+)?\\s*(?:°C|kPa|MPa|mA|%|km|V|rpm)?)"
        ).find(rawMsg)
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

                val cleanedMsg = msg.replace(rttSuffixRegex, "").trim()
                val didMatch = didLineRegex.matchEntire(cleanedMsg)
                val arrowMatch = if (didMatch == null) arrowRegex.matchEntire(cleanedMsg) else null

                val command = when {
                    didMatch != null -> didMatch.groupValues[1].uppercase(Locale.US)
                    arrowMatch != null -> arrowMatch.groupValues[1].uppercase(Locale.US)
                    else -> ""
                }
                val payloadSource = when {
                    didMatch != null -> didMatch.groupValues[2]
                    arrowMatch != null -> arrowMatch.groupValues[2]
                    else -> msg
                }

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
