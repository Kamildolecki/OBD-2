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

    private val statusNoise = setOf(
        "NO DATA",
        "SEARCHING...",
        "UNABLE TO CONNECT",
        "BUS INIT: ...ERROR",
        "BUS ERROR",
        "STOPPED",
        "?"
    )

    fun parseReply(
        rawResponse: String,
        expectedHeader: String? = "7E8"
    ): ParsedObdReply {
        val lines = rawResponse
            .replace("\r", "\n")
            .lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() && statusNoise.none { noise -> line.equals(noise, ignoreCase = true) }
            }

        val acceptedLines = mutableListOf<String>()
        val extractedBytes = mutableListOf<Int>()
        var detectedHeader: String? = null
        var negService: Int? = null
        var negCode: Int? = null

        for (line in lines) {
            val hex = line.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
            if (hex.length < 4) continue

            val split = splitCanHeaderHex(hex, expectedHeader) ?: continue
            val header = split.first
            val frameHex = split.second

            if (detectedHeader == null && header != null) {
                detectedHeader = header
            }

            val frameBytes = hexToBytes(frameHex)
            if (frameBytes.isEmpty()) continue

            val payload = stripIsoTpFraming(frameBytes)
            if (payload.isEmpty()) continue

            val negIdx = findNegativeResponseIndex(payload)
            if (negIdx >= 0) {
                negService = payload.getOrNull(negIdx + 1)
                negCode = payload.getOrNull(negIdx + 2)
                acceptedLines.add(line)
                continue
            }

            acceptedLines.add(line)
            extractedBytes.addAll(payload)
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

    fun extractDidPayload(payloadBytes: List<Int>, didHex: String): List<Int>? {
        val cleanDid = didHex.trim().uppercase(Locale.US).removePrefix("22")
        if (cleanDid.length != 4) return null
        val hi = cleanDid.substring(0, 2).toIntOrNull(16) ?: return null
        val lo = cleanDid.substring(2, 4).toIntOrNull(16) ?: return null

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
        val pid = cleanPid.toIntOrNull(16) ?: return null

        for (i in 0 until payloadBytes.size - 1) {
            if (payloadBytes[i] == 0x41 && payloadBytes[i + 1] == pid) {
                return payloadBytes.subList(i + 2, payloadBytes.size)
            }
        }
        return null
    }

    private fun splitCanHeaderHex(
        hex: String,
        expectedHeader: String?
    ): Pair<String?, String>? {
        // Standardowy 3-znakowy nagłówek CAN (np. 7E8, 7E9, 641) + PCI/dane
        if (hex.length >= 5 && hex.substring(0, 3).matches(Regex("[0-9A-F]{3}"))) {
            val possibleHeader = hex.substring(0, 3)
            if (expectedHeader != null && !possibleHeader.equals(expectedHeader, ignoreCase = true)) {
                return null
            }
            val rest = hex.substring(3)
            val normalizedRest = if (rest.length % 2 == 1 && rest.length >= 2) {
                // Gdy po 3-znakowym nagłówku (np. 7E8) idzie PCI 10 + długość, długość może być zapisana jako 1 lub 2 znaki
                rest
            } else {
                rest
            }
            return possibleHeader to normalizedRest
        }
        return null to hex
    }

    private fun stripIsoTpFraming(bytes: List<Int>): List<Int> {
        if (bytes.isEmpty()) return emptyList()
        val first = bytes[0]
        val frameType = (first ushr 4) and 0x0F
        return when (frameType) {
            0x0 -> {
                // Single Frame: dolny nibble = liczba bajtów danych
                val len = (first and 0x0F).coerceAtMost(bytes.size - 1)
                bytes.subList(1, 1 + len)
            }
            0x1 -> {
                // First Frame: 2 bajty PCI (10 LL), dalej dane
                if (bytes.size > 2) bytes.drop(2) else emptyList()
            }
            0x2 -> {
                // Consecutive Frame: 1 bajt PCI (21..2F), dalej dane
                if (bytes.size > 1) bytes.drop(1) else emptyList()
            }
            else -> bytes
        }
    }

    private fun findNegativeResponseIndex(bytes: List<Int>): Int {
        for (i in 0 until bytes.size - 2) {
            if (bytes[i] == 0x7F && (bytes[i + 1] == 0x22 || bytes[i + 1] == 0x01 || bytes[i + 1] == 0x19)) {
                return i
            }
        }
        return -1
    }

    private fun hexToBytes(hex: String): List<Int> {
        val evenLen = hex.length - (hex.length % 2)
        if (evenLen < 2) return emptyList()
        val out = ArrayList<Int>(evenLen / 2)
        var i = 0
        while (i + 1 < evenLen) {
            hex.substring(i, i + 2).toIntOrNull(16)?.let { out.add(it) }
            i += 2
        }
        return out
    }
}
