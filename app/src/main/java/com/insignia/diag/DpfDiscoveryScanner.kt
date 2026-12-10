package com.insignia.diag

import kotlinx.coroutines.delay

data class DpfDiscoveryHit(
    val command: String,
    val rawResponse: String
)

class DpfDiscoveryScanner(
    private val sendRawCommand: (cmd: String, waitMs: Long) -> String
) {

    fun buildCandidateBatches(): List<String> {
        val ids = buildList {
            // Sąsiedztwo DPF: 223273..223277 (sadza %, dystans, licznik wypaleń)
            for (v in 0x3260..0x329F) add("%04X".format(v))
            // Sąsiedztwo EGT #1 (22303B) oraz przerwanych regeneracji (223047)
            for (v in 0x3030..0x3060) add("%04X".format(v))
            // Obszar emisji / czujników
            for (v in 0x1140..0x1180) add("%04X".format(v))
        }.distinct()

        return ids.chunked(3).map { chunk -> "22" + chunk.joinToString("") }
    }

    suspend fun scan(
        stepDelayMs: Long = 60L,
        onProgress: ((current: Int, total: Int, hit: DpfDiscoveryHit?) -> Unit)? = null
    ): List<DpfDiscoveryHit> {
        sendRawCommand("AT SH 7E0", 250L)
        sendRawCommand("AT CRA 7E8", 250L)

        val batches = buildCandidateBatches()
        val hits = mutableListOf<DpfDiscoveryHit>()

        try {
            batches.forEachIndexed { idx, cmd ->
                val resp = sendRawCommand(cmd, 320L).trim()
                val upper = resp.uppercase()
                val valid = upper.isNotEmpty() &&
                    upper != "NO DATA" &&
                    upper != "NO_CONN" &&
                    !upper.contains("7F22") &&
                    !upper.contains("ERROR") &&
                    !upper.contains("?") &&
                    (upper.contains("62") || upper.contains("7E8"))

                val hit = if (valid) DpfDiscoveryHit(cmd, resp) else null
                if (hit != null) hits.add(hit)

                onProgress?.invoke(idx + 1, batches.size, hit)
                delay(stepDelayMs)
            }
        } finally {
            runCatching { sendRawCommand("AT AR", 200L) }
        }

        return hits
    }
}
