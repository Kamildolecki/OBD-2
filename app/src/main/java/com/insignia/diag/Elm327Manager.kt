package com.insignia.diag

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class Elm327Manager(private val bluetoothAdapter: BluetoothAdapter?) {

    companion object {
        // Standardowy UUID dla Bluetooth Serial Port Profile (SPP / ELM327)
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val ioMutex = Mutex()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    fun isConnected(): Boolean = socket?.isConnected == true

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
            closeSocketInternal()
            try {
                bluetoothAdapter?.cancelDiscovery()
                val tmpSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                tmpSocket.connect()
                socket = tmpSocket
                inputStream = tmpSocket.inputStream
                outputStream = tmpSocket.outputStream
                // Wyczyść ewentualny śmieć powitalny tuż po zestawieniu SPP
                drainStaleBytes(tmpSocket.inputStream, settleMs = 120L)
                Result.success("Połączono z ${device.name ?: device.address}")
            } catch (e: Exception) {
                closeSocketInternal()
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
                                closeSocketInternal()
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
                    if (normalizedCmd == "AT Z") {
                        drainStaleBytes(inp, settleMs = 180L)
                    } else if (!promptReached) {
                        drainStaleBytes(inp, settleMs = 120L)
                    }

                    val cleaned = sanitizeResponse(sb.toString(), normalizedCmd)

                    if (cleaned.contains("STOPPED", ignoreCase = true)) {
                        drainStaleBytes(inp, settleMs = 100L)
                    }

                    if (!promptReached && cleaned.isEmpty()) {
                        return@withLock Result.failure(
                            IOException("Timeout oczekiwania na odpowiedź ELM327 dla '$normalizedCmd'")
                        )
                    }

                    Result.success(if (cleaned.isEmpty()) "(brak odpowiedzi)" else cleaned)
                } catch (e: IOException) {
                    closeSocketInternal()
                    Result.failure(e)
                } catch (e: Exception) {
                    runCatching { drainStaleBytes(inp, settleMs = 100L) }
                    Result.failure(e)
                }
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
                closeSocketInternal()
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

    private fun closeSocketInternal() {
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
    }
}
