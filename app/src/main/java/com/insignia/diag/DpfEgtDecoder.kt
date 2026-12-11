package com.insignia.diag

import java.util.Locale

data class DecodedReading(
    val label: String,
    val rawHex: String,
    val dataBytes: List<Int>,
    val u16Value: Int?,
    val formattedValue: String,
    val needsCalibration: Boolean = false
)

object DpfEgtDecoder {

    fun reassembleMultiframe(rawResponse: String, expectedHeader: String = "7E8"): List<Int> {
        val parsed = ObdFrameParser.parseReply(rawResponse, expectedHeader = expectedHeader)
        if (!parsed.isNegativeResponse && parsed.payloadBytes.isNotEmpty()) {
            return parsed.payloadBytes
        }
        val fallback = ObdParsers.extractHexBytes(rawResponse)
        return if (fallback.isNotEmpty()) fallback else emptyList()
    }

    private fun extractPid7ABytes(bytes: List<Int>): List<Int>? {
        ObdFrameParser.extractPidPayload(bytes, "7A")?.let { return it }
        for (i in 0 until bytes.size - 2) {
            if ((bytes[i] and 0xFF) == 0x41 && (bytes[i + 1] and 0xFF) == 0x7A) {
                return bytes.subList(i + 2, bytes.size)
            }
        }
        return null
    }

    private fun extractPid7CBytes(bytes: List<Int>): List<Int>? {
        ObdFrameParser.extractPidPayload(bytes, "7C")?.let { return it }
        for (i in 0 until bytes.size - 2) {
            if ((bytes[i] and 0xFF) == 0x41 && (bytes[i + 1] and 0xFF) == 0x7C) {
                return bytes.subList(i + 2, bytes.size)
            }
        }
        return null
    }

    fun decode017ADpDiff(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val pidData = extractPid7ABytes(bytes) ?: return null
        if (pidData.size < 3) return null

        val hi = pidData[1] and 0xFF
        val lo = pidData[2] and 0xFF
        val rawSigned = ((hi shl 8) or lo).toShort().toInt()
        val kpa01 = rawSigned * 0.01
        val kpa10 = rawSigned * 0.1

        return DecodedReading(
            label = "DPF ciśnienie różnicowe (017A)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = pidData,
            u16Value = (hi shl 8) or lo,
            formattedValue = String.format(
                Locale.US,
                "DPF ΔP (017A): %.2f kPa (×0.1=%.1f kPa, raw=%d)",
                kpa01,
                kpa10,
                rawSigned
            ),
            needsCalibration = true
        )
    }

    fun decode017CEgt(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val pidData = extractPid7CBytes(bytes) ?: return null
        if (pidData.size < 3) return null

        val hi = pidData[1] and 0xFF
        val lo = pidData[2] and 0xFF
        val u16 = (hi shl 8) or lo
        val tempC = u16 * 0.1 - 40.0
        val hexPair = "%02X %02X".format(Locale.US, hi, lo)

        return DecodedReading(
            label = "EGT / temp. spalin (017C)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = pidData,
            u16Value = u16,
            formattedValue = String.format(Locale.US, "EGT (017C): %.1f °C (u16=%d, 0x%s)", tempC, u16, hexPair),
            needsCalibration = false
        )
    }

    fun decode22303BEgt(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "303B") ?: return null
        if (didData.size < 2) return null

        val hi = didData[0] and 0xFF
        val lo = didData[1] and 0xFF
        val u16 = (hi shl 8) or lo
        val tempC = when {
            u16 > 1500 -> u16 * 0.1 - 40.0
            u16 > 950 -> u16 * 0.1
            else -> u16.toDouble()
        }
        val hexPair = "%02X %02X".format(Locale.US, hi, lo)

        return DecodedReading(
            label = "EGT / DID 22303B",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = u16,
            formattedValue = String.format(Locale.US, "EGT (22303B): %.1f °C (u16=%d, 0x%s)", tempC, u16, hexPair),
            needsCalibration = false
        )
    }

    fun decode223275Soot(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "3275") ?: return null
        if (didData.isEmpty()) return null

        val sootPct = (didData[0] and 0xFF).coerceIn(0, 100)
        return DecodedReading(
            label = "DPF sadza (223275)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = sootPct,
            formattedValue = "DPF sadza (223275): $sootPct%"
        )
    }

    fun decode223277KmSinceRegen(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "3277") ?: return null
        if (didData.isEmpty()) return null

        val km = when {
            didData.size >= 3 ->
                ((didData[0] and 0xFF) shl 16) or ((didData[1] and 0xFF) shl 8) or (didData[2] and 0xFF)
            didData.size == 2 ->
                ((didData[0] and 0xFF) shl 8) or (didData[1] and 0xFF)
            else -> didData[0] and 0xFF
        }
        return DecodedReading(
            label = "DPF km od wypalania (223277)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = km.coerceAtMost(Int.MAX_VALUE),
            formattedValue = "DPF km od wypalania (223277): $km km"
        )
    }
}
