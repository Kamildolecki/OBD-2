package com.insignia.diag

internal object ObdParsers {

    fun parseSootFromResponse(command: String, raw: String): Int? {
        if (command == "017C") {
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = 0x7C, minDataBytes = 2)
                ?: return null
            val value = ((bytes[0] * 256) + bytes[1]) / 10
            return value.coerceIn(0, 100)
        }
        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val value = if (data.size >= 2 && data[0] in 0..3) {
            ((data[0] * 256) + data[1]) / 10
        } else {
            data[0]
        }
        return if (value in 0..120) value.coerceIn(0, 100) else null
    }

    fun parseRegenStatusFromResponse(command: String, raw: String): Int? {
        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null
        return data[0]
    }

    fun parseRegenDistanceFromResponse(command: String, raw: String): Int? {
        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 2)
            ?: return null
        val dist = if (data.size >= 3) {
            (data[0] * 65536) + (data[1] * 256) + data[2]
        } else {
            (data[0] * 256) + data[1]
        }
        return if (dist in 0..20_000) dist else null
    }

    fun parseEgtFromResponse(command: String, raw: String): Int? {
        if (command == "0178" || command == "0179") {
            val pid = command.substring(2, 4).toInt(16)
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = pid, minDataBytes = 3)
                ?: return null
            val tempC = (((bytes[1] * 256) + bytes[2]) / 10) - 40
            return if (tempC in -40..1000) tempC else null
        }

        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val tempC = if (data.size >= 2) {
            val raw16 = (data[0] * 256) + data[1]
            if (raw16 > 1000) (raw16 / 10) - 40 else raw16 - 40
        } else {
            (data[0] * 5) - 40
        }
        return if (tempC in -40..1000) tempC else null
    }

    fun parseDiffPressureFromResponse(command: String, raw: String): Int? {
        if (command == "017A") {
            val bytes = parsePidBytes(raw, expectedService = 0x41, expectedPid = 0x7A, minDataBytes = 3)
                ?: return null
            val rawPa = (bytes[1] * 256) + bytes[2]
            val kpa = rawPa / 100
            return if (kpa in 0..250) kpa else null
        }

        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val kpa = if (data.size >= 2) {
            val v = (data[0] * 256) + data[1]
            if (v > 250) v / 10 else v
        } else {
            data[0]
        }
        return if (kpa in 0..250) kpa else null
    }

    fun parseOilLifeFromResponse(command: String, raw: String): Pair<Int, Int>? {
        val didHigh = command.substring(2, 4).toInt(16)
        val didLow = command.substring(4, 6).toInt(16)
        val data = parseDidBytes(raw, expectedDidHigh = didHigh, expectedDidLow = didLow, minDataBytes = 1)
            ?: return null

        val rawVal = data[0]
        if (rawVal !in 0..100) return null

        val remainingPercent = rawVal.coerceIn(0, 100)
        val usedPercent = (100 - remainingPercent).coerceIn(0, 100)
        return remainingPercent to usedPercent
    }

    fun parseStandardDtcCodes(raw: String): List<String> {
        val hexBytes = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16) }

        val found = mutableListOf<String>()
        var i = 0
        while (i + 1 < hexBytes.size) {
            val b1 = hexBytes[i]
            val b2 = hexBytes[i + 1]
            if (b1 == 0x43 || b1 == 0x47) {
                i += 1
                continue
            }
            if (!(b1 == 0x00 && b2 == 0x00)) {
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
            i += 2
        }
        return found
    }

    fun parsePidBytes(
        raw: String,
        expectedService: Int,
        expectedPid: Int,
        minDataBytes: Int
    ): List<Int>? {
        val bytes = extractHexBytes(raw)
        for (i in 0 until bytes.size - (1 + minDataBytes)) {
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
        val bytes = extractHexBytes(raw)
        for (i in 0 until bytes.size - (2 + minDataBytes)) {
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
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(">", " ")
            .split(Regex("\\s+"))
            .mapNotNull { token ->
                val cleaned = token.trim()
                if (cleaned.length == 2 && cleaned.all { it.isDigit() || it.uppercaseChar() in 'A'..'F' }) {
                    cleaned.toInt(16)
                } else {
                    null
                }
            }
    }

    fun cleanLine(raw: String): String {
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(">", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
