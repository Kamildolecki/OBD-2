package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.insignia.diag.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var elmManager: Elm327Manager

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions.values.all { it }
            if (granted) {
                appendLog("Uprawnienia Bluetooth przyznane.")
                connectToVLink()
            } else {
                appendLog("Brak uprawnień Bluetooth — zezwól w ustawieniach aplikacji.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        elmManager = Elm327Manager(bluetoothManager?.adapter)

        binding.btnConnect.setOnClickListener {
            ensureBluetoothPermissionsAndConnect()
        }

        binding.btnInitElm.setOnClickListener {
            runCommand("ATZ") { raw -> "Reset/Test ELM: $raw" }
        }

        binding.btnRpm.setOnClickListener {
            runCommand("010C") { raw -> parseRpm(raw) }
        }

        binding.btnDtc.setOnClickListener {
            runCommand("03") { raw -> "Kody DTC:\n$raw" }
        }
    }

    private fun ensureBluetoothPermissionsAndConnect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val required = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
            val missing = required.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(missing.toTypedArray())
                return
            }
        }
        connectToVLink()
    }

    @SuppressLint("MissingPermission")
    private fun connectToVLink() {
        val device = elmManager.findVLinkDevice()
        if (device == null) {
            binding.tvStatus.text = "Status: brak sparowanego urządzenia"
            appendLog("Sparuj najpierw V-LINK w ustawieniach Bluetooth telefonu.")
            return
        }

        binding.tvStatus.text = "Status: łączenie z ${device.name ?: device.address}..."
        appendLog("Łączenie z ${device.name ?: device.address} (${device.address})...")

        lifecycleScope.launch {
            val result = elmManager.connect(device)
            result.onSuccess { msg ->
                binding.tvStatus.text = "Status: $msg"
                appendLog(msg)
                // Podstawowa inicjalizacja ELM327: wyłączenie echa (ATE0) i automatyczny protokół (ATSP0)
                val initE0 = elmManager.sendCommand("ATE0")
                appendLog("ATE0 -> ${initE0.getOrElse { it.message }}")
                val initSp0 = elmManager.sendCommand("ATSP0")
                appendLog("ATSP0 -> ${initSp0.getOrElse { it.message }}")
            }.onFailure { err ->
                binding.tvStatus.text = "Status: błąd połączenia"
                appendLog("Błąd połączenia: ${err.message}")
            }
        }
    }

    private fun runCommand(command: String, formatter: (String) -> String) {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z V-LINK.")
            return
        }

        appendLog("Wysyłam: $command")
        lifecycleScope.launch {
            val res = elmManager.sendCommand(command)
            res.onSuccess { raw ->
                appendLog(formatter(raw))
            }.onFailure { err ->
                appendLog("Błąd ($command): ${err.message}")
            }
        }
    }

    private fun parseRpm(raw: String): String {
        val hexTokens = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }

        val idx = hexTokens.indexOfFirst { it == "41" }
        if (idx != -1 && idx + 3 < hexTokens.size && hexTokens[idx + 1] == "0C") {
            val a = hexTokens[idx + 2].toIntOrNull(16)
            val b = hexTokens[idx + 3].toIntOrNull(16)
            if (a != null && b != null) {
                val rpm = ((a * 256) + b) / 4.0
                return "Obroty silnika: ${"%.0f".format(rpm)} RPM (raw: $raw)"
            }
        }
        return "Odpowiedź 010C: $raw"
    }

    private fun appendLog(message: String) {
        runOnUiThread {
            binding.tvLog.append("$message\n")
        }
    }

    override fun onDestroy() {
        elmManager.disconnect()
        super.onDestroy()
    }
}
