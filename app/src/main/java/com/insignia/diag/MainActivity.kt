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
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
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
        private const val PREF_CHART_STYLE = "chart_style_mode"

        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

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

    private inline fun <reified T : View> v(resName: String): T? {
        val id = resources.getIdentifier(resName, "id", packageName)
        if (id == 0) return null
        return findViewById(id) as? T
    }

    private fun invokeChartMethod(chartView: View?, methodName: String, vararg args: Any) {
        if (chartView == null) return
        runCatching {
            val method = chartView.javaClass.methods.firstOrNull {
                it.name == methodName && it.parameterTypes.size == args.size
            }
            method?.invoke(chartView, *args)
        }
    }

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
            v<TextView>("tvHeaderClock")?.text = nowText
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
            prefs = prefs,
            scope = uiScope
        ).apply {
            loadSettings()
            rebuildToneGenerator()
        }

        tripController = DiagTripController(
            context = this,
            prefs = prefs,
            binding = binding,
            notifierAndExport = notifierAndExport,
            onSoundEvent = { soundController.play(it) },
            onFuel100Sample = { sample -> invokeChartMethod(v<View>("chartFuel100"), "addSample", sample) },
            onFuelHourSample = { sample -> invokeChartMethod(v<View>("chartFuelHour"), "addSample", sample) },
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
            activity = this,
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
        runSplashLoadingAndShowMain()
    }

    private fun runSplashLoadingAndShowMain() {
        val splashOverlay = v<View>("layoutSplashOverlay") ?: return
        val splashStatus = v<TextView>("tvSplashStatus")
        val splashPercent = v<TextView>("tvSplashPercent")
        val splashBar = v<View>("splashGreenBar")

        splashOverlay.visibility = View.VISIBLE

        uiScope.launch {
            val steps = listOf(
                25 to "Ładowanie konfiguracji...",
                55 to "Inicjalizacja DPF i podróży...",
                85 to "Ładowanie modułów...",
                100 to "Gotowe"
            )
            for ((pct, label) in steps) {
                splashStatus?.text = label
                splashPercent?.text = "$pct%"
                invokeChartMethod(splashBar, "setProgress", pct.toFloat())
                invokeChartMethod(splashBar, "setPercent", pct)
                delay(140L)
            }
            delay(120L)
            splashOverlay.visibility = View.GONE
        }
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
            .putInt(PREF_CHART_STYLE, chartStyleMode)
            .apply()
    }

    private fun isDarkThemeActive(): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> {
                val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightMask == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun setupUiInteractions() {
        v<View>("btnToggleSettings")?.setOnClickListener {
            isSettingsExpanded = !isSettingsExpanded
            v<TextView>("tvSettingsToggleLabel")?.text =
                if (isSettingsExpanded) "Ustawienia ▲" else "Ustawienia ▼"
            v<View>("layoutSettingsPanel")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isSettingsExpanded)
            }
        }

        v<View>("btnSelectBtDevice")?.setOnClickListener { showBluetoothDevicePicker() }

        v<Button>("btnConnectBt")?.setOnClickListener {
            if (isConnected) {
                manualDisconnect = true
                reconnectJob?.cancel()
                pollJob?.cancel()
                tripController.finalizeCurrentTripIfNeeded("rozłączenie ręczne")
                closeSocketQuietly()
                updateConnectionUi(connected = false, statusLabel = "Rozłączono")
                soundController.play(SoundEvent.BT_DISCONNECTED)
                appendLog("Rozłączono z ELM327.")
            } else {
                ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant = true)
            }
        }

        v<View>("btnToggleTripSection")?.setOnClickListener {
            isTripSectionExpanded = !isTripSectionExpanded
            v<TextView>("tvTripToggleArrow")?.text = if (isTripSectionExpanded) "▲" else "▼"
            v<View>("layoutTripSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isTripSectionExpanded)
            }
        }

        v<View>("btnToggleTripHistory")?.setOnClickListener {
            tripController.isTripHistoryExpanded = !tripController.isTripHistoryExpanded
            v<View>("layoutTripHistoryContainer")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, tripController.isTripHistoryExpanded)
            }
            tripController.updateTripUi()
            if (tripController.isTripHistoryExpanded) {
                tripController.renderTripHistory()
            }
        }

        v<View>("btnSaveTripManual")?.setOnClickListener { tripController.saveCurrentTripManual() }
        v<View>("btnResetTripManual")?.setOnClickListener {
            tripController.resetCurrentTrip()
            appendLog("Zresetowano bieżącą trasę.")
        }
        v<View>("btnClearTripHistory")?.setOnClickListener {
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

        v<View>("btnToggleOilSection")?.setOnClickListener {
            isOilSectionExpanded = !isOilSectionExpanded
            v<TextView>("tvOilToggleArrow")?.text = if (isOilSectionExpanded) "▲" else "▼"
            v<View>("layoutOilSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isOilSectionExpanded)
            }
        }

        v<View>("btnToggleDpfSection")?.setOnClickListener {
            isDpfSectionExpanded = !isDpfSectionExpanded
            v<TextView>("tvDpfToggleArrow")?.text = if (isDpfSectionExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(dpfGroupContent, isDpfSectionExpanded)
        }

        v<View>("btnToggleModulesSection")?.setOnClickListener {
            isModulesSectionExpanded = !isModulesSectionExpanded
            v<TextView>("tvModulesToggleArrow")?.text = if (isModulesSectionExpanded) "▲" else "▼"
            v<View>("layoutModulesSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isModulesSectionExpanded)
            }
        }

        v<View>("btnScanModules")?.setOnClickListener {
            uiScope.launch { modulesScanner.scanAllModules() }
        }

        v<View>("btnThemeAuto")?.setOnClickListener {
            themeMode = ThemeMode.AUTO
            savePreferences()
            applyThemeNow()
        }
        v<View>("btnThemeLight")?.setOnClickListener {
            themeMode = ThemeMode.LIGHT
            savePreferences()
            applyThemeNow()
        }
        v<View>("btnThemeDark")?.setOnClickListener {
            themeMode = ThemeMode.DARK
            savePreferences()
            applyThemeNow()
        }

        v<SeekBar>("seekPollInterval")?.apply {
            max = 1850
            progress = (pollIntervalMs - 150L).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    pollIntervalMs = (150L + progress).coerceIn(150L, 2000L)
                    v<TextView>("tvPollIntervalValue")?.text = "${pollIntervalMs} ms"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    savePreferences()
                }
            })
        }
        v<TextView>("tvPollIntervalValue")?.text = "${pollIntervalMs} ms"

        v<SeekBar>("seekMafFactor")?.apply {
            max = 50
            progress = ((dieselMafFuelFactor - 0.15) * 100.0).toInt().coerceIn(0, 50)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    dieselMafFuelFactor = (0.15 + (progress / 100.0)).coerceIn(0.15, 0.65)
                    tripController.dieselMafFuelFactor = dieselMafFuelFactor
                    v<TextView>("tvMafFactorValue")?.text =
                        "%.2f".format(dieselMafFuelFactor).replace('.', ',')
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    savePreferences()
                }
            })
        }
        v<TextView>("tvMafFactorValue")?.text =
            "%.2f".format(dieselMafFuelFactor).replace('.', ',')

        v<View>("btnSendRawCmd")?.setOnClickListener {
            val cmd = v<EditText>("etRawCmd")?.text?.toString()?.trim().orEmpty()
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

        v<View>("btnClearLog")?.setOnClickListener {
            v<TextView>("tvRawLog")?.text = ""
        }

        v<View>("tvAlertCoolantValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury płynu (°C)", alertCoolantC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(80, 130)?.let {
                    alertCoolantC = it
                    savePreferences()
                    applyThemeNow()
                }
            }
        }

        v<View>("tvAlertOilValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury oleju (°C)", alertOilC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(95, 160)?.let {
                    alertOilC = it
                    savePreferences()
                    applyThemeNow()
                }
            }
        }

        v<View>("tvAlertEgtValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury spalin EGT (°C)", alertEgtC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(400, 950)?.let {
                    alertEgtC = it
                    savePreferences()
                }
            }
        }

        v<View>("tvAlertVoltageValue")?.setOnClickListener {
            showNumberInputDialog("Minimalne napięcie ładowania (V)", "%.1f".format(alertVoltageMin), true) { raw ->
                raw.replace(',', '.').toDoubleOrNull()?.coerceIn(10.0, 15.0)?.let {
                    alertVoltageMin = it
                    savePreferences()
                }
            }
        }

        v<Button>("btnToggleSoundAlerts")?.setOnClickListener {
            val nextEnabled = !soundController.soundsEnabled
            soundController.setEnabledState(nextEnabled, ensureVolumeIfEnabling = true)
            applyThemeNow()
            if (soundController.soundsEnabled) {
                soundController.play(SoundEvent.BT_CONNECTED)
            }
        }

        v<Button>("btnToggleChartStyle")?.setOnClickListener {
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

        val oilContainer = v<View>("layoutOilSectionContainer")
        val anchorParent = oilContainer?.parent as? ViewGroup
        val idx = oilContainer?.let { anchorParent?.indexOfChild(it) } ?: -1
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

        v<View>("rootLayout")?.setBackgroundColor(bgScreen)
            ?: window.decorView.setBackgroundColor(bgScreen)

        v<TextView>("tvAppTitle")?.setTextColor(textPrimary)
        v<TextView>("tvHeaderClock")?.setTextColor(accent)
        v<TextView>("tvSettingsToggleLabel")?.setTextColor(textPrimary)
        v<TextView>("tvPollIntervalValue")?.setTextColor(textPrimary)
        v<TextView>("tvMafFactorValue")?.setTextColor(textPrimary)
        v<TextView>("tvRawLog")?.setTextColor(textPrimary)
        v<TextView>("tvModulesSummary")?.setTextColor(textSecondary)

        listOf(
            "cardHeader", "cardRpm", "cardSpeed",
            "cardTurbo", "cardVoltage", "cardFuelTank", "cardIntakeTemp"
        ).forEach { name ->
            v<View>(name)?.let { DiagUiHelpers.styleRoundedCard(it, bgCard, stroke, radiusDp = 16f) }
        }

        listOf(
            "layoutSettingsPanel", "layoutTripSectionContent",
            "layoutOilSectionContent", "layoutModulesSectionContent"
        ).forEach { name ->
            v<View>(name)?.let { DiagUiHelpers.styleRoundedCard(it, bgSubCard, stroke, radiusDp = 14f) }
        }

        v<View>("cardCoolant")?.let {
            DiagUiHelpers.applyThermalAccentToCard(
                it,
                DiagUiHelpers.coolantColorForTemp(lastCoolantC, alertCoolantC, dark),
                dark
            )
        }
        v<View>("cardOilTemp")?.let {
            DiagUiHelpers.applyThermalAccentToCard(
                it,
                DiagUiHelpers.oilColorForTemp(lastOilTempC, alertOilC, dark),
                dark
            )
        }

        v<SeekBar>("seekPollInterval")?.let { DiagUiHelpers.styleModernSeekBar(it, accent, dark) }
        v<SeekBar>("seekMafFactor")?.let { DiagUiHelpers.styleModernSeekBar(it, accent, dark) }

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

        v<TextView>("tvAlertCoolantValue")?.text = "$alertCoolantC °C"
        v<TextView>("tvAlertOilValue")?.text = "$alertOilC °C"
        v<TextView>("tvAlertEgtValue")?.text = "$alertEgtC °C"
        v<TextView>("tvAlertVoltageValue")?.text =
            "${"%.1f".format(alertVoltageMin).replace('.', ',')} V"

        v<Button>("btnToggleSoundAlerts")?.text =
            if (soundController.soundsEnabled) "Dźwięki alertów: WŁ." else "Dźwięki alertów: WYŁ."
        v<Button>("btnToggleChartStyle")?.text =
            if (chartStyleMode == 0) "Wykresy: Linia" else "Wykresy: Słupek"

        val isBar = chartStyleMode == 1
        listOf("chartFuel100", "chartFuelHour").forEach { chartName ->
            val chart = v<View>(chartName)
            invokeChartMethod(chart, "setBarStyle", isBar)
            invokeChartMethod(chart, "setDarkMode", dark)
        }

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
                updateConnectionUi(
                    connected = isConnected,
                    statusLabel = if (isConnected) "Połączono" else "Wybrano ${chosen.name ?: chosen.address}"
                )
                appendLog("Wybrano adapter BT: ${chosen.name ?: "ELM327"} [${chosen.address}]")
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    @SuppressLint("MissingPermission")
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
                val device: BluetoothDevice = adapter.getRemoteDevice(address)
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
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
                    soundController.play(SoundEvent.BT_CONNECTED)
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
        val rpm = parsePid010CRpm(sendCommandAndRead("010C", 250L)) ?: lastRpm
        val speed = parsePid010DSpeed(sendCommandAndRead("010D", 250L)) ?: lastSpeedKmh
        val coolant = parsePid0105Temp(sendCommandAndRead("0105", 250L)) ?: lastCoolantC
        val mapKpa = parsePid010BKpa(sendCommandAndRead("010B", 250L))
        val baroKpa = parsePid0133Kpa(sendCommandAndRead("0133", 250L))
        val mafGs = parsePid0110Maf(sendCommandAndRead("0110", 250L)) ?: lastMafGs
        val intakeC = parsePid010FTemp(sendCommandAndRead("010F", 250L))
        val fuelPct = parsePid012FFuelPct(sendCommandAndRead("012F", 250L))
        val voltage = parseVoltageResponse(sendCommandAndRead("AT RV", 220L)) ?: lastVoltageV

        val sootRaw = sendCommandAndRead("22114F", 260L)
        val sootPct = ObdParsers.parseSootFromResponse("22114F", sootRaw) ?: lastSootPercent

        val egtRaw = sendCommandAndRead("221182", 260L)
        val egtC = ObdParsers.parseEgtFromResponse("221182", egtRaw) ?: lastEgtC

        val diffRaw = sendCommandAndRead("22114E", 260L)
        val diffHpa = ObdParsers.parseDiffPressureFromResponse("22114E", diffRaw)?.let { it * 10 }

        val distRaw = sendCommandAndRead("221150", 260L)
        val distKm = ObdParsers.parseRegenDistanceFromResponse("221150", distRaw)
        if (distKm != null) lastDpfDistanceKm = distKm

        val oilC = lastOilTempC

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

    private fun parsePid010CRpm(raw: String): Double? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x0C, 2) ?: return null
        return ((b[0] * 256) + b[1]) / 4.0
    }

    private fun parsePid010DSpeed(raw: String): Int? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x0D, 1) ?: return null
        return b[0]
    }

    private fun parsePid0105Temp(raw: String): Int? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x05, 1) ?: return null
        return b[0] - 40
    }

    private fun parsePid010BKpa(raw: String): Int? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x0B, 1) ?: return null
        return b[0]
    }

    private fun parsePid0133Kpa(raw: String): Int? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x33, 1) ?: return null
        return b[0]
    }

    private fun parsePid0110Maf(raw: String): Double? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x10, 2) ?: return null
        return ((b[0] * 256) + b[1]) / 100.0
    }

    private fun parsePid010FTemp(raw: String): Int? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x0F, 1) ?: return null
        return b[0] - 40
    }

    private fun parsePid012FFuelPct(raw: String): Double? {
        val b = ObdParsers.parsePidBytes(raw, 0x41, 0x2F, 1) ?: return null
        return (b[0] * 100.0) / 255.0
    }

    private fun parseVoltageResponse(raw: String): Double? {
        val match = Regex("(\\d{1,2}[.,]\\d{1,2})").find(raw) ?: return null
        val v = match.value.replace(',', '.').toDoubleOrNull() ?: return null
        return if (v in 5.0..20.0) v else null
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
            notifierAndExport.updateDpfRegenNotification(
                sootPercent = sootPct,
                regenProgressPercent = 5,
                egtTempC = egtC
            )
            soundController.play(SoundEvent.DPF_REGEN_START)
            appendLog("Wykryto start wypalania DPF (sadza: ${sootPct?.let { "$it%" } ?: "—"}, EGT: ${egtC?.let { "$it °C" } ?: "—"}). ")
        } else if (isDpfRegenActive) {
            if (egtC != null) {
                dpfRegenMaxEgt = maxOf(dpfRegenMaxEgt ?: egtC, egtC)
            }
            val progress = computeRegenProgress(sootPct)
            notifierAndExport.updateDpfRegenNotification(
                sootPercent = sootPct,
                regenProgressPercent = progress,
                egtTempC = egtC
            )
            val finishedByTemp = egtC != null && egtC < 410
            val finishedBySoot = sootPct != null && dpfRegenStartSoot != null &&
                (dpfRegenStartSoot!! - sootPct) >= 25 && sootPct <= 35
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
                notifierAndExport.sendDpfRegenFinishedNotification(sootPct)
                soundController.play(SoundEvent.TRIP_SAVED)
                appendLog("Zakończono wypalanie DPF (sadza końcowa: ${sootPct?.let { "$it%" } ?: "—"}). ")
                clearActiveDpfRegenState()
            }
        }
    }

    private fun computeRegenProgress(currentSoot: Int?): Int {
        val start = dpfRegenStartSoot ?: return 50
        val cur = currentSoot ?: return 50
        if (start <= 10) return 100
        val dropped = (start - cur).coerceAtLeast(0)
        return ((dropped.toDouble() / start.toDouble()) * 100.0).toInt().coerceIn(5, 99)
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

        v<TextView>("tvRpmValue")?.text = rpm.toInt().toString()
        v<TextView>("tvRpmSub")?.text =
            "OBR./MIN ×1000: ${"%.1f".format(rpm / 1000.0).replace('.', ',')}"

        v<TextView>("tvSpeedValue")?.text = speedKmh.toString()
        v<TextView>("tvGearBadge")?.text = if (speedKmh <= 0) "BIEG —" else "JAZDA"

        v<TextView>("tvCoolantValue")?.text = coolantC?.let { "$it °C" } ?: "— °C"
        v<View>("cardCoolant")?.let {
            DiagUiHelpers.applyThermalAccentToCard(
                it,
                DiagUiHelpers.coolantColorForTemp(coolantC, alertCoolantC, dark),
                dark
            )
        }

        val boostBar = if (mapKpa != null && baroKpa != null) {
            (mapKpa - baroKpa) / 100.0
        } else if (mapKpa != null) {
            (mapKpa - 101) / 100.0
        } else {
            null
        }
        v<TextView>("tvTurboValue")?.text =
            boostBar?.let { "${"%.2f".format(it).replace('.', ',')} bar" } ?: "— bar"
        v<TextView>("tvMapBaroSub")?.text =
            "MAP: ${mapKpa?.let { "$it kPa" } ?: "— kPa"} · baro: ${baroKpa?.let { "$it kPa" } ?: "—"}"

        v<TextView>("tvVoltageValue")?.text =
            voltage?.let { "${"%.1f".format(it).replace('.', ',')} V" } ?: "— V"

        v<TextView>("tvOilTempValue")?.text = oilC?.let { "$it °C" } ?: "— °C"
        v<View>("cardOilTemp")?.let {
            DiagUiHelpers.applyThermalAccentToCard(
                it,
                DiagUiHelpers.oilColorForTemp(oilC, alertOilC, dark),
                dark
            )
        }

        if (fuelPct != null) {
            val liters = (fuelPct / 100.0) * 70.0
            v<TextView>("tvFuelTankValue")?.text =
                "${"%.1f".format(liters).replace('.', ',')} l (${fuelPct.toInt()}%)"
        } else {
            v<TextView>("tvFuelTankValue")?.text = "— l (—%)"
        }

        v<TextView>("tvIntakeTempValue")?.text = intakeC?.let { "$it °C" } ?: "— °C"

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
        tvDpfLastRegenDistance.text =
            lastDpfDistanceKm?.let { "Dystans od wypalania: $it km" } ?: "Dystans od wypalania: — km"
        updateDpfUi()

        val regenProg = if (isDpfRegenActive) computeRegenProgress(sootPct) else null
        notifierAndExport.updateLiveConnectionNotification(
            connected = isConnected,
            deviceLabel = selectedDeviceAddress ?: "ELM327",
            speedKmh = speedKmh,
            tripDistanceKm = tripController.tripDistanceKm,
            sootPercent = sootPct,
            regenProgress = regenProg
        )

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
            soundController.play(SoundEvent.HIGH_THRESHOLD)
            appendLog("ALERT: Płyn chłodniczy $coolantC °C (próg $alertCoolantC °C).")
        }

        if (oilC != null && oilC >= alertOilC && (nowMs - lastAlertOilMs) > cooldownMs) {
            lastAlertOilMs = nowMs
            soundController.play(SoundEvent.HIGH_THRESHOLD)
            appendLog("ALERT: Temp. oleju $oilC °C (próg $alertOilC °C).")
        }

        if (egtC != null && egtC >= alertEgtC && (nowMs - lastAlertEgtMs) > cooldownMs) {
            lastAlertEgtMs = nowMs
            soundController.play(SoundEvent.HIGH_THRESHOLD)
            appendLog("ALERT: EGT $egtC °C (próg $alertEgtC °C).")
        }

        if (voltage != null && voltage < alertVoltageMin && (nowMs - lastAlertVoltMs) > cooldownMs) {
            lastAlertVoltMs = nowMs
            soundController.play(SoundEvent.HIGH_THRESHOLD)
            appendLog(
                "ALERT: Niskie napięcie ${"%.1f".format(voltage).replace('.', ',')} V " +
                    "(< ${"%.1f".format(alertVoltageMin).replace('.', ',')} V)."
            )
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
        v<TextView>("tvConnectionStatus")?.apply {
            text = statusLabel
            setTextColor(Color.parseColor(if (connected) "#16A34A" else "#DC2626"))
        }
        v<Button>("btnConnectBt")?.text = if (connected) "Rozłącz" else "Połącz"
        v<Button>("btnScanModules")?.isEnabled = connected && !modulesScanner.isScanningModules

        notifierAndExport.updateLiveConnectionNotification(
            connected = connected,
            deviceLabel = selectedDeviceAddress ?: "ELM327",
            speedKmh = lastSpeedKmh,
            tripDistanceKm = tripController.tripDistanceKm,
            sootPercent = lastSootPercent,
            regenProgress = if (isDpfRegenActive) computeRegenProgress(lastSootPercent) else null
        )

        if (!connected) {
            notifierAndExport.cancelDpfNotification()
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
        val logView = v<TextView>("tvRawLog") ?: return
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val current = logView.text?.toString().orEmpty()
        val nextLine = "[$ts] $line"
        val combined = if (current.isBlank()) nextLine else "$current\n$nextLine"
        val lines = combined.lines()
        logView.text = if (lines.size > 120) lines.takeLast(120).joinToString("\n") else combined
    }
}
