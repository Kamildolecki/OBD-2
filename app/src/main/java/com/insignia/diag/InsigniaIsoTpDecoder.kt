package com.insignia.diag

import kotlin.math.roundToInt

data class DecodedTelemetry(
    val key: String,
    val label: String,
    val value: Double,
    val unit: String,
    val rawHex: String
)

object InsigniaIsoTpDecoder {

    private val nonHex = Regex("[^0-9A-Fa-f]")

    /**
     * Skleja ramki pojedyncze (7E8 0L ...) oraz wieloramkowe (7E8 10 LL ... + 7E8 21 ...).
     * Zwraca mapę np. "223275" -> lista ByteArray, "017A" -> lista ByteArray, "017C" -> lista ByteArray.
     */
    fun extractPayloads(rawResponse: String): Map<String, List<ByteArray>> {
        val lines = rawResponse
            .replace("\r", "\n")
            .lines()
            .map { it.trim().replace(nonHex, "").uppercase() }
            .filter { it.isNotEmpty() }

        val out = linkedMapOf<String, MutableList<ByteArray>>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]

            // Single Frame: 7E8 0L 62 XX XX [DATA...]
            if (line.startsWith("7E80") && line.length >= 11) {
                val pciLen = line[4].digitToIntOrNull(16) ?: 0
                val service = line.substring(5, 7)
                if (service == "62" && pciLen >= 3) {
                    val did = "22" + line.substring(7, 11)
                    val dataBytes = (pciLen - 3).coerceAtLeast(0)
                    val endIdx = (11 + dataBytes * 2).coerceAtMost(line.length)
                    out.getOrPut(did) { mutableListOf() }.add(hexToBytes(line.substring(11, endIdx)))
                }
            }

            // Multi-Frame First Frame: 7E8 10 LL [62/41] ... + kolejne 7E8 21 ... / 7E8 22 ...
            if (line.startsWith("7E810") && line.length >= 11) {
                val totalLen = line.substring(5, 7).toIntOrNull(16) ?: 0
                val sb = StringBuilder(line.substring(7))
                var j = i + 1
                while (j < lines.size && lines[j].startsWith("7E82")) {
                    if (lines[j].length > 5) {
                        sb.append(lines[j].substring(5))
                    }
                    j++
                }
                val fullHex = sb.toString()
                if (totalLen >= 3 && fullHex.length >= 6) {
                    val service = fullHex.substring(0, 2)
                    val payloadHex = fullHex.substring(2, (totalLen * 2).coerceAtMost(fullHex.length))
                    if (service == "62" && payloadHex.length >= 4) {
                        val did = "22" + payloadHex.substring(0, 4)
                        out.getOrPut(did) { mutableListOf() }.add(hexToBytes(payloadHex.substring(4)))
                    } else if (service == "41" && payloadHex.length >= 2) {
                        val pid = "01" + payloadHex.substring(0, 2)
                        out.getOrPut(pid) { mutableListOf() }.add(hexToBytes(payloadHex.substring(2)))
                    }
                }
                i = j - 1
            }

            i++
        }
        return out
    }

    fun decodeSample(key: String, b: ByteArray): DecodedTelemetry? {
        if (b.isEmpty()) return null
        val hex = b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
        val u = { idx: Int -> if (idx < b.size) (b[idx].toInt() and 0xFF) else 0 }
        val s8 = { idx: Int -> if (idx < b.size) b[idx].toInt() else 0 }
        val u16 = { idx: Int -> ((u(idx) shl 8) or u(idx + 1)) }
        val u24 = { idx: Int -> ((u(idx) shl 16) or (u(idx + 1) shl 8) or u(idx + 2)) }

        return when (key.uppercase()) {
            "223275" -> DecodedTelemetry(key, "DPF Soot Filling", u(0).toDouble(), "%", hex)
            "223277" -> DecodedTelemetry(key, "DPF Dist Since Regen", u24(0).toDouble(), "km", hex)
            "223276" -> DecodedTelemetry(key, "DPF Dist Since Replace", u24(0).toDouble(), "km", hex)
            "223274" -> DecodedTelemetry(key, "DPF Regen Status", u(0).toDouble(), "%", hex)
            "223273" -> DecodedTelemetry(key, "DPF Diff Sensor", round2(u(0) / 51.0), "V", hex)
            "223047" -> DecodedTelemetry(key, "DPF Interrupt Counter", u16(0).toDouble(), "", hex)
            "22303B" -> DecodedTelemetry(key, "EGT #1 (Pre-DPF)", round1(u16(0) * 0.1 - 40.0), "°C", hex)
            "223035" -> DecodedTelemetry(key, "Engine Oil Temp", u(0).toDouble(), "°C", hex)
            "22308A" -> DecodedTelemetry(key, "Fuel Rail Cmd", round2(u16(0) * 0.01), "MPa", hex)
            "22323E" -> DecodedTelemetry(key, "Fuel Reg Current", u16(0).toDouble(), "mA", hex)
            "22323D" -> DecodedTelemetry(key, "Fuel Reg Duty", round1(u(0) * 100.0 / 255.0), "%", hex)
            "221470" -> DecodedTelemetry(key, "Turbo VGT Actual", round1(u(0) * 100.0 / 255.0), "%", hex)
            "22320C" -> DecodedTelemetry(key, "Turbo VGT Desired", round1(u(0) * 100.0 / 255.0), "%", hex)
            "2232B2" -> DecodedTelemetry(key, "Inj 1 Corr", round2(s8(0) * 0.1), "mm³", hex)
            "2232B3" -> DecodedTelemetry(key, "Inj 2 Corr", round2(s8(0) * 0.1), "mm³", hex)
            "2232B4" -> DecodedTelemetry(key, "Inj 3 Corr", round2(s8(0) * 0.1), "mm³", hex)
            "2232B5" -> DecodedTelemetry(key, "Inj 4 Corr", round2(s8(0) * 0.1), "mm³", hex)
            "017A" -> if (b.size >= 3) {
                DecodedTelemetry(key, "DPF Diff Pressure (M01)", round2(((u(1) shl 8) or u(2)) * 0.1), "kPa", hex)
            } else null
            "017C" -> if (b.size >= 3) {
                DecodedTelemetry(key, "DPF Temp B1S1 (M01)", round1(((u(1) shl 8) or u(2)) * 0.1 - 40.0), "°C", hex)
            } else null
            else -> null
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val evenLen = hex.length - (hex.length % 2)
        val out = ByteArray(evenLen / 2)
        var idx = 0
        var i = 0
        while (i < evenLen) {
            out[idx++] = hex.substring(i, i + 2).toInt(16).toByte()
            i += 2
        }
        return out
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
