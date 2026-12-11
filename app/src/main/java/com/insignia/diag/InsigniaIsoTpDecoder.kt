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

    fun extractPayloads(rawResponse: String): Map<String, List<ByteArray>> {
        val lines = rawResponse
            .replace("\r", "\n")
            .lines()
            .map { it.trim().replace(nonHex, "").uppercase() }
            .filter { it.length >= 4 }

        val out = linkedMapOf<String, MutableList<ByteArray>>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val bodyHex = stripOptionalCanHeader(line)

            if (bodyHex.length >= 4) {
                val pciType = bodyHex[0].digitToIntOrNull(16) ?: -1
                when (pciType) {
                    0x0 -> {
                        val len = bodyHex[1].digitToIntOrNull(16) ?: 0
                        val dataHex = bodyHex.substring(2).take((len * 2).coerceAtMost(bodyHex.length - 2))
                        appendDecodedServicePayload(out, dataHex)
                    }
                    0x1 -> {
                        val totalLen = bodyHex.substring(1, 3).toIntOrNull(16) ?: 0
                        val sb = StringBuilder(bodyHex.substring(3))
                        var j = i + 1
                        while (j < lines.size) {
                            val nextBody = stripOptionalCanHeader(lines[j])
                            if (nextBody.length >= 2 && nextBody[0].uppercaseChar() == '2') {
                                sb.append(nextBody.substring(2))
                                j++
                            } else {
                                break
                            }
                        }
                        val fullHex = sb.toString()
                        val boundedHex = if (totalLen > 0) {
                            fullHex.take((totalLen * 2).coerceAtMost(fullHex.length))
                        } else {
                            fullHex
                        }
                        appendDecodedServicePayload(out, boundedHex)
                        i = j - 1
                    }
                }
            }
            i++
        }
        return out
    }

    private fun stripOptionalCanHeader(hexLine: String): String {
        if (hexLine.length >= 5) {
            val prefix3 = hexLine.substring(0, 3)
            val nextByte = hexLine.substring(3, 5).toIntOrNull(16)
            if (nextByte != null && (prefix3.startsWith("7E") || prefix3.startsWith("64") || prefix3.startsWith("76"))) {
                return hexLine.substring(3)
            }
        }
        return hexLine
    }

    private fun appendDecodedServicePayload(
        out: MutableMap<String, MutableList<ByteArray>>,
        serviceHex: String
    ) {
        if (serviceHex.length < 4) return
        val service = serviceHex.substring(0, 2)
        if (service == "62" && serviceHex.length >= 6) {
            val did = "22" + serviceHex.substring(2, 6)
            out.getOrPut(did) { mutableListOf() }.add(hexToBytes(serviceHex.substring(6)))
        } else if (service == "41" && serviceHex.length >= 4) {
            val pid = "01" + serviceHex.substring(2, 4)
            out.getOrPut(pid) { mutableListOf() }.add(hexToBytes(serviceHex.substring(4)))
        }
    }

    fun decodeSample(key: String, b: ByteArray): DecodedTelemetry? {
        if (b.isEmpty()) return null
        val hex = b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
        val u = { idx: Int -> if (idx < b.size) (b[idx].toInt() and 0xFF) else 0 }
        val s8 = { idx: Int -> if (idx < b.size) b[idx].toInt() else 0 }
        val u16 = { idx: Int -> ((u(idx) shl 8) or u(idx + 1)) }
        val u24 = { idx: Int -> ((u(idx) shl 16) or (u(idx + 1) shl 8) or u(idx + 2)) }

        return when (key.uppercase()) {
            "223275" -> DecodedTelemetry(key, "DPF Soot Filling", u(0).coerceIn(0, 100).toDouble(), "%", hex)
            "223277" -> DecodedTelemetry(key, "DPF Dist Since Regen", u24(0).toDouble(), "km", hex)
            "223276" -> DecodedTelemetry(key, "DPF Dist Since Replace", u24(0).toDouble(), "km", hex)
            "223274" -> DecodedTelemetry(key, "DPF Regen Status", u(0).coerceIn(0, 100).toDouble(), "%", hex)
            "223273" -> DecodedTelemetry(key, "DPF Diff Sensor", round2(u(0) / 51.0), "V", hex)
            "223047" -> DecodedTelemetry(key, "DPF Interrupt Counter", u16(0).toDouble(), "", hex)
            "22303B" -> {
                val raw16 = u16(0)
                val tempC = when {
                    raw16 > 1500 -> raw16 * 0.1 - 40.0
                    raw16 > 950 -> raw16 * 0.1
                    else -> raw16.toDouble()
                }
                DecodedTelemetry(key, "EGT #1 (Pre-DPF)", round1(tempC), "°C", hex)
            }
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
            "017A" -> {
                val (hiIdx, loIdx) = when {
                    b.size >= 4 && u(0) == 0x01 -> 1 to 2
                    b.size >= 3 -> 1 to 2
                    else -> return null
                }
                val signedVal = (((u(hiIdx).toByte().toInt()) shl 8) or u(loIdx))
                DecodedTelemetry(key, "DPF Diff Pressure (M01)", round2(signedVal * 0.01), "kPa", hex)
            }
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
