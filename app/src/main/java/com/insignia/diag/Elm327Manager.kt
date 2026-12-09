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

                try {
                    // Opróżnij wyłącznie już gotowe, zaległe bajty przed wysłaniem komendy
                    drainStaleBytes(inp)

                    val cmd = command.trim() + "\r"
                    out.write(cmd.toByteArray(Charsets.US_ASCII))
                    out.flush()

                    val sb = StringBuilder()
                    val deadline = System.currentTimeMillis() + timeoutMs
                    val buffer = ByteArray(256)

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
                                sb.append(chunk)
                                // ELM327 kończy odpowiedź znakiem zachęty '>'
                                if (chunk.contains('>')) {
                                    break
                                }
                            }
                        } else {
                            delay(20L)
                        }
                    }

                    val cleaned = sb.toString()
                        .replace(">", "")
                        .replace("\r", "\n")
                        .lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")

                    Result.success(if (cleaned.isEmpty()) "(brak odpowiedzi)" else cleaned)
                } catch (e: IOException) {
                    closeSocketInternal()
                    Result.failure(e)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }

    suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            ioMutex.withLock {
                closeSocketInternal()
            }
        }
    }

    private fun drainStaleBytes(inp: InputStream) {
        val scratch = ByteArray(128)
        var maxReads = 16
        while (maxReads-- > 0) {
            val available = inp.available()
            if (available <= 0) break
            val read = inp.read(scratch, 0, minOf(available, scratch.size))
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
