package com.insignia.diag

import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DiagObdQueue(
    private val sendCommand: suspend (command: String, waitMs: Long, forceFlushBefore: Boolean) -> String
) {

    enum class Priority {
        HIGH,
        MEDIUM,
        LOW
    }

    data class ObdTask(
        val id: String,
        val command: String,
        val waitMs: Long,
        val priority: Priority,
        val intervalCycles: Int,
        var lastResponse: String = "NO DATA",
        var lastPollCycle: Long = -999L,
        var lastRttMs: Long = 0L,
        var needsFlushBeforeNext: Boolean = false
    )

    private val queueMutex = Mutex()
    private val tasks = mutableListOf<ObdTask>()
    private var cycleCounter: Long = 0L

    suspend fun registerTasks(newTasks: List<ObdTask>) = queueMutex.withLock {
        tasks.clear()
        tasks.addAll(newTasks)
        cycleCounter = 0L
    }

    suspend fun responseFor(id: String): String = queueMutex.withLock {
        tasks.firstOrNull { it.id == id }?.lastResponse ?: "NO DATA"
    }

    suspend fun executeCycle(): Long = queueMutex.withLock {
        cycleCounter += 1L
        val currentCycle = cycleCounter
        var maxCycleRttMs = 0L

        val dueTasks = tasks.filter { task ->
            (currentCycle - task.lastPollCycle) >= task.intervalCycles.coerceAtLeast(1)
        }.sortedBy { task ->
            when (task.priority) {
                Priority.HIGH -> 0
                Priority.MEDIUM -> 1
                Priority.LOW -> 2
            }
        }

        for (task in dueTasks) {
            val flushBefore = task.needsFlushBeforeNext
            val t0 = SystemClock.elapsedRealtime()
            val resp = sendCommand(task.command, task.waitMs, flushBefore)
            val rtt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)

            task.lastResponse = resp
            task.lastPollCycle = currentCycle
            task.lastRttMs = rtt
            task.needsFlushBeforeNext = isUncleanOrErrorResponse(resp)

            if (rtt > maxCycleRttMs) {
                maxCycleRttMs = rtt
            }
        }

        maxCycleRttMs.coerceAtLeast(1L)
    }

    private fun isUncleanOrErrorResponse(resp: String): Boolean {
        return resp.isBlank() ||
            resp.contains("NO DATA", ignoreCase = true) ||
            resp.contains("STOPPED", ignoreCase = true) ||
            resp.contains("ERROR", ignoreCase = true) ||
            resp.contains("TIMEOUT", ignoreCase = true) ||
            resp.contains("UNABLE TO CONNECT", ignoreCase = true) ||
            resp.contains("BUS INIT", ignoreCase = true) ||
            resp.contains("brak odpowiedzi", ignoreCase = true)
    }
}
