package com.insignia.diag

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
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
    private val hexPairRegex = Regex("\\b[0-9A-Fa-f]{2}\\b")

    private fun csvEscape(value: String): String {
        val sanitized = value.replace("\r", " ").replace("\n", " ")
        val escaped = sanitized.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun parseHexStringToBytes(hexText: String): List<Int> {
        val out = mutableListOf<Int>()
        for (match in hexPairRegex.findAll(hexText)) {
            match.value.toIntOrNull(16)?.let { out.add(it) }
        }
        return out
    }

    private fun extractDataBytes(text: String): List<Int> {
        val cleaned = text.replace(rttSuffixRegex, "")
        dataBracketRegex.find(cleaned)?.let { match ->
            return parseHexStringToBytes(match.groupValues[1])
        }
        return emptyList()
    }

    private fun extractRawBytes(text: String): List<Int> {
        val cleaned = text.replace(rttSuffixRegex, "")
        rawBracketRegex.find(cleaned)?.let { match ->
            return parseHexStringToBytes(match.groupValues[1])
        }
        return emptyList()
    }

    private fun computeCleanU16(
        cmdUpper: String,
        dataBytes: List<Int>,
        rawBytes: List<Int>
    ): Int? {
        val idx417A = rawBytes.indices.firstOrNull { i ->
            i + 3 < rawBytes.size &&
                (rawBytes[i] and 0xFF) == 0x41 &&
                (rawBytes[i + 1] and 0xFF) == 0x7A
        }
        if (cmdUpper.endsWith("017A") && idx417A != null && idx417A + 3 < rawBytes.size) {
            val hi = rawBytes[idx417A + 2] and 0xFF
            val lo = rawBytes[idx417A + 3] and 0xFF
            return (hi shl 8) or lo
        }

        if (dataBytes.size >= 2) {
            return ((dataBytes[0] and 0xFF) shl 8) or (dataBytes[1] and 0xFF)
        }
        if (dataBytes.size == 1) {
            return dataBytes[0] and 0xFF
        }

        if (rawBytes.size in 2..4) {
            return ((rawBytes[0] and 0xFF) shl 8) or (rawBytes[1] and 0xFF)
        }
        return null
    }

    private fun decodeMessageSummary(
        command: String,
        dataBytes: List<Int>,
        rawBytes: List<Int>,
        rawMsg: String
    ): String {
        val cmdUpper = command.uppercase(Locale.US)
        val rawHexSpaced = rawBytes.joinToString(" ") { "%02X".format(Locale.US, it) }
        val dataHexSpaced = dataBytes.joinToString(" ") { "%02X".format(Locale.US, it) }

        if (rawBytes.size == 1 && rawBytes[0] == 0xED) {
            return "TRUNCATED_ED (niepełna ramka 0xED)"
        }

        if (rawHexSpaced.isNotEmpty()) {
            when {
                cmdUpper.endsWith("017A") || rawHexSpaced.contains("41 7A") -> {
                    DpfEgtDecoder.decode017ADpDiff(rawHexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("017C") || rawHexSpaced.contains("41 7C") -> {
                    DpfEgtDecoder.decode017CEgt(rawHexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("22303B") || rawHexSpaced.contains("62 30 3B") -> {
                    DpfEgtDecoder.decode22303BEgt(rawHexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("223275") || rawHexSpaced.contains("62 32 75") -> {
                    DpfEgtDecoder.decode223275Soot(rawHexSpaced)?.let { return it.formattedValue }
                }
                cmdUpper.endsWith("223277") || rawHexSpaced.contains("62 32 77") -> {
                    DpfEgtDecoder.decode223277KmSinceRegen(rawHexSpaced)?.let { return it.formattedValue }
                }
            }
        }

        if (dataBytes.isNotEmpty()) {
            when (cmdUpper) {
                "22303B" -> if (dataBytes.size >= 2) {
                    val u16 = ((dataBytes[0] and 0xFF) shl 8) or (dataBytes[1] and 0xFF)
                    val tempC = when {
                        u16 > 1500 -> u16 * 0.1 - 40.0
                        u16 > 950 -> u16 * 0.1
                        else -> u16.toDouble()
                    }
                    return String.format(Locale.US, "EGT (22303B): %.1f °C (u16=%d)", tempC, u16)
                }
                "223275" -> return "DPF sadza (223275): ${(dataBytes[0] and 0xFF).coerceIn(0, 100)}%"
                "223277" -> {
                    val km = when {
                        dataBytes.size >= 3 ->
                            ((dataBytes[0] and 0xFF) shl 16) or ((dataBytes[1] and 0xFF) shl 8) or (dataBytes[2] and 0xFF)
                        dataBytes.size == 2 ->
                            ((dataBytes[0] and 0xFF) shl 8) or (dataBytes[1] and 0xFF)
                        else -> dataBytes[0] and 0xFF
                    }
                    return "DPF km od wypalania (223277): $km km"
                }
                "223201" -> return "DID 223201: ${dataBytes[0] and 0xFF} (0x%02X)".format(Locale.US, dataBytes[0] and 0xFF)
                "221155" -> return "DID 221155: ${dataBytes[0] and 0xFF} (0x%02X)".format(Locale.US, dataBytes[0] and 0xFF)
                "221154" -> return "DID 221154: ${dataBytes[0] and 0xFF} (0x%02X)".format(Locale.US, dataBytes[0] and 0xFF)
                "221130" -> return "DID 221130: ${dataBytes[0] and 0xFF} (0x%02X)".format(Locale.US, dataBytes[0] and 0xFF)
                "221152" -> return "DID 221152: ${dataBytes[0] and 0xFF} (0x%02X)".format(Locale.US, dataBytes[0] and 0xFF)
            }

            if (dataHexSpaced.isNotEmpty()) {
                val map = InsigniaIsoTpDecoder.extractPayloads(dataHexSpaced)
                for ((k, list) in map) {
                    val sample = list.lastOrNull() ?: continue
                    InsigniaIsoTpDecoder.decodeSample(k, sample)?.let { dec ->
                        return "${dec.label}: ${dec.value} ${dec.unit}".trim()
                    }
                }
            }
        }

        val knownMatch = Regex(
            "([A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ_ /()-]{2,40}:\\s*-?\\d+(?:[.,]\\d+)?\\s*(?:°C|kPa|MPa|mA|%|km|V|rpm)?)"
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

                val dataBytes = extractDataBytes(payloadSource)
                val rawBytes = extractRawBytes(payloadSource)
                val bytesForHexCol = if (rawBytes.isNotEmpty()) rawBytes else dataBytes
                val hexBytesStr = bytesForHexCol.joinToString(" ") { "%02X".format(Locale.US, it) }

                val u16Val = computeCleanU16(command, dataBytes, rawBytes)
                val u16Str = u16Val?.toString().orEmpty()
                val decodedStr = decodeMessageSummary(command, dataBytes, rawBytes, msg)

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
        val authority = "${context.packageName}.fileprovider"
        val uri: Uri? = runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.getOrNull()

        val intent = if (uri != null) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "Logi OBD A20DTH — ${file.name}")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Logi OBD A20DTH — ${file.name}")
                putExtra(Intent.EXTRA_TEXT, content.take(250_000))
            }
        }

        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij CSV z logami OBD"))
        }
    }
}
