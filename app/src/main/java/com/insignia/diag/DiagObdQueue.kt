package com.insignia.diag

import android.os.SystemClock

class DiagObdQueue(
    private val sendCommand: (command: String, waitMs: Long) -> String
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
        var lastRttMs: Long = 0L
    )

    private val tasks = mutableListOf<ObdTask>()
    private var cycleCounter: Long = 0L

    fun registerTasks(newTasks: List<ObdTask>) {
        tasks.clear()
        tasks.addAll(newTasks)
        cycleCounter = 0L
    }

    fun responseFor(id: String): String {
        return tasks.firstOrNull { it.id == id }?.lastResponse ?: "NO DATA"
    }

    fun executeCycle(): Long {
        cycleCounter += 1L
        var maxCycleRttMs = 0L

        val dueTasks = tasks.filter { task ->
            val due = (cycleCounter - task.lastPollCycle) >= task.intervalCycles.coerceAtLeast(1)
            due
        }.sortedBy { task ->
            when (task.priority) {
                Priority.HIGH -> 0
                Priority.MEDIUM -> 1
                Priority.LOW -> 2
            }
        }

        for (task in dueTasks) {
            val t0 = SystemClock.elapsedRealtime()
            val resp = sendCommand(task.command, task.waitMs)
            val rtt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
            task.lastResponse = resp
            task.lastPollCycle = cycleCounter
            task.lastRttMs = rtt
            if (rtt > maxCycleRttMs) {
                maxCycleRttMs = rtt
            }
        }

        return maxCycleRttMs.coerceAtLeast(1L)
    }
}
