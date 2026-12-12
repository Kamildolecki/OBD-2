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
    private val didLineRegex = Regex("^DID\\s+([0-9A-Fa-f]{2,6})\\s*(?:→|->)\\s*(.+)$", RegexOption.IGNORE_CASE)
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
            match.value.toIntOrNull(16)?.let { out.add(it and 0xFF) }
        }
        return out
    }

    private fun normalizeCommand(rawCmd: String, isDidPrefix: Boolean): String {
        val clean = rawCmd.replace(" ", "").uppercase(Locale.US)
        if (clean.isEmpty()) return ""
        return if (isDidPrefix && clean.length == 4 && !clean.startsWith("22")) {
            "22$clean"
        } else {
            clean
        }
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

    private fun extractPayloadFromRaw(cmdUpper: String, rawBytes: List<Int>): List<Int> {
        if (rawBytes.isEmpty()) return emptyList()

        if (cmdUpper.startsWith("22") && cmdUpper.length == 6) {
            val didHi = cmdUpper.substring(2, 4).toIntOrNull(16)
            val didLo = cmdUpper.substring(4, 6).toIntOrNull(16)
            if (didHi != null && didLo != null) {
                val idx62 = rawBytes.indices.firstOrNull { i ->
                    i + 2 < rawBytes.size &&
                        rawBytes[i] == 0x62 &&
                        rawBytes[i + 1] == didHi &&
                        rawBytes[i + 2] == didLo
                }
                if (idx62 != null && idx62 + 3 < rawBytes.size) {
                    return rawBytes.subList(idx62 + 3, rawBytes.size)
                }
            }
        }

        if (cmdUpper.startsWith("01") && cmdUpper.length == 4) {
            val pid = cmdUpper.substring(2, 4).toIntOrNull(16)
            if (pid != null) {
                val idx41 = rawBytes.indices.firstOrNull { i ->
                    i + 1 < rawBytes.size &&
                        rawBytes[i] == 0x41 &&
                        rawBytes[i + 1] == pid
                }
                if (idx41 != null && idx41 + 2 < rawBytes.size) {
                    return rawBytes.subList(idx41 + 2, rawBytes.size)
                }
            }
        }

        val generic62 = rawBytes.indices.firstOrNull { i ->
            i + 3 < rawBytes.size && rawBytes[i] == 0x62
        }
        if (generic62 != null) {
            return rawBytes.subList(generic62 + 3, rawBytes.size)
        }

        return emptyList()
    }

    private fun computeCleanValues(payloadBytes: List<Int>): Pair<Int?, Int?> {
        if (payloadBytes.isEmpty()) return null to null

        val u16 = when {
            payloadBytes.size >= 2 -> ((payloadBytes[0] and 0xFF) shl 8) or (payloadBytes[1] and 0xFF)
            else -> payloadBytes[0] and 0xFF
        }

        val u24 = when {
            payloadBytes.size >= 3 ->
                ((payloadBytes[0] and 0xFF) shl 16) or
                    ((payloadBytes[1] and 0xFF) shl 8) or
                    (payloadBytes[2] and 0xFF)
            else -> u16
        }

        return u16 to u24
    }

    private fun decodeMessageSummary(
        command: String,
        effectiveDataBytes: List<Int>,
        rawBytes: List<Int>,
        rawMsg: String
    ): String {
        val cmdUpper = command.uppercase(Locale.US)
        val rawHexSpaced = rawBytes.joinToString(" ") { "%02X".format(Locale.US, it) }

        if (rawBytes.size == 1 && rawBytes[0] == 0xED) {
            return "TRUNCATED_ED (niepełna ramka 0xED)"
        }

        // 1. Główna ścieżka ujednolicona: delegacja czystego payloadu bezpośrednio do InsigniaIsoTpDecoder
        if (cmdUpper.isNotEmpty() && effectiveDataBytes.isNotEmpty()) {
            val payloadArray = ByteArray(effectiveDataBytes.size) { i -> effectiveDataBytes[i].toByte() }
            InsigniaIsoTpDecoder.decodeSample(cmdUpper, payloadArray)?.let { dec ->
                return dec.formattedValue
            }
        }

        // 2. Fallback po surowej ramce ISO-TP (gdy komenda w logu była pusta lub wieloramkowa)
        if (rawHexSpaced.isNotEmpty()) {
            val extractedMap = InsigniaIsoTpDecoder.extractPayloads(rawHexSpaced)
            for ((k, list) in extractedMap) {
                val sample = list.lastOrNull() ?: continue
                InsigniaIsoTpDecoder.decodeSample(k, sample)?.let { dec ->
                    return dec.formattedValue
                }
            }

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

        // 3. Fallback dla pozostałych nieznanych DID-ów diagnostycznych
        if (effectiveDataBytes.isNotEmpty() && cmdUpper.startsWith("22")) {
            val b0 = effectiveDataBytes[0] and 0xFF
            val extra = when {
                effectiveDataBytes.size >= 3 -> {
                    val u24 = ((effectiveDataBytes[0] and 0xFF) shl 16) or
                        ((effectiveDataBytes[1] and 0xFF) shl 8) or
                        (effectiveDataBytes[2] and 0xFF)
                    " | u24=$u24"
                }
                effectiveDataBytes.size == 2 -> {
                    val u16 = ((effectiveDataBytes[0] and 0xFF) shl 8) or (effectiveDataBytes[1] and 0xFF)
                    " | u16=$u16"
                }
                else -> ""
            }
            return "DID $cmdUpper: $b0 (0x%02X)$extra".format(Locale.US, b0)
        }

        val knownMatch = Regex(
            "([A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ_ /()-]{2,40}:\\s*-?\\d+(?:[.,]\\d+)?\\s*(?:°C|kPa|MPa|mA|%|km|V|rpm|g/s|mm³)?)"
        ).find(rawMsg)
        if (knownMatch != null) return knownMatch.groupValues[1].trim()

        return if (rawMsg.contains("NO DATA", ignoreCase = true)) "NO DATA" else ""
    }

    fun buildCsvFromRawText(rawLogText: String): String {
        val lines = rawLogText.lines().filter { it.isNotBlank() }
        return buildString {
            appendLine("line_index,timestamp,tag,command,data_bytes,raw_bytes,u16,u24,decoded,message,raw_line")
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
                    didMatch != null -> normalizeCommand(didMatch.groupValues[1], isDidPrefix = true)
                    arrowMatch != null -> normalizeCommand(arrowMatch.groupValues[1], isDidPrefix = false)
                    else -> ""
                }
                val payloadSource = when {
                    didMatch != null -> didMatch.groupValues[2]
                    arrowMatch != null -> arrowMatch.groupValues[2]
                    else -> msg
                }

                val explicitDataBytes = extractDataBytes(payloadSource)
                val rawBytes = extractRawBytes(payloadSource)

                val effectiveDataBytes = if (explicitDataBytes.isNotEmpty()) {
                    explicitDataBytes
                } else {
                    extractPayloadFromRaw(command, rawBytes)
                }

                val dataHexStr = effectiveDataBytes.joinToString(" ") { "%02X".format(Locale.US, it) }
                val rawHexStr = rawBytes.joinToString(" ") { "%02X".format(Locale.US, it) }

                val (u16Val, u24Val) = computeCleanValues(effectiveDataBytes)
                val u16Str = u16Val?.toString().orEmpty()
                val u24Str = u24Val?.toString().orEmpty()
                val decodedStr = decodeMessageSummary(command, effectiveDataBytes, rawBytes, msg)

                appendLine(
                    listOf(
                        csvEscape((idx + 1).toString()),
                        csvEscape(ts),
                        csvEscape(tag),
                        csvEscape(command),
                        csvEscape(dataHexStr),
                        csvEscape(rawHexStr),
                        csvEscape(u16Str),
                        csvEscape(u24Str),
                        csvEscape(decodedStr),
                        csvEscape(msg),
                        csvEscape(trimmed)
                    ).joinToString(",")
                )
            }
        }
    }

    fun exportSessionToCsvFile(context: Context, logHelper: DiagObdLogHelper): File {
        return exportToCsvFile(context, logHelper.getFullSessionLogText())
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
                putExtra(Intent.EXTRA_TEXT, content)
            }
        }

        runCatching {
            context.startActivity(Intent.createChooser(intent, "Udostępnij CSV z logami OBD"))
        }
    }
}
