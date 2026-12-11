package com.insignia.diag

import java.util.Locale

internal object ObdParsers {

    private val NON_HEX_TOKENS = setOf(
        "NO", "DATA", "STOPPED", "SEARCHING", "ERROR", "BUS", "INIT",
        "UNABLE", "TO", "CONNECT", "BUFFER", "FULL", "CAN", "RX", "TX"
    )

    private fun normalizeCommandHex(command: String): String {
        return command.replace(Regex("[^0-9A-Fa-f]"), "").uppercase(Locale.US)
    }

    fun parseSootFromResponse(command: String, raw: String): Int? {
        val cmd = normalizeCommandHex(command)
        if (cmd == "017C") {
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = 0x7C, minDataBytes = 2)
                ?: return null
            val value = ((bytes[0] and 0xFF) * 256 + (bytes[1] and 0xFF)) / 10
            return value.coerceIn(0, 100)
        }
        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val value = if (data.size >= 2 && data[0] in 0..3) {
            (((data[0] and 0xFF) * 256) + (data[1] and 0xFF)) / 10
        } else {
            data[0] and 0xFF
        }
        return if (value in 0..120) value.coerceIn(0, 100) else null
    }

    fun parseRegenStatusFromResponse(command: String, raw: String): Int? {
        val cmd = normalizeCommandHex(command)
        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null
        return data[0] and 0xFF
    }

    fun parseRegenDistanceFromResponse(command: String, raw: String): Int? {
        val cmd = normalizeCommandHex(command)
        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 2)
            ?: return null
        val dist = if (data.size >= 3) {
            ((data[0] and 0xFF) shl 16) or ((data[1] and 0xFF) shl 8) or (data[2] and 0xFF)
        } else {
            ((data[0] and 0xFF) shl 8) or (data[1] and 0xFF)
        }
        return if (dist in 0..50_000) dist else null
    }

    fun parseEgtFromResponse(command: String, raw: String): Int? {
        val cmd = normalizeCommandHex(command)
        if (cmd == "0178" || cmd == "0179") {
            val pid = cmd.substring(2, 4).toIntOrNull(16) ?: return null
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = pid, minDataBytes = 3)
                ?: return null
            val tempC = ((((bytes[1] and 0xFF) shl 8) or (bytes[2] and 0xFF)) / 10) - 40
            return if (tempC in -40..1000) tempC else null
        }

        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val tempC = if (data.size >= 2) {
            val raw16 = ((data[0] and 0xFF) shl 8) or (data[1] and 0xFF)
            when {
                raw16 > 1500 -> ((raw16 * 0.1) - 40.0).toInt()
                raw16 > 950 -> (raw16 * 0.1).toInt()
                else -> raw16
            }
        } else {
            ((data[0] and 0xFF) * 5) - 40
        }
        return if (tempC in -40..1000) tempC else null
    }

    fun parseDiffPressureFromResponse(command: String, raw: String): Int? {
        val cmd = normalizeCommandHex(command)
        if (cmd == "017A") {
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = 0x7A, minDataBytes = 2)
                ?: return null
            val hi = bytes[0].toByte().toInt()
            val lo = bytes[1] and 0xFF
            val signedRaw = (hi shl 8) or lo
            val kpa = (signedRaw * 0.1).toInt()
            return if (kpa in -5..250) kpa.coerceAtLeast(0) else null
        }

        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val kpa = if (data.size >= 2) {
            val v = ((data[0] and 0xFF) shl 8) or (data[1] and 0xFF)
            if (v > 250) v / 10 else v
        } else {
            data[0] and 0xFF
        }
        return if (kpa in 0..250) kpa else null
    }

    fun parseOilLifeFromResponse(command: String, raw: String): Pair<Int, Int>? {
        val cmd = normalizeCommandHex(command)
        if (cmd.length < 6) return null
        val didHigh = cmd.substring(2, 4).toIntOrNull(16) ?: return null
        val didLow = cmd.substring(4, 6).toIntOrNull(16) ?: return null
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val rawVal = data[0] and 0xFF
        if (rawVal !in 0..100) return null

        val remainingPercent = rawVal.coerceIn(0, 100)
        val usedPercent = (100 - remainingPercent).coerceIn(0, 100)
        return remainingPercent to usedPercent
    }

    fun parseStandardDtcCodes(raw: String): List<String> {
        val parsed = ObdFrameParser.parseReply(raw, expectedHeader = null)
        if (parsed.isNegativeResponse) return emptyList()
        val payload = if (parsed.payloadBytes.isNotEmpty()) parsed.payloadBytes else extractHexBytes(raw)
        if (payload.isEmpty()) return emptyList()

        val found = linkedSetOf<String>()
        var idx = 0
        while (idx < payload.size) {
            val svc = payload[idx]
            if (svc == 0x43 || svc == 0x47 || svc == 0x4A) {
                idx += 1
                val rem = payload.subList(idx, payload.size)
                if (rem.isEmpty()) break
                // W standardowym ISO 15031-5 po 43/47/4A pierwszy bajt bywa liczbą DTC lub od razu bajtem kodu
                val dtcSlice = if (rem.size % 2 == 1 && rem[0] in 0..16 && (rem.size - 1) >= rem[0] * 2) {
                    rem.drop(1)
                } else {
                    rem
                }
                var i = 0
                while (i + 1 < dtcSlice.size) {
                    val b1 = dtcSlice[i] and 0xFF
                    val b2 = dtcSlice[i + 1] and 0xFF
                    i += 2
                    if (b1 == 0 && b2 == 0) continue
                    val sysChar = when ((b1 and 0xC0) shr 6) {
                        0 -> 'P'
                        1 -> 'C'
                        2 -> 'B'
                        else -> 'U'
                    }
                    val d1 = (b1 and 0x30) shr 4
                    val d2 = b1 and 0x0F
                    val d3 = (b2 and 0xF0) shr 4
                    val d4 = b2 and 0x0F
                    val code = "$sysChar$d1$d2$d3$d4"
                    if (code.matches(Regex("[PCBU][0-9A-F]{4}"))) {
                        found.add(code)
                    }
                }
                break
            }
            idx += 1
        }
        return found.toList()
    }

    fun parsePidBytes(
        raw: String,
        expectedService: Int,
        expectedPid: Int,
        minDataBytes: Int
    ): List<Int>? {
        val parsed = ObdFrameParser.parseReply(raw, expectedHeader = null)
        val bytes = if (!parsed.isNegativeResponse && parsed.payloadBytes.isNotEmpty()) {
            parsed.payloadBytes
        } else {
            extractHexBytes(raw)
        }
        for (i in 0..bytes.size - (2 + minDataBytes)) {
            if (bytes[i] == expectedService && bytes[i + 1] == expectedPid) {
                return bytes.subList(i + 2, bytes.size)
            }
        }
        return null
    }

    fun parseDidBytes(
        raw: String,
        expectedDidHigh: Int,
        expectedDidLow: Int,
        minDataBytes: Int
    ): List<Int>? {
        val parsed = ObdFrameParser.parseReply(raw, expectedHeader = null)
        val bytes = if (!parsed.isNegativeResponse && parsed.payloadBytes.isNotEmpty()) {
            parsed.payloadBytes
        } else {
            extractHexBytes(raw)
        }
        for (i in 0..bytes.size - (3 + minDataBytes)) {
            if (bytes[i] == 0x62 &&
                bytes[i + 1] == expectedDidHigh &&
                bytes[i + 2] == expectedDidLow
            ) {
                return bytes.subList(i + 3, bytes.size)
            }
        }
        return null
    }

    fun extractHexBytes(raw: String): List<Int> {
        val out = mutableListOf<Int>()
        val lines = raw
            .replace("\u0000", " ")
            .replace(">", " ")
            .split("\r", "\n")

        for (line in lines) {
            val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            for (token in tokens) {
                val upper = token.uppercase(Locale.US)
                if (upper in NON_HEX_TOKENS) continue
                val hexOnly = upper.replace(Regex("[^0-9A-F]"), "")
                if (hexOnly.isEmpty()) continue

                if (hexOnly.length == 2) {
                    hexOnly.toIntOrNull(16)?.let { out.add(it) }
                } else if (hexOnly.length >= 4 && hexOnly.length % 2 == 0) {
                    var idx = 0
                    while (idx + 1 < hexOnly.length) {
                        hexOnly.substring(idx, idx + 2).toIntOrNull(16)?.let { out.add(it) }
                        idx += 2
                    }
                }
            }
        }
        return out
    }

    fun cleanLine(raw: String): String {
        return raw
            .replace("\u0000", " ")
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(">", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
