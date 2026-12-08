package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Color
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

    private var lastRpm: Double? = null
    private var lastSpeed: Int? = null
    private var lastBaroKpa: Int? = null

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

        binding.gaugeRpm.configure(min = 0f, max = 5000f, activeHex = "#111827", dangerZone = true)
        binding.gaugeSpeed.configure(min = 0f, max = 240f, activeHex = "#2563EB", dangerZone = false)
        updateDpfUi(
            sootPercent = null,
            statusByte = null,
            regenDistanceKm = null,
            egtTempC = null
        )

        binding.btnConnect.setOnClickListener {
            ensurePermissionsAndPickDevice()
        }

        binding.btnDisconnect.setOnClickListener {
            stopAutoRefresh()
            elmManager.disconnect()
            binding.tvStatus.text = "● Nie połączono"
            appendLog("Rozłączono.")
        }

        binding.cardRpm.setOnClickListener { fetchRpmOnce() }
        binding.cardSpeed.setOnClickListener { fetchSpeedOnce() }
        binding.cardCoolant.setOnClickListener { fetchCoolantTempOnce() }
        binding.cardBoost.setOnClickListener { fetchBoostPressureOnce() }
        binding.cardVoltage.setOnClickListener { fetchVoltageOnce() }
        binding.cardOilTemp.setOnClickListener { fetchOilTempOnce() }
        binding.cardDpfSoot.setOnClickListener { checkDpfOnce() }
        binding.cardDpfTemp.setOnClickListener { checkDpfOnce() }
        binding.cardDpfDiff.setOnClickListener { checkDpfOnce() }
        binding.cardDpfDistance.setOnClickListener { checkDpfOnce() }

        val regenHintAction: () -> Unit = {
            appendLog("Regeneracja DPF: trwa automatycznie po spełnieniu warunków (temp. spalin ~580–650°C). Nie gaś silnika w trakcie wypalania.")
        }
        binding.cardDpfRegen.setOnClickListener { regenHintAction() }
        binding.btnForceRegenInfo.setOnClickListener { regenHintAction() }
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
                binding.tvStatus.text = "● Połączono (pełne auto)"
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
            var tick = 0
            while (isActive && elmManager.isConnected()) {
                if (!isDpfCheckRunning) {
                    refreshAllOnce()
                }
                if (tick % 6 == 0 && !isDpfCheckRunning) {
                    runDpfScanSuspend()
                }
                tick++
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

    private fun fetchRpmOnce() = lifecycleScope.launch { fetchRpmNow() }
    private fun fetchSpeedOnce() = lifecycleScope.launch { fetchSpeedNow() }
    private fun fetchCoolantTempOnce() = lifecycleScope.launch { fetchCoolantTempNow() }
    private fun fetchBoostPressureOnce() = lifecycleScope.launch { fetchBoostPressureNow() }
    private fun fetchVoltageOnce() = lifecycleScope.launch { fetchVoltageNow() }
    private fun fetchOilTempOnce() = lifecycleScope.launch { fetchOilTempNow() }

    private fun checkDpfOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się przez „Połącz BT”.")
            return
        }
        if (isDpfCheckRunning) return
        lifecycleScope.launch { runDpfScanSuspend() }
    }

    private suspend fun runDpfScanSuspend() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        isDpfCheckRunning = true
        try {
            binding.tvDpfStatusHint.text = "Auto-DPF (ECU 7E0)..."

            elmManager.sendCommand("ATSH 7E0")
            elmManager.sendCommand("ATCRA 7E8")
            delay(120L)

            val activeDpfPids = listOf(
                "223275",
                "223274",
                "223271",
                "223272",
                "223273",
                "223276",
                "223277",
                "223278",
                "223279",
                "22327A",
                "221144",
                "22324B"
            )

            val positiveHits = mutableListOf<String>()
            var sootPercent: Int? = null
            var statusByte: Int? = null
            var egtTempC: Int? = null
            var diffPressureKpa: Double? = null
            var regenDistanceKm: Int? = null

            for (pid in activeDpfPids) {
                if (!elmManager.isConnected()) break
                val res = elmManager.sendCommand(pid)
                res.onSuccess { raw ->
                    val line = cleanLine(raw)
                    val bytes = parseDidPayload(raw, pid)
                    if (bytes != null && bytes.isNotEmpty()) {
                        val hexPayload = bytes.joinToString(" ") { b -> "%02X".format(b) }
                        positiveHits.add("$pid=[$hexPayload]")

                        when (pid.uppercase()) {
                            "223275" -> sootPercent = bytes[0].coerceIn(0, 100)
                            "223274" -> statusByte = bytes[0]
                            "223279" -> egtTempC = bytes[0] - 40
                            "22327A" -> {
                                if (bytes.size >= 2) {
                                    val rawWord = (bytes[0] * 256) + bytes[1]
                                    diffPressureKpa = rawWord / 100.0
                                }
                            }
                            "223276", "223277", "223278" -> {
                                if (regenDistanceKm == null && bytes.size >= 2) {
                                    val candidate = (bytes[0] * 256) + bytes[1]
                                    if (candidate in 1..9999) {
                                        regenDistanceKm = candidate
                                    }
                                }
                            }
                        }
                    } else if (line.contains("62")) {
                        positiveHits.add("$pid=$line")
                    }
                }.onFailure { err ->
                    appendLog("DPF $pid err: ${err.message}")
                }
                delay(90L)
            }

            elmManager.sendCommand("ATSH 7DF")
            elmManager.sendCommand("ATCR0")

            updateDpfUi(
                sootPercent = sootPercent,
                statusByte = statusByte,
                regenDistanceKm = regenDistanceKm,
                egtTempC = egtTempC
            )

            binding.tvDpfTempValue.text = egtTempC?.let { "$it °C" } ?: "— °C"
            binding.tvDpfDiffValue.text = diffPressureKpa?.let {
                "${"%.2f".format(it)} kPa"
            } ?: "— kPa"

            val hitsText = if (positiveHits.isEmpty()) {
                "Brak odpowiedzi 62"
            } else {
                positiveHits.joinToString(" | ")
            }
            val statusInfo = statusByte?.let { " | 223274=0x${"%02X".format(it)}" } ?: ""

            binding.tvDpfStatusHint.text = "$hitsText$statusInfo"
            appendLog("Auto DPF: $hitsText$statusInfo")
        } finally {
            isDpfCheckRunning = false
        }
    }

    private fun updateDpfUi(
        sootPercent: Int?,
        statusByte: Int?,
        regenDistanceKm: Int?,
        egtTempC: Int?
    ) {
        val pct = sootPercent?.coerceIn(0, 100) ?: 0
        binding.dpfBigBar.setDpfPercent(pct, threshold = 85)

        val sootColor = when {
            sootPercent == null -> Color.parseColor("#6B7280")
            pct >= 85 -> Color.parseColor("#DC2626")
            pct >= 70 -> Color.parseColor("#EA580C")
            else -> Color.parseColor("#16A34A")
        }

        binding.tvDpfSootValue.setTextColor(sootColor)
        binding.tvDpfSootValue.text = if (sootPercent != null) "$pct %" else "— %"
        binding.tvDpfStateSubtitle.setTextColor(sootColor)
        binding.tvDpfStateSubtitle.text = when {
            sootPercent == null -> "Oczekiwanie na odczyt"
            pct >= 85 -> "Wysokie zapełnienie – czas na wypalanie"
            pct >= 70 -> "Zbliża się próg wypalania"
            else -> "Stan prawidłowy – filtr drożny"
        }

        val isRegenActive = (statusByte != null && (statusByte and 0x01) != 0) || ((egtTempC ?: 0) >= 520)
        if (isRegenActive) {
            binding.tvRegenStatus.text = "🔥 Aktywna regeneracja"
            binding.tvRegenStatus.setTextColor(Color.parseColor("#EA580C"))
            binding.tvRegenHint.text = "Trwa wypalanie DPF – nie gaś silnika"
        } else {
            binding.tvRegenStatus.text = "● Nieaktywna"
            binding.tvRegenStatus.setTextColor(Color.parseColor("#16A34A"))
            binding.tvRegenHint.text = "Praca normalna filtra"
        }

        binding.tvDpfDistanceValue.text = regenDistanceKm?.let { "$it km" } ?: "— km"
    }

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

    private fun updateGearEstimate() {
        val rpm = lastRpm ?: return
        val speed = lastSpeed ?: return
        if (speed < 5 || rpm < 700) {
            binding.tvGearBadge.text = if (speed < 2) "BIEG N/0" else "BIEG —"
            return
        }
        val ratio = rpm / speed.toDouble()
        val gear = when {
            ratio > 48.0 -> "1"
            ratio > 29.0 -> "2"
            ratio > 20.5 -> "3"
            ratio > 15.5 -> "4"
            ratio > 12.2 -> "5"
            else -> "6"
        }
        binding.tvGearBadge.text = "BIEG $gear"
    }

    private suspend fun fetchRpmNow() {
        queryObd("010C") { raw ->
            val bytes = extractHexBytes(raw, "41", "0C")
            if (bytes != null && bytes.size >= 2) {
                val rpm = ((bytes[0] * 256) + bytes[1]) / 4.0
                lastRpm = rpm
                val formatted = "%.0f".format(rpm)
                val thousandths = "%.1f".format(rpm / 1000.0).replace('.', ',')
                binding.tvRpmValue.text = formatted
                binding.tvRpmSub.text = "OBR./MIN ×1000: $thousandths"
                binding.gaugeRpm.setValue(rpm.toFloat())
                updateGearEstimate()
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
                lastSpeed = speed
                binding.tvSpeedValue.text = speed.toString()
                binding.gaugeSpeed.setValue(speed.toFloat())
                updateGearEstimate()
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
                val refBaro = lastBaroKpa ?: 101
                val boostBar = (mapKpa - refBaro) / 100.0
                val formattedBar = "%+.2f".format(boostBar).replace('.', ',')
                binding.tvBoostValue.text = "$formattedBar bar"
                binding.tvMapInfo.text = "MAP: $mapKpa kPa · baro: $refBaro kPa"
                "Auto • MAP: $mapKpa kPa ($formattedBar bar)"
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
        if (!elmManager.isConnected()) return
        val res = elmManager.sendCommand(command)
        res.onSuccess { raw -> appendLog(onParsed(raw)) }
            .onFailure { err -> appendLog("Błąd ($command): ${err.message}") }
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
