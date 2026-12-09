package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.insignia.diag.databinding.ActivityMainBinding
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "insignia_diag_prefs"
        private const val PREF_DEVICE_ADDR = "bt_device_addr"
        private const val PREF_POLL_MS = "poll_interval_ms"
        private const val PREF_AUTO_RECONNECT = "auto_reconnect"
        private const val PREF_THEME_MODE = "theme_mode"
        private const val PREF_MAF_FACTOR = "diesel_maf_fuel_factor"
        private const val PREF_SOOT_MAX = "soot_max_g"
        private const val PREF_ALERT_COOLANT = "alert_coolant_c"
        private const val PREF_ALERT_OIL = "alert_oil_c"
        private const val PREF_ALERT_EGT = "alert_egt_c"
        private const val PREF_ALERT_VOLTAGE = "alert_voltage_v"
        private const val PREF_SOUND_ALERTS = "sound_alerts_enabled"
        private const val PREF_CHART_STYLE = "chart_style_mode"

        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private enum class ThemeMode { AUTO, LIGHT, DARK }

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences

    private lateinit var notifierAndExport: DiagNotificationsAndExport
    private lateinit var soundController: DiagSoundController
    private lateinit var tripController: DiagTripController
    private lateinit var dpfController: DiagDpfController
    private lateinit var modulesScanner: DiagModulesScanner

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val clockHandler = Handler(Looper.getMainLooper())

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var btSocket: BluetoothSocket? = null
    private var btInput: InputStream? = null
    private var btOutput: OutputStream? = null
    private val btIoLock = Any()

    @Volatile
    private var isConnected = false

    @Volatile
    private var manualDisconnect = false

    private var pollJob: Job? = null
    private var reconnectJob: Job? = null

    private var selectedDeviceAddress: String? = null
    private var pollIntervalMs: Long = 350L
    private var autoReconnect: Boolean = true
    private var themeMode: ThemeMode = ThemeMode.AUTO
    private var dieselMafFuelFactor: Double = 0.31
    private var sootMaxGrams: Double = 28.0
    private var alertCoolantC: Int = 102
    private var alertOilC: Int = 128
    private var alertEgtC: Int = 680
    private var alertVoltageMin: Double = 13.5
    private var soundAlertsEnabled: Boolean = true
    private var chartStyleMode: Int = 0

    private var isSettingsExpanded = false
    private var isTripSectionExpanded = false
    private var isOilSectionExpanded = false
    private var isDpfSectionExpanded = false
    private var isModulesSectionExpanded = false

    private var lastCoolantC: Int? = null
    private var lastOilTempC: Int? = null
    private var lastEgtC: Int? = null
    private var lastVoltageV: Double? = null
    private var lastRpm: Double = 0.0
    private var lastSpeedKmh: Int = 0
    private var lastMafGs: Double? = null
    private var lastSootPercent: Int? = null
    private var lastDpfDistanceKm: Int? = null

    private var isDpfRegenActive = false
    private var dpfRegenStartMs: Long? = null
    private var dpfRegenStartTimestamp: String? = null
    private var dpfRegenStartSoot: Int? = null
    private var dpfRegenMaxEgt: Int? = null
    private var dpfRegenDistanceKm: Int? = null

    private var lastAlertCoolantMs: Long = 0L
    private var lastAlertOilMs: Long = 0L
    private var lastAlertEgtMs: Long = 0L
    private var lastAlertVoltMs: Long = 0L

    private lateinit var dpfGroupContent: LinearLayout
    private lateinit var tvDpfStatusBadge: TextView
    private lateinit var tvDpfSootGrams: TextView
    private lateinit var tvDpfSootPercent: TextView
    private lateinit var tvDpfDiffPressure: TextView
    private lateinit var tvDpfEgtTemp: TextView
    private lateinit var tvDpfLastRegenDistance: TextView
    private lateinit var tvDpfRegenTimer: TextView
    private lateinit var tvDpfHint: TextView

    private val requestBtPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            appendLog("Uprawnienia Bluetooth przyznane.")
            if (!isConnected) connectBluetooth()
        } else {
            appendLog("Brak części uprawnień Bluetooth — połączenie może być ograniczone.")
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            val nowText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            binding.tvHeaderClock.text = nowText
            if (isDpfRegenActive && dpfRegenStartMs != null) {
                val elapsedSec = ((SystemClock.elapsedRealtime() - dpfRegenStartMs!!) / 1000L).coerceAtLeast(0L)
                tvDpfRegenTimer.text = "Czas wypalania: ${notifierAndExport.formatTripDuration(elapsedSec)}"
            }
            clockHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadPreferences()

        notifierAndExport = DiagNotificationsAndExport(
            context = this,
            onLog = { appendLog(it) }
        )
        notifierAndExport.createNotificationChannels()

        soundController = DiagSoundController(
            context = this,
            isSoundEnabled = { soundAlertsEnabled }
        )

        tripController = DiagTripController(
            context = this,
            prefs = prefs,
            binding = binding,
            notifierAndExport = notifierAndExport,
            onSoundEvent = { soundController.playEvent(it) },
            onFuel100Sample = { binding.chartFuel100.addSample(it) },
            onFuelHourSample = { binding.chartFuelHour.addSample(it) },
            isDarkTheme = { isDarkThemeActive() },
            onLog = { appendLog(it) }
        ).apply {
            dieselMafFuelFactor = this@MainActivity.dieselMafFuelFactor
            loadTripHistory()
        }

        buildDpfGroupViews()

        dpfController = DiagDpfController(
            context = this,
            prefs = prefs,
            notifierAndExport = notifierAndExport,
            isDarkTheme = { isDarkThemeActive() }
        ).apply {
            loadHistory()
            attachToGroup(dpfGroupContent)
        }

        modulesScanner = DiagModulesScanner(
            context = this,
            binding = binding,
            isConnected = { isConnected },
            sendRawCommand = { cmd, wait -> sendCommandAndRead(cmd, wait) },
            isDarkTheme = { isDarkThemeActive() },
            onLog = { appendLog(it) }
        ).apply {
            buildModuleCards()
        }

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = btManager?.adapter

        setupUiInteractions()
        applyThemeNow()
        updateConnectionUi(connected = false, statusLabel = "Nie połączono")
        tripController.updateTripUi()
        tripController.renderTripHistory()
        updateDpfUi()

        clockHandler.post(clockRunnable)
        ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant = false)
    }

    override fun onDestroy() {
        clockHandler.removeCallbacks(clockRunnable)
        pollJob?.cancel()
        reconnectJob?.cancel()
        manualDisconnect = true
        closeSocketQuietly()
        soundController.release()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun loadPreferences() {
        selectedDeviceAddress = prefs.getString(PREF_DEVICE_ADDR, null)
        pollIntervalMs = prefs.getLong(PREF_POLL_MS, 350L).coerceIn(150L, 2000L)
        autoReconnect = prefs.getBoolean(PREF_AUTO_RECONNECT, true)
        val rawTheme = prefs.getString(PREF_THEME_MODE, ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name
        themeMode = runCatching { ThemeMode.valueOf(rawTheme) }.getOrDefault(ThemeMode.AUTO)
        dieselMafFuelFactor = prefs.getFloat(PREF_MAF_FACTOR, 0.31f).toDouble().coerceIn(0.15, 0.65)
        sootMaxGrams = prefs.getFloat(PREF_SOOT_MAX, 28.0f).toDouble().coerceIn(15.0, 50.0)
        alertCoolantC = prefs.getInt(PREF_ALERT_COOLANT, 102).coerceIn(90, 120)
        alertOilC = prefs.getInt(PREF_ALERT_OIL, 128).coerceIn(105, 150)
        alertEgtC = prefs.getInt(PREF_ALERT_EGT, 680).coerceIn(500, 900)
        alertVoltageMin = prefs.getFloat(PREF_ALERT_VOLTAGE, 13.5f).toDouble().coerceIn(11.5, 14.5)
        soundAlertsEnabled = prefs.getBoolean(PREF_SOUND_ALERTS, true)
        chartStyleMode = prefs.getInt(PREF_CHART_STYLE, 0).coerceIn(0, 1)
    }

    private fun savePreferences() {
        prefs.edit()
            .putString(PREF_DEVICE_ADDR, selectedDeviceAddress)
            .putLong(PREF_POLL_MS, pollIntervalMs)
            .putBoolean(PREF_AUTO_RECONNECT, autoReconnect)
            .putString(PREF_THEME_MODE, themeMode.name)
            .putFloat(PREF_MAF_FACTOR, dieselMafFuelFactor.toFloat())
            .putFloat(PREF_SOOT_MAX, sootMaxGrams.toFloat())
            .putInt(PREF_ALERT_COOLANT, alertCoolantC)
            .putInt(PREF_ALERT_OIL, alertOilC)
            .putInt(PREF_ALERT_EGT, alertEgtC)
            .putFloat(PREF_ALERT_VOLTAGE, alertVoltageMin.toFloat())
            .putBoolean(PREF_SOUND_ALERTS, soundAlertsEnabled)
            .putInt(PREF_CHART_STYLE, chartStyleMode)
            .apply()
    }

    private fun isDarkThemeActive(): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> {
                val nightMask = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                nightMask == android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun setupUiInteractions() {
        binding.btnToggleSettings.setOnClickListener {
            isSettingsExpanded = !isSettingsExpanded
            binding.tvSettingsToggleLabel.text = if (isSettingsExpanded) "Ustawienia ▲" else "Ustawienia ▼"
            DiagUiHelpers.setPanelVisibilityAnimated(binding.layoutSettingsPanel, isSettingsExpanded)
        }

        binding.btnSelectBtDevice.setOnClickListener { showBluetoothDevicePicker() }

        binding.btnConnectBt.setOnClickListener {
            if (isConnected) {
                manualDisconnect = true
                reconnectJob?.cancel()
                pollJob?.cancel()
                tripController.finalizeCurrentTripIfNeeded("rozłączenie ręczne")
                closeSocketQuietly()
                updateConnectionUi(connected = false, statusLabel = "Rozłączono")
                appendLog("Rozłączono z ELM327.")
            } else {
                ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant = true)
            }
        }

        binding.btnToggleTripSection.setOnClickListener {
            isTripSectionExpanded = !isTripSectionExpanded
            binding.tvTripToggleArrow.text = if (isTripSectionExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(binding.layoutTripSectionContent, isTripSectionExpanded)
        }

        binding.btnToggleTripHistory.setOnClickListener {
            tripController.isTripHistoryExpanded = !tripController.isTripHistoryExpanded
            DiagUiHelpers.setPanelVisibilityAnimated(
                binding.layoutTripHistoryContainer,
                tripController.isTripHistoryExpanded
            )
            tripController.updateTripUi()
            if (tripController.isTripHistoryExpanded) {
                tripController.renderTripHistory()
            }
        }

        binding.btnSaveTripManual.setOnClickListener { tripController.saveCurrentTripManual() }
        binding.btnResetTripManual.setOnClickListener {
            tripController.resetCurrentTrip()
            appendLog("Zresetowano bieżącą trasę.")
        }
        binding.btnClearTripHistory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Wyczyścić historię tras?")
                .setMessage("Usunie to wszystkie zapisane trasy z pamięci aplikacji.")
                .setPositiveButton("Wyczyść") { _, _ ->
                    tripController.clearTripHistory()
                    appendLog("Wyczyszczono historię tras.")
                }
                .setNegativeButton("Anuluj", null)
                .show()
        }

        binding.btnToggleOilSection.setOnClickListener {
            isOilSectionExpanded = !isOilSectionExpanded
            binding.tvOilToggleArrow.text = if (isOilSectionExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(binding.layoutOilSectionContent, isOilSectionExpanded)
        }

        binding.btnToggleDpfSection.setOnClickListener {
            isDpfSectionExpanded = !isDpfSectionExpanded
            binding.tvDpfToggleArrow.text = if (isDpfSectionExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(dpfGroupContent, isDpfSectionExpanded)
        }

        binding.btnToggleModulesSection.setOnClickListener {
            isModulesSectionExpanded = !isModulesSectionExpanded
            binding.tvModulesToggleArrow.text = if (isModulesSectionExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(binding.layoutModulesSectionContent, isModulesSectionExpanded)
        }

        binding.btnScanModules.setOnClickListener {
            uiScope.launch { modulesScanner.scanAllModules() }
        }

        binding.btnThemeAuto.setOnClickListener {
            themeMode = ThemeMode.AUTO
            savePreferences()
            applyThemeNow()
        }
        binding.btnThemeLight.setOnClickListener {
            themeMode = ThemeMode.LIGHT
            savePreferences()
            applyThemeNow()
        }
        binding.btnThemeDark.setOnClickListener {
            themeMode = ThemeMode.DARK
            savePreferences()
            applyThemeNow()
        }

        binding.seekPollInterval.max = 1850
        binding.seekPollInterval.progress = (pollIntervalMs - 150L).toInt()
        binding.tvPollIntervalValue.text = "${pollIntervalMs} ms"
        binding.seekPollInterval.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                pollIntervalMs = (150L + progress).coerceIn(150L, 2000L)
                binding.tvPollIntervalValue.text = "${pollIntervalMs} ms"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePreferences()
            }
        })

        binding.seekMafFactor.max = 50
        binding.seekMafFactor.progress = ((dieselMafFuelFactor - 0.15) * 100.0).toInt().coerceIn(0, 50)
        binding.tvMafFactorValue.text = "%.2f".format(dieselMafFuelFactor).replace('.', ',')
        binding.seekMafFactor.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                dieselMafFuelFactor = (0.15 + (progress / 100.0)).coerceIn(0.15, 0.65)
                tripController.dieselMafFuelFactor = dieselMafFuelFactor
                binding.tvMafFactorValue.text = "%.2f".format(dieselMafFuelFactor).replace('.', ',')
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePreferences()
            }
        })

        binding.btnSendRawCmd.setOnClickListener {
            val cmd = binding.etRawCmd.text?.toString()?.trim().orEmpty()
            if (cmd.isEmpty()) return@setOnClickListener
            if (!isConnected) {
                appendLog("Brak połączenia ELM327 do wysłania komendy: $cmd")
                return@setOnClickListener
            }
            uiScope.launch(Dispatchers.IO) {
                val resp = sendCommandAndRead(cmd, 700L)
                withContext(Dispatchers.Main) {
                    appendLog("> $cmd\n$resp")
                }
            }
        }

        binding.btnClearLog.setOnClickListener {
            binding.tvRawLog.text = ""
        }

        binding.tvAlertCoolantValue.setOnClickListener {
            showNumberInputDialog(
                title = "Próg temperatury płynu (°C)",
                currentValue = alertCoolantC.toString(),
                isDecimal = false
            ) { raw ->
                raw.toIntOrNull()?.coerceIn(80, 130)?.let {
                    alertCoolantC = it
                    savePreferences()
                    applyThemeNow()
                }
            }
        }

        binding.tvAlertOilValue.setOnClickListener {
            showNumberInputDialog(
                title = "Próg temperatury oleju (°C)",
                currentValue = alertOilC.toString(),
                isDecimal = false
            ) { raw ->
                raw.toIntOrNull()?.coerceIn(95, 160)?.let {
                    alertOilC = it
                    savePreferences()
                    applyThemeNow()
                }
            }
        }

        binding.tvAlertEgtValue.setOnClickListener {
            showNumberInputDialog(
                title = "Próg temperatury spalin EGT (°C)",
                currentValue = alertEgtC.toString(),
                isDecimal = false
            ) { raw ->
                raw.toIntOrNull()?.coerceIn(400, 950)?.let {
                    alertEgtC = it
                    savePreferences()
                }
            }
        }

        binding.tvAlertVoltageValue.setOnClickListener {
            showNumberInputDialog(
                title = "Minimalne napięcie ładowania (V)",
                currentValue = "%.1f".format(alertVoltageMin),
                isDecimal = true
            ) { raw ->
                raw.replace(',', '.').toDoubleOrNull()?.coerceIn(10.0, 15.0)?.let {
                    alertVoltageMin = it
                    savePreferences()
                }
            }
        }

        binding.btnToggleSoundAlerts.setOnClickListener {
            soundAlertsEnabled = !soundAlertsEnabled
            savePreferences()
            applyThemeNow()
            if (soundAlertsEnabled) {
                soundController.playEvent(SoundEvent.CONNECTED)
            }
        }

        binding.btnToggleChartStyle.setOnClickListener {
            chartStyleMode = if (chartStyleMode == 0) 1 else 0
            savePreferences()
            applyThemeNow()
        }
    }

    private fun showNumberInputDialog(
        title: String,
        currentValue: String,
        isDecimal: Boolean,
        onConfirm: (String) -> Unit
    ) {
        val edit = EditText(this).apply {
            setText(currentValue)
            inputType = if (isDecimal) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(edit)
            .setPositiveButton("Zapisz") { _, _ -> onConfirm(edit.text?.toString()?.trim().orEmpty()) }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun buildDpfGroupViews() {
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()

        dpfGroupContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }

        tvDpfStatusBadge = TextView(this).apply {
            text = "● Brak aktywnego wypalania"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
        }

        tvDpfSootGrams = TextView(this).apply {
            text = "Masa sadzy: — g (max ${sootMaxGrams.toInt()} g)"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfSootPercent = TextView(this).apply {
            text = "Napełnienie DPF: — %"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfDiffPressure = TextView(this).apply {
            text = "Różnica ciśnień DPF: — hPa"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfEgtTemp = TextView(this).apply {
            text = "Temperatura spalin (EGT): — °C"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfLastRegenDistance = TextView(this).apply {
            text = "Dystans od wypalania: — km"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfRegenTimer = TextView(this).apply {
            text = "Czas wypalania: 00:00"
            textSize = 13f
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        tvDpfHint = TextView(this).apply {
            text = "A20DTH: podczas wypalania EGT rośnie zwykle powyżej 500–650 °C, a napełnienie spada."
            textSize = 12f
            setPadding(pad, (8 * density).toInt(), pad, (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        dpfGroupContent.addView(tvDpfStatusBadge)
        dpfGroupContent.addView(tvDpfSootGrams)
        dpfGroupContent.addView(tvDpfSootPercent)
        dpfGroupContent.addView(tvDpfDiffPressure)
        dpfGroupContent.addView(tvDpfEgtTemp)
        dpfGroupContent.addView(tvDpfLastRegenDistance)
        dpfGroupContent.addView(tvDpfRegenTimer)
        dpfGroupContent.addView(tvDpfHint)

        val anchorParent = binding.layoutOilSectionContainer.parent as? ViewGroup
        val idx = anchorParent?.indexOfChild(binding.layoutOilSectionContainer) ?: -1
        if (anchorParent != null && idx >= 0) {
            anchorParent.addView(dpfGroupContent, idx + 1)
        }
    }

    private fun applyThemeNow() {
        val dark = isDarkThemeActive()
        val bgScreen = Color.parseColor(if (dark) "#0B0F17" else "#F3F4F6")
        val bgCard = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val bgSubCard = Color.parseColor(if (dark) "#1A2336" else "#F9FAFB")
        val stroke = Color.parseColor(if (dark) "#263248" else "#E5E7EB")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
        val accent = Color.parseColor(if (dark) "#38BDF8" else "#2563EB")

        binding.root.setBackgroundColor(bgScreen)
        binding.tvAppTitle.setTextColor(textPrimary)
        binding.tvHeaderClock.setTextColor(accent)
        binding.tvSettingsToggleLabel.setTextColor(textPrimary)
        binding.tvPollIntervalValue.setTextColor(textPrimary)
        binding.tvMafFactorValue.setTextColor(textPrimary)
        binding.tvRawLog.setTextColor(textPrimary)
        binding.tvModulesSummary.setTextColor(textSecondary)

        DiagUiHelpers.styleRoundedCard(binding.cardHeader, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardRpm, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardSpeed, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardTurbo, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardVoltage, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardFuelTank, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.cardIntakeTemp, bgCard, stroke, radiusDp = 16f)
        DiagUiHelpers.styleRoundedCard(binding.layoutSettingsPanel, bgSubCard, stroke, radiusDp = 14f)
        DiagUiHelpers.styleRoundedCard(binding.layoutTripSectionContent, bgSubCard, stroke, radiusDp = 14f)
        DiagUiHelpers.styleRoundedCard(binding.layoutOilSectionContent, bgSubCard, stroke, radiusDp = 14f)
        DiagUiHelpers.styleRoundedCard(binding.layoutModulesSectionContent, bgSubCard, stroke, radiusDp = 14f)

        DiagUiHelpers.applyThermalAccentToCard(
            binding.cardCoolant,
            DiagUiHelpers.coolantColorForTemp(lastCoolantC, alertCoolantC, dark),
            dark
        )
        DiagUiHelpers.applyThermalAccentToCard(
            binding.cardOilTemp,
            DiagUiHelpers.oilColorForTemp(lastOilTempC, alertOilC, dark),
            dark
        )

        DiagUiHelpers.styleModernSeekBar(binding.seekPollInterval, accent, dark)
        DiagUiHelpers.styleModernSeekBar(binding.seekMafFactor, accent, dark)

        val dpfViews = listOf(
            tvDpfStatusBadge, tvDpfSootGrams, tvDpfSootPercent,
            tvDpfDiffPressure, tvDpfEgtTemp, tvDpfLastRegenDistance,
            tvDpfRegenTimer, tvDpfHint
        )
        dpfViews.forEach { tv ->
            DiagUiHelpers.styleRoundedCard(tv, bgCard, stroke, radiusDp = 12f)
            if (tv != tvDpfStatusBadge) {
                tv.setTextColor(if (tv == tvDpfHint) textSecondary else textPrimary)
            }
        }

        binding.tvAlertCoolantValue.text = "$alertCoolantC °C"
        binding.tvAlertOilValue.text = "$alertOilC °C"
        binding.tvAlertEgtValue.text = "$alertEgtC °C"
        binding.tvAlertVoltageValue.text = "${"%.1f".format(alertVoltageMin).replace('.', ',')} V"

        binding.btnToggleSoundAlerts.text = if (soundAlertsEnabled) "Dźwięki alertów: WŁ." else "Dźwięki alertów: WYŁ."
        binding.btnToggleChartStyle.text = if (chartStyleMode == 0) "Wykresy: Linia" else "Wykresy: Słupek"

        val isBar = chartStyleMode == 1
        binding.chartFuel100.setBarStyle(isBar)
        binding.chartFuelHour.setBarStyle(isBar)
        binding.chartFuel100.setDarkMode(dark)
        binding.chartFuelHour.setDarkMode(dark)

        dpfController.updateStatsUi()
        tripController.updateTripUi()
        tripController.renderTripHistory()
        modulesScanner.refreshModuleCardsTheme()
    }

    private fun ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            if (autoConnectAfterGrant) connectBluetooth()
            return
        }
        val required = listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            if (autoConnectAfterGrant) connectBluetooth()
        } else {
            requestBtPermissionsLauncher.launch(missing.toTypedArray())
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val adapter = bluetoothAdapter
        if (adapter == null) {
            appendLog("Urządzenie nie obsługuje Bluetooth.")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestBtPermissionsLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            return
        }

        val bonded = adapter.bondedDevices?.toList().orEmpty()
        if (bonded.isEmpty()) {
            appendLog("Brak sparowanych urządzeń Bluetooth w systemie.")
            return
        }

        val labels = bonded.map { dev -> "${dev.name ?: "Nieznane"} (${dev.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Wybierz adapter ELM327")
            .setItems(labels) { _, which ->
                val chosen = bonded[which]
                selectedDeviceAddress = chosen.address
                savePreferences()
                updateConnectionUi(connected = isConnected, statusLabel = if (isConnected) "Połączono" else "Wybrano ${chosen.name ?: chosen.address}")
                appendLog("Wybrano adapter BT: ${chosen.name ?: "ELM327"} [${chosen.address}]")
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun connectBluetooth() {
        val address = selectedDeviceAddress
        if (address.isNullOrBlank()) {
            showBluetoothDevicePicker()
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null) {
            appendLog("Brak adaptera Bluetooth.")
            return
        }

        manualDisconnect = false
        reconnectJob?.cancel()
        pollJob?.cancel()
        updateConnectionUi(connected = false, statusLabel = "Łączenie...")

        uiScope.launch(Dispatchers.IO) {
            try {
                closeSocketQuietly()
                @SuppressLint("MissingPermission")
                val device: BluetoothDevice = adapter.getRemoteDevice(address)
                @SuppressLint("MissingPermission")
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                @SuppressLint("MissingPermission")
                adapter.cancelDiscovery()
                socket.connect()

                synchronized(btIoLock) {
                    btSocket = socket
                    btInput = socket.inputStream
                    btOutput = socket.outputStream
                }

                isConnected = true
                initElm327Sequence()

                withContext(Dispatchers.Main) {
                    updateConnectionUi(connected = true, statusLabel = "Połączono")
                    soundController.playEvent(SoundEvent.CONNECTED)
                    appendLog("Połączono z ELM327 [$address].")
                }
                startPollingLoop()
            } catch (e: Exception) {
                closeSocketQuietly()
                isConnected = false
                withContext(Dispatchers.Main) {
                    updateConnectionUi(connected = false, statusLabel = "Błąd połączenia")
                    appendLog("Nie udało się połączyć: ${e.message ?: e.javaClass.simpleName}")
                }
                scheduleAutoReconnectIfNeeded()
            }
        }
    }

    private fun initElm327Sequence() {
        val initCmds = listOf("AT Z", "AT E0", "AT L0", "AT S0", "AT SP 0", "AT SH 7E0", "AT CRA 7E8")
        for (cmd in initCmds) {
            sendCommandAndRead(cmd, 500L)
            Thread.sleep(80L)
        }
    }

    private fun startPollingLoop() {
        pollJob?.cancel()
        pollJob = uiScope.launch(Dispatchers.IO) {
            while (isActive && isConnected) {
                if (!modulesScanner.isScanningModules) {
                    pollLiveTelemetryOnce()
                }
                delay(pollIntervalMs)
            }
        }
    }

    private fun pollLiveTelemetryOnce() {
        val rpmResp = sendCommandAndRead("010C", 250L)
        val speedResp = sendCommandAndRead("010D", 250L)
        val coolantResp = sendCommandAndRead("0105", 250L)
        val mapResp = sendCommandAndRead("010B", 250L)
        val baroResp = sendCommandAndRead("0133", 250L)
        val mafResp = sendCommandAndRead("0110", 250L)
        val intakeResp = sendCommandAndRead("010F", 250L)
        val fuelTankResp = sendCommandAndRead("012F", 250L)
        val voltResp = sendCommandAndRead("AT RV", 220L)

        val rpm = ObdParsers.parseRpm(rpmResp) ?: lastRpm
        val speed = ObdParsers.parseSpeedKmh(speedResp) ?: lastSpeedKmh
        val coolant = ObdParsers.parseCoolantTempC(coolantResp) ?: lastCoolantC
        val mapKpa = ObdParsers.parseMapKpa(mapResp)
        val baroKpa = ObdParsers.parseBaroKpa(baroResp)
        val mafGs = ObdParsers.parseMafGs(mafResp) ?: lastMafGs
        val intakeC = ObdParsers.parseIntakeTempC(intakeResp)
        val fuelPct = ObdParsers.parseFuelLevelPercent(fuelTankResp)
        val voltage = ObdParsers.parseBatteryVoltage(voltResp) ?: lastVoltageV

        val sootPct = ObdParsers.parseGenericPercent(sendCommandAndRead("22114F", 260L), "62114F") ?: lastSootPercent
        val egtC = ObdParsers.parseGenericTempC(sendCommandAndRead("221182", 260L), "621182") ?: lastEgtC
        val diffHpa = ObdParsers.parseDiffPressureHpa(sendCommandAndRead("22114E", 260L), "62114E")
        val oilC = ObdParsers.parseGenericTempC(sendCommandAndRead("22115C", 260L), "62115C") ?: lastOilTempC

        lastRpm = rpm
        lastSpeedKmh = speed
        lastCoolantC = coolant
        lastMafGs = mafGs
        lastSootPercent = sootPct
        lastEgtC = egtC
        lastOilTempC = oilC
        lastVoltageV = voltage

        val nowMs = SystemClock.elapsedRealtime()
        processDpfRegenState(sootPct = sootPct, egtC = egtC, nowMs = nowMs)

        uiScope.launch(Dispatchers.Main) {
            applyTelemetryToUi(
                rpm = rpm,
                speedKmh = speed,
                coolantC = coolant,
                mapKpa = mapKpa,
                baroKpa = baroKpa,
                mafGs = mafGs,
                intakeC = intakeC,
                fuelPct = fuelPct,
                voltage = voltage,
                oilC = oilC,
                sootPct = sootPct,
                diffHpa = diffHpa,
                egtC = egtC,
                nowMs = nowMs
            )
        }
    }

    private fun processDpfRegenState(sootPct: Int?, egtC: Int?, nowMs: Long) {
        val regenDetected = (egtC != null && egtC >= 520) || (isDpfRegenActive && (egtC == null || egtC >= 430))
        if (regenDetected && !isDpfRegenActive) {
            isDpfRegenActive = true
            dpfRegenStartMs = nowMs
            dpfRegenStartTimestamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
            dpfRegenStartSoot = sootPct
            dpfRegenMaxEgt = egtC
            dpfRegenDistanceKm = lastDpfDistanceKm
            notifierAndExport.sendDpfRegenStartedNotification(sootPct)
            soundController.playEvent(SoundEvent.DPF_REGEN_START)
            appendLog("Wykryto start wypalania DPF (sadza: ${sootPct?.let { "$it%" } ?: "—"}, EGT: ${egtC?.let { "$it °C" } ?: "—"}). ")
        } else if (isDpfRegenActive) {
            if (egtC != null) {
                dpfRegenMaxEgt = maxOf(dpfRegenMaxEgt ?: egtC, egtC)
            }
            val finishedByTemp = egtC != null && egtC < 410
            val finishedBySoot = sootPct != null && dpfRegenStartSoot != null && (dpfRegenStartSoot!! - sootPct) >= 25 && sootPct <= 35
            if (finishedByTemp || finishedBySoot) {
                dpfController.recordCompletedRegen(
                    startSootPercent = dpfRegenStartSoot,
                    endSootPercent = sootPct,
                    startTimeMs = dpfRegenStartMs,
                    activeStartTimestamp = dpfRegenStartTimestamp,
                    activeMaxEgtC = dpfRegenMaxEgt,
                    activeDistanceKm = dpfRegenDistanceKm,
                    lastDistanceKm = lastDpfDistanceKm,
                    egtTempC = egtC,
                    nowMs = nowMs,
                    statusNote = "Zakończono"
                )
                notifierAndExport.sendDpfRegenCompletedNotification(sootPct)
                soundController.playEvent(SoundEvent.DPF_REGEN_DONE)
                appendLog("Zakończono wypalanie DPF (sadza końcowa: ${sootPct?.let { "$it%" } ?: "—"}). ")
                clearActiveDpfRegenState()
            }
        }
    }

    private fun clearActiveDpfRegenState() {
        isDpfRegenActive = false
        dpfRegenStartMs = null
        dpfRegenStartTimestamp = null
        dpfRegenStartSoot = null
        dpfRegenMaxEgt = null
        dpfRegenDistanceKm = null
    }

    private fun applyTelemetryToUi(
        rpm: Double,
        speedKmh: Int,
        coolantC: Int?,
        mapKpa: Int?,
        baroKpa: Int?,
        mafGs: Double?,
        intakeC: Int?,
        fuelPct: Double?,
        voltage: Double?,
        oilC: Int?,
        sootPct: Int?,
        diffHpa: Int?,
        egtC: Int?,
        nowMs: Long
    ) {
        val dark = isDarkThemeActive()

        binding.tvRpmValue.text = rpm.toInt().toString()
        binding.tvRpmSub.text = "OBR./MIN ×1000: ${"%.1f".format(rpm / 1000.0).replace('.', ',')}"

        binding.tvSpeedValue.text = speedKmh.toString()
        binding.tvGearBadge.text = if (speedKmh <= 0) "BIEG —" else "JAZDA"

        binding.tvCoolantValue.text = coolantC?.let { "$it °C" } ?: "— °C"
        DiagUiHelpers.applyThermalAccentToCard(
            binding.cardCoolant,
            DiagUiHelpers.coolantColorForTemp(coolantC, alertCoolantC, dark),
            dark
        )

        val boostBar = if (mapKpa != null && baroKpa != null) {
            (mapKpa - baroKpa) / 100.0
        } else if (mapKpa != null) {
            (mapKpa - 101) / 100.0
        } else {
            null
        }
        binding.tvTurboValue.text = boostBar?.let { "${"%.2f".format(it).replace('.', ',')} bar" } ?: "— bar"
        binding.tvMapBaroSub.text = "MAP: ${mapKpa?.let { "$it kPa" } ?: "— kPa"} · baro: ${baroKpa?.let { "$it kPa" } ?: "—"}"

        binding.tvVoltageValue.text = voltage?.let { "${"%.1f".format(it).replace('.', ',')} V" } ?: "— V"

        binding.tvOilTempValue.text = oilC?.let { "$it °C" } ?: "— °C"
        DiagUiHelpers.applyThermalAccentToCard(
            binding.cardOilTemp,
            DiagUiHelpers.oilColorForTemp(oilC, alertOilC, dark),
            dark
        )

        if (fuelPct != null) {
            val liters = (fuelPct / 100.0) * 70.0
            binding.tvFuelTankValue.text = "${"%.1f".format(liters).replace('.', ',')} l (${fuelPct.toInt()}%)"
        } else {
            binding.tvFuelTankValue.text = "— l (—%)"
        }

        binding.tvIntakeTempValue.text = intakeC?.let { "$it °C" } ?: "— °C"

        tripController.updateAccumulator(rpm = rpm, speedKmh = speedKmh, mafGs = mafGs, nowElapsedMs = nowMs)
        tripController.updateFuelUi(rpm = rpm, speedKmh = speedKmh, mafGs = mafGs)
        tripController.updateTripUi()

        val sootGrams = sootPct?.let { (it / 100.0) * sootMaxGrams }
        tvDpfSootGrams.text = sootGrams?.let {
            "Masa sadzy: ${"%.1f".format(it).replace('.', ',')} g (max ${sootMaxGrams.toInt()} g)"
        } ?: "Masa sadzy: — g (max ${sootMaxGrams.toInt()} g)"
        tvDpfSootPercent.text = sootPct?.let { "Napełnienie DPF: $it%" } ?: "Napełnienie DPF: — %"
        tvDpfDiffPressure.text = diffHpa?.let { "Różnica ciśnień DPF: $it hPa" } ?: "Różnica ciśnień DPF: — hPa"
        tvDpfEgtTemp.text = egtC?.let { "Temperatura spalin (EGT): $it °C" } ?: "Temperatura spalin (EGT): — °C"
        tvDpfLastRegenDistance.text = lastDpfDistanceKm?.let { "Dystans od wypalania: $it km" } ?: "Dystans od wypalania: — km"
        updateDpfUi()

        checkSafetyAlerts(coolantC = coolantC, oilC = oilC, egtC = egtC, voltage = voltage, nowMs = nowMs)
    }

    private fun updateDpfUi() {
        if (!::tvDpfStatusBadge.isInitialized) return
        if (isDpfRegenActive) {
            tvDpfStatusBadge.text = "🔥 TRWA WYPALANIE DPF"
            tvDpfStatusBadge.setTextColor(Color.parseColor("#EA580C"))
        } else {
            tvDpfStatusBadge.text = "● Brak aktywnego wypalania"
            tvDpfStatusBadge.setTextColor(Color.parseColor("#16A34A"))
            tvDpfRegenTimer.text = "Czas wypalania: 00:00"
        }
    }

    private fun checkSafetyAlerts(
        coolantC: Int?,
        oilC: Int?,
        egtC: Int?,
        voltage: Double?,
        nowMs: Long
    ) {
        val cooldownMs = 60_000L

        if (coolantC != null && coolantC >= alertCoolantC && (nowMs - lastAlertCoolantMs) > cooldownMs) {
            lastAlertCoolantMs = nowMs
            notifierAndExport.sendHighTempAlertNotification(
                tag = "coolant",
                title = "Wysoka temperatura płynu chłodniczego",
                body = "Płyn chłodniczy osiągnął $coolantC °C (próg: $alertCoolantC °C)."
            )
            soundController.playEvent(SoundEvent.ALERT_TEMP)
            appendLog("ALERT: Płyn chłodniczy $coolantC °C (próg $alertCoolantC °C).")
        }

        if (oilC != null && oilC >= alertOilC && (nowMs - lastAlertOilMs) > cooldownMs) {
            lastAlertOilMs = nowMs
            notifierAndExport.sendHighTempAlertNotification(
                tag = "oil",
                title = "Wysoka temperatura oleju silnikowego",
                body = "Olej silnikowy osiągnął $oilC °C (próg: $alertOilC °C)."
            )
            soundController.playEvent(SoundEvent.ALERT_TEMP)
            appendLog("ALERT: Temp. oleju $oilC °C (próg $alertOilC °C).")
        }

        if (egtC != null && egtC >= alertEgtC && (nowMs - lastAlertEgtMs) > cooldownMs) {
            lastAlertEgtMs = nowMs
            notifierAndExport.sendHighTempAlertNotification(
                tag = "egt",
                title = "Wysoka temperatura spalin (EGT)",
                body = "Temperatura spalin osiągnęła $egtC °C (próg: $alertEgtC °C)."
            )
            soundController.playEvent(SoundEvent.ALERT_TEMP)
            appendLog("ALERT: EGT $egtC °C (próg $alertEgtC °C).")
        }

        if (voltage != null && voltage < alertVoltageMin && (nowMs - lastAlertVoltMs) > cooldownMs) {
            lastAlertVoltMs = nowMs
            soundController.playEvent(SoundEvent.ALERT_VOLTAGE)
            appendLog("ALERT: Niskie napięcie ${"%.1f".format(voltage).replace('.', ',')} V (< ${"%.1f".format(alertVoltageMin).replace('.', ',')} V).")
        }
    }

    private fun sendCommandAndRead(command: String, waitMs: Long): String {
        synchronized(btIoLock) {
            val out = btOutput ?: return "NO_CONN"
            val inp = btInput ?: return "NO_CONN"
            return try {
                while (inp.available() > 0) {
                    inp.read()
                }
                val payload = (command.trim() + "\r").toByteArray(Charsets.US_ASCII)
                out.write(payload)
                out.flush()

                val deadline = SystemClock.elapsedRealtime() + waitMs
                val sb = StringBuilder()
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (inp.available() > 0) {
                        val b = inp.read()
                        if (b == -1) break
                        val ch = b.toChar()
                        if (ch == '>') break
                        sb.append(ch)
                    } else {
                        Thread.sleep(15L)
                    }
                }
                sb.toString().replace("\r", "\n").trim().ifEmpty { "NO DATA" }
            } catch (e: IOException) {
                isConnected = false
                uiScope.launch(Dispatchers.Main) {
                    updateConnectionUi(connected = false, statusLabel = "Utracono połączenie")
                }
                scheduleAutoReconnectIfNeeded()
                "IO_ERROR: ${e.message ?: "BT"}"
            }
        }
    }

    private fun scheduleAutoReconnectIfNeeded() {
        if (!autoReconnect || manualDisconnect) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = uiScope.launch(Dispatchers.IO) {
            delay(2500L)
            if (isActive && !isConnected && !manualDisconnect) {
                withContext(Dispatchers.Main) { appendLog("Próba automatycznego ponownego połączenia...") }
                connectBluetooth()
            }
        }
    }

    private fun closeSocketQuietly() {
        synchronized(btIoLock) {
            runCatching { btInput?.close() }
            runCatching { btOutput?.close() }
            runCatching { btSocket?.close() }
            btInput = null
            btOutput = null
            btSocket = null
        }
    }

    private fun updateConnectionUi(connected: Boolean, statusLabel: String) {
        isConnected = connected
        binding.tvConnectionStatus.text = statusLabel
        binding.tvConnectionStatus.setTextColor(
            Color.parseColor(if (connected) "#16A34A" else "#DC2626")
        )
        binding.btnConnectBt.text = if (connected) "Rozłącz" else "Połącz"
        binding.btnScanModules.isEnabled = connected && !modulesScanner.isScanningModules

        if (!connected) {
            tripController.onBluetoothDisconnected()
            if (isDpfRegenActive) {
                dpfController.recordCompletedRegen(
                    startSootPercent = dpfRegenStartSoot,
                    endSootPercent = lastSootPercent,
                    startTimeMs = dpfRegenStartMs,
                    activeStartTimestamp = dpfRegenStartTimestamp,
                    activeMaxEgtC = dpfRegenMaxEgt,
                    activeDistanceKm = dpfRegenDistanceKm,
                    lastDistanceKm = lastDpfDistanceKm,
                    egtTempC = lastEgtC,
                    nowMs = SystemClock.elapsedRealtime(),
                    statusNote = "Przerwano (BT)"
                )
                clearActiveDpfRegenState()
                updateDpfUi()
            }
        }
    }

    private fun appendLog(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val current = binding.tvRawLog.text?.toString().orEmpty()
        val nextLine = "[$ts] $line"
        val combined = if (current.isBlank()) nextLine else "$current\n$nextLine"
        val lines = combined.lines()
        binding.tvRawLog.text = if (lines.size > 120) lines.takeLast(120).joinToString("\n") else combined
    }
}
