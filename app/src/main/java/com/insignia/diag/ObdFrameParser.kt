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

        var expectedMultiFrameLen: Int? = null
        val multiFrameBuffer = mutableListOf<Int>()

        for (line in lines) {
            val hex = line.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
            if (hex.length < 2) continue

            val (header, frameHex) = extractHeaderAndFrame(hex, expectedHeader) ?: continue
            val frameBytes = hexToBytes(frameHex)
            if (frameBytes.isEmpty()) continue

            if (detectedHeader == null && header != null) {
                detectedHeader = header
            }

            val first = frameBytes[0]
            val pciType = (first ushr 4) and 0x0F

            when (pciType) {
                0x0 -> {
                    // Single Frame: dolny nibble = długość danych
                    val len = (first and 0x0F).coerceAtMost(frameBytes.size - 1)
                    val payload = frameBytes.subList(1, 1 + len)
                    if (payload.isEmpty()) continue
                    val neg = findNegativeResponse(payload)
                    if (neg != null) {
                        negService = neg.first
                        negCode = neg.second
                        acceptedLines.add(line)
                        continue
                    }
                    acceptedLines.add(line)
                    extractedBytes.addAll(payload)
                }

                0x1 -> {
                    // First Frame: 10 LL (lub 1x xx) -> długość 12-bitowa
                    if (frameBytes.size <= 2) continue
                    val totalLen = (((first and 0x0F) shl 8) or (frameBytes[1] and 0xFF)).coerceAtLeast(0)
                    expectedMultiFrameLen = totalLen
                    multiFrameBuffer.clear()
                    multiFrameBuffer.addAll(frameBytes.drop(2))
                    acceptedLines.add(line)
                }

                0x2 -> {
                    // Consecutive Frame: 21..2F
                    if (frameBytes.size <= 1) continue
                    multiFrameBuffer.addAll(frameBytes.drop(1))
                    acceptedLines.add(line)

                    val targetLen = expectedMultiFrameLen
                    if (targetLen != null && multiFrameBuffer.size >= targetLen) {
                        val payload = multiFrameBuffer.subList(0, targetLen)
                        val neg = findNegativeResponse(payload)
                        if (neg != null) {
                            negService = neg.first
                            negCode = neg.second
                        } else {
                            extractedBytes.addAll(payload)
                        }
                        expectedMultiFrameLen = null
                        multiFrameBuffer.clear()
                    }
                }

                else -> {
                    // Surowe bajty bez PCI ISO-TP (np. starsze odpowiedzi)
                    val neg = findNegativeResponse(frameBytes)
                    if (neg != null) {
                        negService = neg.first
                        negCode = neg.second
                        acceptedLines.add(line)
                        continue
                    }
                    acceptedLines.add(line)
                    extractedBytes.addAll(frameBytes)
                }
            }
        }

        // Jeśli ramka wieloramkowa nie domknęła pełnej liczby bajtów, weź to co przyszło
        if (multiFrameBuffer.isNotEmpty()) {
            val payload = expectedMultiFrameLen?.let { multiFrameBuffer.take(it) } ?: multiFrameBuffer.toList()
            val neg = findNegativeResponse(payload)
            if (neg != null) {
                negService = neg.first
                negCode = neg.second
            } else {
                extractedBytes.addAll(payload)
            }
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

    private fun extractHeaderAndFrame(
        hex: String,
        expectedHeader: String?
    ): Pair<String?, String>? {
        // Jeśli linia zaczyna się od znanego nagłówka 3-znakowego (np. 7E8, 7E9, 641, 642...)
        if (hex.length >= 5) {
            val prefix3 = hex.substring(0, 3)
            val firstByteAfter3 = hex.substring(3, 5).toIntOrNull(16)
            val looksLikeCanHeader = firstByteAfter3 != null &&
                (prefix3.startsWith("7E") || prefix3.startsWith("64") || prefix3.startsWith("76"))

            if (looksLikeCanHeader) {
                if (expectedHeader != null && !prefix3.equals(expectedHeader, ignoreCase = true)) {
                    return null
                }
                return prefix3 to hex.substring(3)
            }
        }
        // Tryb bez nagłówka (AT H0): cała linia to PCI + dane
        return null to hex
    }

    private fun findNegativeResponse(bytes: List<Int>): Pair<Int, Int>? {
        for (i in 0 until bytes.size - 2) {
            if (bytes[i] == 0x7F && bytes[i + 1] != 0x7F) {
                return bytes[i + 1] to bytes[i + 2]
            }
        }
        return null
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
