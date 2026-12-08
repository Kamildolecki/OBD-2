package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.insignia.diag.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var elmManager: Elm327Manager
    private var selectedDevice: BluetoothDevice? = null

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions.values.all { it }
            if (granted) {
                showBluetoothDevicePicker()
            } else {
                appendLog("Brak uprawnień Bluetooth.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        elmManager = Elm327Manager(bluetoothManager?.adapter)

        binding.btnConnect.setOnClickListener {
            ensurePermissionsAndPickDevice()
        }

        binding.btnDisconnect.setOnClickListener {
            elmManager.disconnect()
            binding.tvStatus.text = "● Nie połączono"
            appendLog("Rozłączono.")
        }

        binding.cardRpm.setOnClickListener {
            fetchRpm()
        }

        binding.cardSpeed.setOnClickListener {
            fetchSpeed()
        }

        binding.cardCoolant.setOnClickListener {
            fetchCoolantTemp()
        }

        binding.cardBoost.setOnClickListener {
            fetchBoostPressure()
        }

        binding.cardVoltage.setOnClickListener {
            fetchVoltage()
        }

        binding.cardOilTemp.setOnClickListener {
            fetchOilTemp()
        }
    }

    private fun ensurePermissionsAndPickDevice() {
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
        showBluetoothDevicePicker()
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            appendLog("Włącz Bluetooth w telefonie.")
            return
        }

        val bonded = adapter.bondedDevices?.toList().orEmpty()
        if (bonded.isEmpty()) {
            appendLog("Brak sparowanych urządzeń BT. Sparuj adapter w ustawieniach telefonu.")
            return
        }

        val labels = bonded.map { dev ->
            val name = dev.name ?: "Nieznane urządzenie"
            "$name (${dev.address})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Wybierz urządzenie Bluetooth")
            .setItems(labels) { _, which ->
                val chosen = bonded[which]
                selectedDevice = chosen
                binding.tvSelectedDevice.text = "Urządzenie: ${chosen.name ?: chosen.address}"
                connectToDevice(chosen)
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        binding.tvStatus.text = "● Łączenie..."
        appendLog("Łączenie z ${device.name ?: device.address}...")

        lifecycleScope.launch {
            val result = elmManager.connect(device)
            result.onSuccess { msg ->
                binding.tvStatus.text = "● Połączono"
                appendLog(msg)
                elmManager.sendCommand("ATE0")
                elmManager.sendCommand("ATSP0")
            }.onFailure { err ->
                binding.tvStatus.text = "● Błąd połączenia"
                appendLog("Błąd: ${err.message}")
            }
        }
    }

    private fun fetchRpm() {
        queryObd("010C") { raw ->
            val bytes = extractHexBytes(raw, "41", "0C")
            if (bytes != null && bytes.size >= 2) {
                val rpm = ((bytes[0] * 256) + bytes[1]) / 4.0
                val formatted = "%.0f".format(rpm)
                binding.tvRpmValue.text = formatted
                "Obroty: $formatted RPM"
            } else {
                "010C: ${cleanLine(raw)}"
            }
        }
    }

    private fun fetchSpeed() {
        queryObd("010D") { raw ->
            val bytes = extractHexBytes(raw, "41", "0D")
            if (bytes != null && bytes.isNotEmpty()) {
                val speed = bytes[0]
                binding.tvSpeedValue.text = speed.toString()
                "Prędkość: $speed km/h"
            } else {
                "010D: ${cleanLine(raw)}"
            }
        }
    }

    private fun fetchCoolantTemp() {
        queryObd("0105") { raw ->
            val bytes = extractHexBytes(raw, "41", "05")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = bytes[0] - 40
                binding.tvCoolantValue.text = "$temp °C"
                "Płyn chłodniczy: $temp °C"
            } else {
                "0105: ${cleanLine(raw)}"
            }
        }
    }

    private fun fetchBoostPressure() {
        queryObd("010B") { raw ->
            val bytes = extractHexBytes(raw, "41", "0B")
            if (bytes != null && bytes.isNotEmpty()) {
                val mapKpa = bytes[0]
                val boostBar = (mapKpa - 101) / 100.0
                binding.tvBoostValue.text = "${"%.2f".format(boostBar)} bar"
                binding.tvMapInfo.text = "MAP: $mapKpa kPa"
                "MAP: $mapKpa kPa (${"%.2f".format(boostBar)} bar)"
            } else {
                "010B: ${cleanLine(raw)}"
            }
        }
    }

    private fun fetchVoltage() {
        queryObd("ATRV") { raw ->
            val line = cleanLine(raw)
            binding.tvVoltageValue.text = line
            "Napięcie: $line"
        }
    }

    private fun fetchOilTemp() {
        queryObd("015C") { raw ->
            val bytes = extractHexBytes(raw, "41", "5C")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = bytes[0] - 40
                binding.tvOilTempValue.text = "$temp °C"
                "Temp. oleju: $temp °C"
            } else {
                binding.tvOilTempValue.text = "Brak"
                "015C: ${cleanLine(raw)}"
            }
        }
    }

    private fun queryObd(command: String, onParsed: (String) -> String) {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się przez „Połącz BT”.")
            return
        }
        lifecycleScope.launch {
            val res = elmManager.sendCommand(command)
            res.onSuccess { raw ->
                appendLog(onParsed(raw))
            }.onFailure { err ->
                appendLog("Błąd ($command): ${err.message}")
            }
        }
    }

    private fun extractHexBytes(raw: String, modeResp: String, pid: String): List<Int>? {
        val tokens = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }

        val idx = tokens.indexOfFirst { it == modeResp }
        if (idx != -1 && idx + 1 < tokens.size && tokens[idx + 1] == pid) {
            return tokens.drop(idx + 2).mapNotNull { it.toIntOrNull(16) }
        }
        return null
    }

    private fun cleanLine(raw: String): String {
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SEARCHING", ignoreCase = true) }
            .joinToString(" | ")
    }

    private fun appendLog(message: String) {
        runOnUiThread {
            binding.tvLog.text = message
        }
    }

    override fun onDestroy() {
        elmManager.disconnect()
        super.onDestroy()
    }
}
