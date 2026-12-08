package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.insignia.diag.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var elmManager: Elm327Manager
    private var selectedDevice: BluetoothDevice? = null
    private var autoRefreshJob: Job? = null
    private var isDpfCheckRunning = false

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

        updateDpfProgress(0)

        binding.btnConnect.setOnClickListener {
            ensurePermissionsAndPickDevice()
        }

        binding.btnDisconnect.setOnClickListener {
            stopAutoRefresh()
            elmManager.disconnect()
            binding.tvStatus.text = "● Nie połączono"
            appendLog("Rozłączono.")
        }

        binding.cardRpm.setOnClickListener {
            fetchRpmOnce()
        }

        binding.cardSpeed.setOnClickListener {
            fetchSpeedOnce()
        }

        binding.cardCoolant.setOnClickListener {
            fetchCoolantTempOnce()
        }

        binding.cardBoost.setOnClickListener {
            fetchBoostPressureOnce()
        }

        binding.cardVoltage.setOnClickListener {
            fetchVoltageOnce()
        }

        binding.cardOilTemp.setOnClickListener {
            fetchOilTempOnce()
        }

        binding.cardDpfSoot.setOnClickListener {
            checkDpfOnce()
        }

        binding.cardDpfTemp.setOnClickListener {
            checkDpfOnce()
        }

        binding.cardDpfDiff.setOnClickListener {
            checkDpfOnce()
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
        stopAutoRefresh()
        binding.tvStatus.text = "● Łączenie..."
        appendLog("Łączenie z ${device.name ?: device.address}...")

        lifecycleScope.launch {
            val result = elmManager.connect(device)
            result.onSuccess { msg ->
                binding.tvStatus.text = "● Połączono (auto)"
                appendLog(msg)
                elmManager.sendCommand("ATE0")
                elmManager.sendCommand("ATSP0")
                startAutoRefresh()
            }.onFailure { err ->
                binding.tvStatus.text = "● Błąd połączenia"
                appendLog("Błąd: ${err.message}")
            }
        }
    }

    private fun startAutoRefresh() {
        stopAutoRefresh()
        autoRefreshJob = lifecycleScope.launch {
            while (isActive && elmManager.isConnected()) {
                if (!isDpfCheckRunning) {
                    refreshAllOnce()
                }
                delay(1200L)
            }
        }
    }

    private fun stopAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private suspend fun refreshAllOnce() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        fetchRpmNow()
        fetchSpeedNow()
        fetchCoolantTempNow()
        fetchBoostPressureNow()
        fetchVoltageNow()
        fetchOilTempNow()
    }

    private fun fetchRpmOnce() {
        lifecycleScope.launch { fetchRpmNow() }
    }

    private fun fetchSpeedOnce() {
        lifecycleScope.launch { fetchSpeedNow() }
    }

    private fun fetchCoolantTempOnce() {
        lifecycleScope.launch { fetchCoolantTempNow() }
    }

    private fun fetchBoostPressureOnce() {
        lifecycleScope.launch { fetchBoostPressureNow() }
    }

    private fun fetchVoltageOnce() {
        lifecycleScope.launch { fetchVoltageNow() }
    }

    private fun fetchOilTempOnce() {
        lifecycleScope.launch { fetchOilTempNow() }
    }

    private fun checkDpfOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się przez „Połącz BT”.")
            return
        }
        if (isDpfCheckRunning) return

        lifecycleScope.launch {
            isDpfCheckRunning = true
            try {
                binding.tvDpfStatusHint.text = "Skanowanie DPF (ECU 7E0)..."
                appendLog("DPF: pauza auto i skan PID...")

                elmManager.sendCommand("ATSH 7E0")
                elmManager.sendCommand("ATCRA 7E8")
                delay(150L)

                val candidatePids = listOf(
                    "223275",
                    "223274",
                    "223270",
                    "223271",
                    "223272",
                    "223273",
                    "223276",
                    "223277",
                    "223278",
                    "223279",
                    "22327A",
                    "221141",
                    "221142",
                    "221143",
                    "221144",
                    "22114F",
                    "22324B",
                    "22324C",
                    "22336A",
                    "2220F2"
                )

                val positiveHits = mutableListOf<String>()
                var sootPercent: Int? = null
                var statusByte: Int? = null

                for (pid in candidatePids) {
                    val res = elmManager.sendCommand(pid)
                    res.onSuccess { raw ->
                        val line = cleanLine(raw)
                        val bytes = parseDidPayload(raw, pid)
                        if (bytes != null && bytes.isNotEmpty()) {
                            val hexPayload = bytes.joinToString(" ") { b ->
                                "%02X".format(b)
                            }
                            positiveHits.add("$pid=[$hexPayload]")

                            when (pid.uppercase()) {
                                "223275" -> sootPercent = bytes[0].coerceIn(0, 100)
                                "223274" -> statusByte = bytes[0]
                            }
                        } else if (line.contains("62")) {
                            positiveHits.add("$pid=$line")
                        }
                    }.onFailure { err ->
                        appendLog("DPF $pid err: ${err.message}")
                    }
                    delay(110L)
                }

                // Przywrócenie standardowego nagłówka rozgłoszeniowego i filtru
                elmManager.sendCommand("ATSH 7DF")
                elmManager.sendCommand("ATCR0")

                if (sootPercent != null) {
                    val pct = sootPercent!!
                    binding.tvDpfSootValue.text = "$pct %"
                    updateDpfProgress(pct)
                } else {
                    binding.tvDpfSootValue.text = "Brak"
                    updateDpfProgress(0)
                }

                val hitsText = if (positiveHits.isEmpty()) {
                    "Brak odpowiedzi 62"
                } else {
                    positiveHits.joinToString(" | ")
                }
                val statusInfo = statusByte?.let { " | 223274=0x${"%02X".format(it)}" } ?: ""

                binding.tvDpfStatusHint.text = "$hitsText$statusInfo"
                appendLog("DPF OK: $hitsText$statusInfo")
            } finally {
                isDpfCheckRunning = false
            }
        }
    }

    /**
     * Dla komendy w formacie "22XXYY" szuka odpowiedzi "62 XX YY <dane...>"
     * i zwraca listę bajtów danych po identyfikatorze DID.
     */
    private fun parseDidPayload(raw: String, pid: String): List<Int>? {
        val cleanPid = pid.trim().uppercase()
        if (cleanPid.length != 6 || !cleanPid.startsWith("22")) return null

        val didHigh = cleanPid.substring(2, 4)
        val didLow = cleanPid.substring(4, 6)

        val tokens = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }

        for (i in 0 until tokens.size - 2) {
            if (tokens[i] == "62" && tokens[i + 1] == didHigh && tokens[i + 2] == didLow) {
                return tokens.drop(i + 3).mapNotNull { it.toIntOrNull(16) }
            }
        }
        return null
    }

    private fun updateDpfProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        binding.dpfProgressBar.max = 100
        binding.dpfProgressBar.progress = clamped

        val color = when {
            clamped >= 90 -> Color.parseColor("#DC2626")
            clamped >= 70 -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#16A34A")
        }
        binding.dpfProgressBar.progressDrawable?.mutate()?.setColorFilter(
            color,
            PorterDuff.Mode.SRC_IN
        )
    }

    private suspend fun fetchRpmNow() {
        queryObd("010C") { raw ->
            val bytes = extractHexBytes(raw, "41", "0C")
            if (bytes != null && bytes.size >= 2) {
                val rpm = ((bytes[0] * 256) + bytes[1]) / 4.0
                val formatted = "%.0f".format(rpm)
                binding.tvRpmValue.text = formatted
                "Auto • Obroty: $formatted RPM"
            } else {
                "010C: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchSpeedNow() {
        queryObd("010D") { raw ->
            val bytes = extractHexBytes(raw, "41", "0D")
            if (bytes != null && bytes.isNotEmpty()) {
                val speed = bytes[0]
                binding.tvSpeedValue.text = speed.toString()
                "Auto • Prędkość: $speed km/h"
            } else {
                "010D: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchCoolantTempNow() {
        queryObd("0105") { raw ->
            val bytes = extractHexBytes(raw, "41", "05")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = bytes[0] - 40
                binding.tvCoolantValue.text = "$temp °C"
                "Auto • Płyn chłodniczy: $temp °C"
            } else {
                "0105: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchBoostPressureNow() {
        queryObd("010B") { raw ->
            val bytes = extractHexBytes(raw, "41", "0B")
            if (bytes != null && bytes.isNotEmpty()) {
                val mapKpa = bytes[0]
                val boostBar = (mapKpa - 101) / 100.0
                binding.tvBoostValue.text = "${"%.2f".format(boostBar)} bar"
                binding.tvMapInfo.text = "MAP: $mapKpa kPa"
                "Auto • MAP: $mapKpa kPa (${"%.2f".format(boostBar)} bar)"
            } else {
                "010B: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchVoltageNow() {
        queryObd("ATRV") { raw ->
            val line = cleanLine(raw)
            binding.tvVoltageValue.text = line
            "Auto • Napięcie: $line"
        }
    }

    private suspend fun fetchOilTempNow() {
        queryObd("015C") { raw ->
            val bytes = extractHexBytes(raw, "41", "5C")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = bytes[0] - 40
                binding.tvOilTempValue.text = "$temp °C"
                "Auto • Temp. oleju: $temp °C"
            } else {
                binding.tvOilTempValue.text = "Brak"
                "015C: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun queryObd(command: String, onParsed: (String) -> String) {
        if (!elmManager.isConnected()) {
            return
        }
        val res = elmManager.sendCommand(command)
        res.onSuccess { raw ->
            appendLog(onParsed(raw))
        }.onFailure { err ->
            appendLog("Błąd ($command): ${err.message}")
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

    override fun onStop() {
        stopAutoRefresh()
        super.onStop()
    }

    override fun onDestroy() {
        stopAutoRefresh()
        elmManager.disconnect()
        super.onDestroy()
    }
}
