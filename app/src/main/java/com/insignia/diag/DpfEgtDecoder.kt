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

    /**
     * Składa linie wieloramkowe z ELM327 (np. "7E81009417A01001E00 7E821000000")
     * w jeden ciąg bajtów danych UDS/OBD (bez nagłówka 7E8 i bez PCI ISO-TP).
     */
    fun reassembleMultiframe(rawResponse: String, expectedHeader: String = "7E8"): List<Int> {
        val parsed = ObdFrameParser.parseReply(rawResponse, expectedHeader = expectedHeader)
        if (parsed.isNegativeResponse) return emptyList()
        return parsed.payloadBytes
    }

    fun decode017ADpDiff(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val pidData = ObdFrameParser.extractPidPayload(bytes, "7A") ?: return null
        if (pidData.size < 3) return null

        // Typowy układ dla PID 017A: [subIndex=0x01] [hi] [lo] ...
        val hi = pidData[1]
        val lo = pidData[2]
        val rawSigned = ((hi shl 8) or lo).toShort().toInt()
        val kpa = rawSigned * 0.01 // wstępna skala robocza do weryfikacji z logami na postoju/jeździe

        return DecodedReading(
            label = "DPF ciśnienie różnicowe (017A)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = pidData,
            u16Value = ((hi shl 8) or lo),
            formattedValue = String.format(Locale.US, "%.2f kPa (raw=%d)", kpa, rawSigned),
            needsCalibration = true
        )
    }

    fun decode017CEgt(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val pidData = ObdFrameParser.extractPidPayload(bytes, "7C") ?: return null
        if (pidData.size < 3) return null

        val hi = pidData[1]
        val lo = pidData[2]
        val u16 = (hi shl 8) or lo
        val hexPair = "%02X %02X".format(Locale.US, hi, lo)

        return DecodedReading(
            label = "EGT / temp. spalin (017C)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = pidData,
            u16Value = u16,
            formattedValue = "raw16=$u16 (0x$hexPair) — do kalibracji",
            needsCalibration = true
        )
    }

    fun decode22303BEgt(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "303B") ?: return null
        if (didData.size < 2) return null

        val hi = didData[0]
        val lo = didData[1]
        val u16 = (hi shl 8) or lo
        val hexPair = "%02X %02X".format(Locale.US, hi, lo)

        return DecodedReading(
            label = "EGT / DID 22303B",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = u16,
            formattedValue = "raw16=$u16 (0x$hexPair) — do kalibracji",
            needsCalibration = true
        )
    }

    fun decode223275Soot(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "3275") ?: return null
        if (didData.isEmpty()) return null

        val sootPct = didData[0]
        return DecodedReading(
            label = "DPF sadza (223275)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = sootPct,
            formattedValue = "$sootPct%"
        )
    }

    fun decode223277KmSinceRegen(rawResponse: String): DecodedReading? {
        val bytes = reassembleMultiframe(rawResponse, expectedHeader = "7E8")
        if (bytes.isEmpty()) return null
        val didData = ObdFrameParser.extractDidPayload(bytes, "3277") ?: return null
        if (didData.isEmpty()) return null

        val km = when {
            didData.size >= 3 -> (didData[0] shl 16) or (didData[1] shl 8) or didData[2]
            didData.size == 2 -> (didData[0] shl 8) or didData[1]
            else -> didData[0]
        }
        return DecodedReading(
            label = "DPF km od wypalania (223277)",
            rawHex = bytes.joinToString(" ") { "%02X".format(Locale.US, it) },
            dataBytes = didData,
            u16Value = km.coerceAtMost(Int.MAX_VALUE),
            formattedValue = "$km km"
        )
    }
}
