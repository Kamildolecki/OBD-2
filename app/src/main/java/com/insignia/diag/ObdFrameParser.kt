package com.insignia.diag

import java.util.Locale

data class ParsedObdReply(
    val header: String?,
    val isNegativeResponse: Boolean,
    val negativeServiceId: Int?,
    val negativeCode: Int?,
    val payloadBytes: List<Int>,
    val rawLines: List<String>
)

object ObdFrameParser {

    /**
     * Parsuje odpowiedź ELM327 (również z włączonym AT H1 i wieloramkową).
     * Zwraca oczyszczony payload (bez nagłówka CAN i bajtów sterujących ISO-TP),
     * z wyraźnym oznaczeniem odpowiedzi negatywnej 7F.
     */
    fun parseReply(
        rawResponse: String,
        expectedHeader: String? = "7E8"
    ): ParsedObdReply {
        val lines = rawResponse
            .replace("\r", "\n")
            .lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.equals("NO DATA", ignoreCase = true) &&
                    !line.equals("SEARCHING...", ignoreCase = true) &&
                    !line.equals("UNABLE TO CONNECT", ignoreCase = true) &&
                    !line.equals("?", ignoreCase = true)
            }

        val acceptedLines = mutableListOf<String>()
        val extractedBytes = mutableListOf<Int>()
        var detectedHeader: String? = null
        var negService: Int? = null
        var negCode: Int? = null

        for (line in lines) {
            val hex = line.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
            if (hex.length < 2 || hex.length % 2 != 0) continue

            val bytes = (0 until hex.length step 2).map { idx ->
                hex.substring(idx, idx + 2).toInt(16)
            }

            // Obsługa standardowego 3-znakowego nagłówka CAN (np. 7E8, 641, 642)
            val frameInfo = splitHeaderAndPayload(bytes, expectedHeader) ?: continue
            if (detectedHeader == null && frameInfo.first != null) {
                detectedHeader = frameInfo.first
            }

            val data = frameInfo.second
            if (data.isEmpty()) continue

            // Sprawdzenie odpowiedzi negatywnej ISO 14229 / 15031: 7F <SID> <NRC>
            val negIdx = findNegativeResponseIndex(data)
            if (negIdx >= 0) {
                negService = data.getOrNull(negIdx + 1)
                negCode = data.getOrNull(negIdx + 2)
                acceptedLines.add(line)
                continue
            }

            acceptedLines.add(line)
            extractedBytes.addAll(data)
        }

        val isNegative = negService != null && extractedBytes.isEmpty()
        return ParsedObdReply(
            header = detectedHeader,
            isNegativeResponse = isNegative,
            negativeServiceId = negService,
            negativeCode = negCode,
            payloadBytes = extractedBytes,
            rawLines = acceptedLines
        )
    }

    /**
     * Wyciąga wartość dla zadanego DID-a Mode 22 (np. "303B", "3275")
     * lub PID-a Mode 01 (np. "7A", "7C", "2F").
     */
    fun extractDidPayload(payloadBytes: List<Int>, didHex: String): List<Int>? {
        val cleanDid = didHex.trim().uppercase(Locale.US).removePrefix("22")
        if (cleanDid.length != 4) return null
        val hi = cleanDid.substring(0, 2).toInt(16)
        val lo = cleanDid.substring(2, 4).toInt(16)

        for (i in 0 until payloadBytes.size - 2) {
            if (payloadBytes[i] == 0x62 && payloadBytes[i + 1] == hi && payloadBytes[i + 2] == lo) {
                return payloadBytes.subList(i + 3, payloadBytes.size)
            }
        }
        return null
    }

    fun extractPidPayload(payloadBytes: List<Int>, pidHex: String): List<Int>? {
        val cleanPid = pidHex.trim().uppercase(Locale.US).removePrefix("01")
        if (cleanPid.length != 2) return null
        val pid = cleanPid.toInt(16)

        for (i in 0 until payloadBytes.size - 1) {
            if (payloadBytes[i] == 0x41 && payloadBytes[i + 1] == pid) {
                return payloadBytes.subList(i + 2, payloadBytes.size)
            }
        }
        return null
    }

    private fun splitHeaderAndPayload(
        bytes: List<Int>,
        expectedHeader: String?
    ): Pair<String?, List<Int>>? {
        if (bytes.size >= 4) {
            val possibleHeader = String.format(Locale.US, "%02X%02X", bytes[0], bytes[1]).take(3)
            if (possibleHeader.matches(Regex("[0-9A-F]{3}"))) {
                if (expectedHeader != null && !possibleHeader.equals(expectedHeader, ignoreCase = true)) {
                    // Odrzuć obcy moduł (np. 641, 642, 643) gdy oczekujemy np. 7E8
                    return null
                }
                // W zapisie bez spacji z ELM327 często występuje: [7E] [80 | 81 | 82] [PCI/LEN...]
                // Zostawiamy bajty od indeksu 2 w górę, a PCI/ISO-TP obsługujemy niżej
                return possibleHeader to stripIsoTpFraming(bytes.drop(2))
            }
        }
        return null to stripIsoTpFraming(bytes)
    }

    private fun stripIsoTpFraming(bytes: List<Int>): List<Int> {
        if (bytes.isEmpty()) return emptyList()
        val first = bytes[0]
        val frameType = (first ushr 4) and 0x0F
        return when (frameType) {
            0x0 -> {
                // Single Frame: dolny nibble to długość danych
                val len = (first and 0x0F).coerceAtMost(bytes.size - 1)
                bytes.subList(1, 1 + len)
            }
            0x1 -> {
                // First Frame (wieloramkowe): pomijamy 2 bajty PCI (10 xx), bierzemy resztę ramki
                if (bytes.size > 2) bytes.drop(2) else emptyList()
            }
            0x2 -> {
                // Consecutive Frame (wieloramkowe): pomijamy 1 bajt PCI (21..2F)
                if (bytes.size > 1) bytes.drop(1) else emptyList()
            }
            else -> bytes
        }
    }

    private fun findNegativeResponseIndex(bytes: List<Int>): Int {
        for (i in 0 until bytes.size - 2) {
            if (bytes[i] == 0x7F && (bytes[i + 1] == 0x22 || bytes[i + 1] == 0x01)) {
                return i
            }
        }
        return -1
    }
}
