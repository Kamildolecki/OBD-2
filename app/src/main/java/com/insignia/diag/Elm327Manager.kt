package com.insignia.diag

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class ElmInterfaceMetrics(
    val isConnected: Boolean = false,
    val deviceName: String? = null,
    val currentRttMs: Long? = null,
    val avgRttMs: Long? = null,
    val maxRttMs: Long? = null,
    val okCount: Int = 0,
    val errorCount: Int = 0,
    val timeoutCount: Int = 0,
    val disconnectCount: Int = 0,
    val sessionStartElapsedMs: Long? = null,
    val voltageV: Double? = null,
    val firmwareInfo: String? = null,
    val protocolInfo: String? = null
) {
    val totalSamples: Int
        get() = okCount + errorCount

    val stabilityPercent: Double?
        get() = if (totalSamples > 0) {
            (okCount.toDouble() / totalSamples.toDouble()) * 100.0
        } else {
            null
        }
}

class Elm327Manager(private val bluetoothAdapter: BluetoothAdapter?) {

    companion object {
        // Standardowy UUID dla Bluetooth Serial Port Profile (SPP / ELM327)
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val RTT_WINDOW_SIZE = 60
    }

    private val ioMutex = Mutex()
    private val rttSamples = ArrayDeque<Long>(RTT_WINDOW_SIZE)

    private val _metricsFlow = MutableStateFlow(ElmInterfaceMetrics())
    val metricsFlow: StateFlow<ElmInterfaceMetrics> = _metricsFlow.asStateFlow()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    fun isConnected(): Boolean = socket?.isConnected == true

    fun currentMetrics(): ElmInterfaceMetrics = _metricsFlow.value

    fun resetCounters() {
        synchronized(rttSamples) {
            rttSamples.clear()
        }
        _metricsFlow.update { state ->
            state.copy(
                currentRttMs = null,
                avgRttMs = null,
                maxRttMs = null,
                okCount = 0,
                errorCount = 0,
                timeoutCount = 0,
                disconnectCount = 0,
                sessionStartElapsedMs = if (isConnected()) SystemClock.elapsedRealtime() else null
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun findVLinkDevice(): BluetoothDevice? {
        val bonded = bluetoothAdapter?.bondedDevices ?: return null
        return bonded.firstOrNull { device ->
            val name = device.name.orEmpty()
            name.contains("V-LINK", ignoreCase = true) ||
                name.contains("VLINK", ignoreCase = true) ||
                name.contains("OBD", ignoreCase = true) ||
                name.contains("ELM", ignoreCase = true)
        } ?: bonded.firstOrNull()
    }

    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice): Result<String> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            closeSocketInternal(countAsUnexpectedDisconnect = false)
            try {
                bluetoothAdapter?.cancelDiscovery()
                val tmpSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                tmpSocket.connect()
                socket = tmpSocket
                inputStream = tmpSocket.inputStream
                outputStream = tmpSocket.outputStream
                // Wyczyść ewentualny śmieć powitalny tuż po zestawieniu SPP
                drainStaleBytes(tmpSocket.inputStream, settleMs = 120L)
                val label = device.name ?: device.address
                _metricsFlow.update {
                    it.copy(
                        isConnected = true,
                        deviceName = label,
                        sessionStartElapsedMs = SystemClock.elapsedRealtime()
                    )
                }
                Result.success("Połączono z $label")
            } catch (e: Exception) {
                closeSocketInternal(countAsUnexpectedDisconnect = false)
                Result.failure(e)
            }
        }
    }

    suspend fun sendCommand(command: String, timeoutMs: Long = 2500L): Result<String> =
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                val activeSocket = socket
                val out = outputStream
                val inp = inputStream

                if (activeSocket?.isConnected != true || out == null || inp == null) {
                    return@withLock Result.failure(
                        IllegalStateException("Brak aktywnego połączenia z V-LINK")
                    )
                }

                val normalizedCmd = command.trim().uppercase()
                if (normalizedCmd.isEmpty()) {
                    return@withLock Result.failure(IllegalArgumentException("Pusta komenda OBD"))
                }

                val t0 = SystemClock.elapsedRealtime()
                try {
                    // 1. Opróżnij zaległe bajty przed wysłaniem nowej komendy
                    drainStaleBytes(inp, settleMs = 0L)

                    // 2. Wyślij komendę z CR
                    val payload = (normalizedCmd + "\r").toByteArray(Charsets.US_ASCII)
                    out.write(payload)
                    out.flush()

                    // 3. Czytaj aż do znaku zachęty '>' lub upływu limitu czasu
                    val sb = StringBuilder()
                    val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(100L)
                    val buffer = ByteArray(256)
                    var promptReached = false

                    while (System.currentTimeMillis() < deadline) {
                        val available = inp.available()
                        if (available > 0) {
                            val toRead = minOf(available, buffer.size)
                            val read = inp.read(buffer, 0, toRead)
                            if (read == -1) {
                                closeSocketInternal(countAsUnexpectedDisconnect = true)
                                recordFailureSample(isTimeout = false)
                                return@withLock Result.failure(
                                    IOException("Zakończono strumień Bluetooth (EOF)")
                                )
                            }
                            if (read > 0) {
                                val chunk = String(buffer, 0, read, Charsets.US_ASCII)
                                val promptIdx = chunk.indexOf('>')
                                if (promptIdx >= 0) {
                                    sb.append(chunk.substring(0, promptIdx))
                                    promptReached = true
                                    // Krótkie opróżnienie ewentualnego ogona tuż po '>' bez zbędnego delay
                                    drainAvailableNow(inp)
                                    break
                                } else {
                                    sb.append(chunk)
                                }
                            }
                        } else {
                            delay(10L)
                        }
                    }

                    // Po resecie ELM327 (AT Z) lub braku '>' daj chwilę na domknięcie strumienia
                    if (normalizedCmd == "AT Z" || normalizedCmd == "ATZ") {
                        drainStaleBytes(inp, settleMs = 180L)
                    } else if (!promptReached) {
                        drainStaleBytes(inp, settleMs = 120L)
                    }

                    val cleaned = sanitizeResponse(sb.toString(), normalizedCmd)
                    val rttMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)

                    if (cleaned.contains("STOPPED", ignoreCase = true)) {
                        drainStaleBytes(inp, settleMs = 100L)
                    }

                    if (!promptReached && cleaned.isEmpty()) {
                        recordFailureSample(isTimeout = true)
                        return@withLock Result.failure(
                            IOException("Timeout oczekiwania na odpowiedź ELM327 dla '$normalizedCmd'")
                        )
                    }

                    val finalResp = if (cleaned.isEmpty()) "(brak odpowiedzi)" else cleaned
                    recordSuccessSample(normalizedCmd, finalResp, rttMs)
                    Result.success(finalResp)
                } catch (e: IOException) {
                    closeSocketInternal(countAsUnexpectedDisconnect = true)
                    recordFailureSample(isTimeout = false)
                    Result.failure(e)
                } catch (e: Exception) {
                    runCatching { drainStaleBytes(inp, settleMs = 100L) }
                    recordFailureSample(isTimeout = false)
                    Result.failure(e)
                }
            }
        }

    private fun recordSuccessSample(cmd: String, response: String, rttMs: Long) {
        val avgRtt: Long
        synchronized(rttSamples) {
            if (rttSamples.size >= RTT_WINDOW_SIZE) {
                rttSamples.removeFirst()
            }
            rttSamples.addLast(rttMs)
            avgRtt = rttSamples.average().toLong()
        }

        val isErrPayload = response.contains("ERROR", ignoreCase = true) ||
            response.contains("UNABLE TO CONNECT", ignoreCase = true) ||
            response.contains("STOPPED", ignoreCase = true)

        val parsedVoltage = if (cmd == "AT RV" || cmd == "ATRV") {
            Regex("(\\d{1,2}[.,]\\d{1,2})").find(response)?.value?.replace(',', '.')?.toDoubleOrNull()
        } else {
            null
        }

        val parsedFirmware = if (cmd == "AT I" || cmd == "ATI") {
            response.lines().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val parsedProtocol = if (cmd == "AT DP" || cmd == "ATDP") {
            response.lines().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        _metricsFlow.update { prev ->
            prev.copy(
                currentRttMs = rttMs,
                avgRttMs = avgRtt,
                maxRttMs = maxOf(prev.maxRttMs ?: rttMs, rttMs),
                okCount = if (isErrPayload) prev.okCount else prev.okCount + 1,
                errorCount = if (isErrPayload) prev.errorCount + 1 else prev.errorCount,
                voltageV = parsedVoltage ?: prev.voltageV,
                firmwareInfo = parsedFirmware ?: prev.firmwareInfo,
                protocolInfo = parsedProtocol ?: prev.protocolInfo
            )
        }
    }

    private fun recordFailureSample(isTimeout: Boolean) {
        _metricsFlow.update { prev ->
            prev.copy(
                errorCount = prev.errorCount + 1,
                timeoutCount = if (isTimeout) prev.timeoutCount + 1 else prev.timeoutCount
            )
        }
    }

    private fun sanitizeResponse(raw: String, sentCommand: String): String {
        val compactCmd = sentCommand.replace(" ", "")
        return raw
            .replace("\u0000", "")
            .replace(">", "")
            .replace("\r", "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                // Usuń ewentualne echo komendy na początku linii
                var l = line
                if (l.equals(sentCommand, ignoreCase = true) || l.equals(compactCmd, ignoreCase = true)) {
                    ""
                } else {
                    if (l.startsWith(sentCommand, ignoreCase = true)) {
                        l = l.substring(sentCommand.length).trim()
                    } else if (l.startsWith(compactCmd, ignoreCase = true)) {
                        l = l.substring(compactCmd.length).trim()
                    }
                    l
                }
            }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                closeSocketInternal(countAsUnexpectedDisconnect = false)
            }
        }
    }

    private suspend fun drainStaleBytes(inp: InputStream, settleMs: Long) {
        if (settleMs > 0L) {
            val endAt = System.currentTimeMillis() + settleMs
            while (System.currentTimeMillis() < endAt) {
                drainAvailableNow(inp)
                delay(15L)
            }
        }
        drainAvailableNow(inp)
    }

    private fun drainAvailableNow(inp: InputStream) {
        val scratch = ByteArray(256)
        var maxReads = 32
        while (maxReads-- > 0) {
            val available = try {
                inp.available()
            } catch (_: Exception) {
                0
            }
            if (available <= 0) break
            val read = try {
                inp.read(scratch, 0, minOf(available, scratch.size))
            } catch (_: Exception) {
                -1
            }
            if (read <= 0) break
        }
    }

    private fun closeSocketInternal(countAsUnexpectedDisconnect: Boolean) {
        try {
            inputStream?.close()
        } catch (_: Exception) {
        }
        try {
            outputStream?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        inputStream = null
        outputStream = null
        socket = null
        _metricsFlow.update { prev ->
            prev.copy(
                isConnected = false,
                sessionStartElapsedMs = null,
                disconnectCount = if (countAsUnexpectedDisconnect) prev.disconnectCount + 1 else prev.disconnectCount
            )
        }
    }
}
