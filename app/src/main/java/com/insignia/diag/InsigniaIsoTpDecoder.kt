package com.insignia.diag

import java.util.Locale
import kotlin.math.roundToInt

data class DecodedTelemetry(
    val key: String,
    val label: String,
    val value: Double,
    val unit: String,
    val rawHex: String,
    val formattedValue: String = buildDefaultFormatted(key, label, value, unit)
) {
    companion object {
        fun buildDefaultFormatted(key: String, label: String, value: Double, unit: String): String {
            val numStr = if (value % 1.0 == 0.0) {
                value.toLong().toString()
            } else {
                String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
            }
            val unitPart = if (unit.isNotEmpty()) " $unit" else ""
            return "$label ($key): $numStr$unitPart"
        }
    }
}

object InsigniaIsoTpDecoder {

    private val nonHex = Regex("[^0-9A-Fa-f]")

    fun extractPayloads(rawResponse: String): Map<String, List<ByteArray>> {
        val lines = rawResponse
            .replace("\r", "\n")
            .lines()
            .map { it.trim().replace(nonHex, "").uppercase(Locale.US) }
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
        val normKey = key.trim().uppercase(Locale.US)
        val hex = b.joinToString(" ") { "%02X".format(Locale.US, it.toInt() and 0xFF) }
        val u = { idx: Int -> if (idx < b.size) (b[idx].toInt() and 0xFF) else 0 }
        val s8 = { idx: Int -> if (idx < b.size) b[idx].toInt() else 0 }
        val u16 = { idx: Int -> ((u(idx) shl 8) or u(idx + 1)) }
        val u24 = { idx: Int -> ((u(idx) shl 16) or (u(idx + 1) shl 8) or u(idx + 2)) }

        return when (normKey) {
            // --- Ujednolicone DID-y A20DTH (zweryfikowane na logach) ---
            "223201" -> decodeRawDid(normKey, "DPF Faza / Status 3201", b, hex)
            "223202" -> decodeRawDid(normKey, "DPF Flaga / Status 3202", b, hex)
            "223210" -> decodeRawDid(normKey, "DPF Regeneracja / Stan 3210", b, hex)
            "223220" -> decodeRawDid(normKey, "DPF / Sadza Aux 3220", b, hex)
            "221121" -> decodeRawDid(normKey, "Parametr A20DTH 1121", b, hex)
            "221130" -> decodeRawDid(normKey, "Parametr A20DTH 1130", b, hex)
            "221152" -> decodeRawDid(normKey, "Parametr A20DTH 1152", b, hex)
            "221154" -> decodeRawDid(normKey, "Parametr A20DTH 1154", b, hex)
            "221155" -> decodeRawDid(normKey, "Parametr A20DTH 1155", b, hex)

            // --- Pozostałe DID-y DPF / Silnik ---
            "223275" -> DecodedTelemetry(normKey, "DPF sadza", u(0).coerceIn(0, 100).toDouble(), "%", hex)
            "223277" -> DecodedTelemetry(normKey, "DPF km od wypalania", u24(0).toDouble(), "km", hex)
            "223276" -> DecodedTelemetry(normKey, "DPF km od wymiany", u24(0).toDouble(), "km", hex)
            "223274" -> DecodedTelemetry(normKey, "DPF status regeneracji", u(0).coerceIn(0, 100).toDouble(), "%", hex)
            "223273" -> DecodedTelemetry(normKey, "DPF czujnik różnicowy", round2(u(0) / 51.0), "V", hex)
            "223047" -> DecodedTelemetry(normKey, "DPF licznik przerwań", u16(0).toDouble(), "", hex)
            "22303B" -> {
                val raw16 = u16(0)
                val tempC = when {
                    raw16 > 1500 -> raw16 * 0.1 - 40.0
                    raw16 > 950 -> raw16 * 0.1
                    else -> raw16.toDouble()
                }
                val formatted = String.format(
                    Locale.US,
                    "EGT (22303B): %.1f °C (u16=%d, 0x%s)",
                    round1(tempC),
                    raw16,
                    hex
                )
                DecodedTelemetry(normKey, "EGT (22303B)", round1(tempC), "°C", hex, formatted)
            }
            "223035" -> DecodedTelemetry(normKey, "Temp. oleju (UDS)", u(0).toDouble(), "°C", hex)
            "22308A" -> DecodedTelemetry(normKey, "Ciśnienie szyny CR (zadane)", round2(u16(0) * 0.01), "MPa", hex)
            "22323E" -> DecodedTelemetry(normKey, "Prąd regulatora CR", u16(0).toDouble(), "mA", hex)
            "22323D" -> DecodedTelemetry(normKey, "Wypełnienie regulatora CR", round1(u(0) * 100.0 / 255.0), "%", hex)
            "221470" -> DecodedTelemetry(normKey, "Turbo VGT aktualne", round1(u(0) * 100.0 / 255.0), "%", hex)
            "22320C" -> DecodedTelemetry(normKey, "Turbo VGT zadane", round1(u(0) * 100.0 / 255.0), "%", hex)
            "2232B2" -> DecodedTelemetry(normKey, "Korekta wtrysku 1", round2(s8(0) * 0.1), "mm³", hex)
            "2232B3" -> DecodedTelemetry(normKey, "Korekta wtrysku 2", round2(s8(0) * 0.1), "mm³", hex)
            "2232B4" -> DecodedTelemetry(normKey, "Korekta wtrysku 3", round2(s8(0) * 0.1), "mm³", hex)
            "2232B5" -> DecodedTelemetry(normKey, "Korekta wtrysku 4", round2(s8(0) * 0.1), "mm³", hex)
            "017A" -> {
                val (hiIdx, loIdx) = when {
                    b.size >= 4 && u(0) == 0x01 -> 1 to 2
                    b.size >= 3 -> 1 to 2
                    else -> return null
                }
                val signedVal = (((u(hiIdx).toByte().toInt()) shl 8) or u(loIdx))
                DecodedTelemetry(normKey, "DPF ΔP (017A)", round2(signedVal * 0.01), "kPa", hex)
            }
            "017C" -> if (b.size >= 3) {
                DecodedTelemetry(normKey, "EGT B1S1 (017C)", round1(((u(1) shl 8) or u(2)) * 0.1 - 40.0), "°C", hex)
            } else null
            else -> null
        }
    }

    private fun decodeRawDid(key: String, label: String, b: ByteArray, hex: String): DecodedTelemetry {
        val numericVal = when {
            b.size >= 3 ->
                (((b[0].toInt() and 0xFF) shl 16) or ((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF)).toDouble()
            b.size == 2 ->
                (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)).toDouble()
            else ->
                (b[0].toInt() and 0xFF).toDouble()
        }
        val intVal = numericVal.toLong()
        val extraInfo = when {
            b.size >= 3 -> "u24=$intVal, 0x$hex"
            b.size == 2 -> "u16=$intVal, 0x$hex"
            else -> "0x$hex"
        }
        val formatted = "$label ($key): $intVal ($extraInfo)"
        return DecodedTelemetry(
            key = key,
            label = label,
            value = numericVal,
            unit = "",
            rawHex = hex,
            formattedValue = formatted
        )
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
