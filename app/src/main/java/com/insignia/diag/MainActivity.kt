package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.insignia.diag.databinding.ActivityMainBinding
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private enum class ThemeMode {
        LIGHT, DARK, AUTO
    }

    private enum class SoundEvent {
        BT_CONNECTED,
        BT_DISCONNECTED,
        DPF_REGEN_START,
        HIGH_THRESHOLD,
        TRIP_SAVED
    }

    private enum class ChartMetric(val label: String, val unit: String, val accentHex: String) {
        SPEED("Prędkość", "km/h", "#3B82F6"),
        FUEL_100("Spalanie", "l/100", "#10B981"),
        FUEL_H("Spalanie/h", "l/h", "#F97316"),
        EGT("EGT", "°C", "#EF4444"),
        DPF("DPF", "%", "#0284C7"),
        BOOST("Doładowanie", "bar", "#06B6D4"),
        RAIL("Rail", "bar", "#F59E0B"),
        VOLTAGE("Napięcie", "V", "#8B5CF6")
    }

    private enum class MainTileId(
        val key: String,
        val defaultTitle: String,
        val defaultHint: String,
        val defaultVisible: Boolean
    ) {
        RPM("rpm", "Obroty silnika", "OBR./MIN ×1000: 0,0", true),
        SPEED("speed", "Prędkość", "KM/H", true),
        COOLANT("coolant", "🌡️ PŁYN CHŁODNICZY", "Norma pracy: 85–95 °C", true),
        BOOST("boost", "💨 DOŁADOWANIE TURBO", "MAP: — kPa · baro: —", true),
        VOLTAGE("voltage", "🔋 NAPIĘCIE / ALTERNATOR", "Akumulator / ładowanie", true),
        OIL_TEMP("oil_temp", "🛢️ TEMP. OLEJU", "Optymalna: 90–108 °C", true),
        FUEL_TANK("fuel_tank", "⛽ PALIWO W BAKU", "Zbiornik 70 l · PID 012F", true),
        IAT("iat", "🌬️ TEMP. W DOLOCIE", "Czujnik IAT · PID 010F", true),
        RAIL("rail", "⛽ CIŚNIENIE RAIL", "Listwa CR · PID 0123", false),
        EGR("egr", "♻️ ZAWÓR EGR", "Otwarcie · PID 012C", false),
        MAF("maf", "🌪️ PRZEPŁYW MAF", "Przepływomierz · PID 0110", false)
    }

    private data class SavedTrip(
        val timestamp: String,
        val distanceKm: Double,
        val fuelLiters: Double,
        val avgL100: Double,
        val durationSec: Long
    )

    private data class DpfRegenRecord(
        val startTimestamp: String,
        val endTimestamp: String,
        val durationSec: Long,
        val sootStart: Int?,
        val sootEnd: Int?,
        val maxEgtC: Int?,
        val regenDistanceKm: Int?,
        val statusNote: String
    )

    companion object {
        private const val CHANNEL_LIVE_ID = "insignia_live_status_channel"
        private const val CHANNEL_TRIP_ID = "insignia_trip_channel"
        private const val CHANNEL_DPF_ID = "insignia_dpf_channel"
        private const val NOTIF_ID_LIVE_STATUS = 1001
        private const val NOTIF_ID_DPF_REGEN = 2001
        private const val OIL_INTERVAL_MAX_KM = 30_000.0
        private const val INSIGNIA_TANK_LITERS = 70.0
        private var nextTripNotifId = 3000
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var elmManager: Elm327Manager
    private var selectedDevice: BluetoothDevice? = null
    private var lastSavedDeviceAddress: String? = null
    private var lastSavedDeviceName: String? = null
    private var isConnectedNow: Boolean = false

    private var autoRefreshJob: Job? = null
    private var themeWatcherJob: Job? = null
    private var reconnectWatchdogJob: Job? = null
    private var clockJob: Job? = null
    private var isDpfCheckRunning = false
    private var isSettingsExpanded = false
    private var isFuelTripGroupExpanded = true
    private var isOilGroupExpanded = false
    private var isDpfGroupExpanded = true
    private var isDiagGroupExpanded = false
    private var isChartGroupExpanded = true
    private var isBtTabExpanded = false
    private var isThemeTabExpanded = false
    private var isSoundTabExpanded = false
    private var themeMode: ThemeMode = ThemeMode.AUTO

    private var soundsEnabled: Boolean = true
    private var soundVolumePercent: Int = 85
    private var isUpdatingVolumeUi: Boolean = false

    private var alertSootThreshold: Int = 85
    private var alertCoolantThreshold: Int = 105
    private var alertOilThreshold: Int = 125
    private var alertEgtThreshold: Int = 680

    private var lastRttMs: Long? = null
    private var obdOkCount: Int = 0
    private var obdErrCount: Int = 0

    private var toneGenerator: ToneGenerator? = null
    private var wasRegenActive: Boolean = false
    private var regenStartSootPercent: Int? = null
    private var regenStartTimeMs: Long? = null
    private var activeRegenStartTimestamp: String? = null
    private var activeRegenMaxEgtC: Int? = null
    private var activeRegenDistanceKm: Int? = null
    private var lastRegenDistanceKm: Int? = null
    private var lastNotifiedRegenProgress: Int = -1
    private var lastSootPercent: Int? = null
    private var lastRegenProgress: Int? = null
    private var highThresholdAlerted: Boolean = false
    private val dpfRegenHistory = mutableListOf<DpfRegenRecord>()

    private val chartSeries = mutableMapOf<ChartMetric, ArrayDeque<Float>>().apply {
        ChartMetric.entries.forEach { put(it, ArrayDeque()) }
    }
    private var selectedChartMetric: ChartMetric = ChartMetric.SPEED

    private lateinit var tvCornerClock: TextView
    private lateinit var backdropView: TelemetryBackdropView
    private lateinit var chartGroupToggleBtn: Button
    private lateinit var chartGroupPanel: LinearLayout
    private lateinit var tvChartStatsHeader: TextView
    private lateinit var telemetryChartView: TelemetryChartView
    private val chartMetricButtons = mutableMapOf<ChartMetric, Button>()

    // Kontener i kafelki sekcji głównej (zarządzane przez układ użytkownika)
    private lateinit var mainTilesHost: LinearLayout
    private lateinit var cardMainFuelTank: LinearLayout
    private lateinit var tvMainFuelTankTitle: TextView
    private lateinit var tvMainFuelTankValue: TextView
    private lateinit var tvMainFuelTankHint: TextView

    private lateinit var cardMainIat: LinearLayout
    private lateinit var tvMainIatTitle: TextView
    private lateinit var tvMainIatValue: TextView
    private lateinit var tvMainIatHint: TextView

    private lateinit var cardMainRail: LinearLayout
    private lateinit var tvMainRailTitle: TextView
    private lateinit var tvMainRailValue: TextView
    private lateinit var tvMainRailHint: TextView

    private lateinit var cardMainEgr: LinearLayout
    private lateinit var tvMainEgrTitle: TextView
    private lateinit var tvMainEgrValue: TextView
    private lateinit var tvMainEgrHint: TextView

    private lateinit var cardMainMaf: LinearLayout
    private lateinit var tvMainMafTitle: TextView
    private lateinit var tvMainMafValue: TextView
    private lateinit var tvMainMafHint: TextView

    private val mainTileViews = mutableMapOf<MainTileId, View>()
    private val activeMainTiles = mutableListOf<MainTileId>()
    private val customMainTileTitles = mutableMapOf<MainTileId, String>()
    private val customMainTileHints = mutableMapOf<MainTileId, String>()

    private var lastRpm: Double? = null
    private var lastSpeed: Int? = null
    private var lastBaroKpa: Int? = null
    private var lastMafGs: Double? = null
    private var lastCoolantC: Int? = null
    private var lastOilTempC: Int? = null
    private var lastOilSourceLabel: String = "Oczekiwanie na odczyt"
    private var lastFuelLevelPercent: Int? = null

    private var lastRailPressureBar: Int? = null
    private var lastEgrPercent: Int? = null
    private var lastIatTempC: Int? = null
    private var minCrankVoltage: Double? = null
    private var lastScannedDtcCodes: List<String> = emptyList()
    private var lastDtcSummary: String = "Brak odczytu DTC (dotknij „Skanuj DTC”)"

    private var ecuOilRemainingPercent: Int? = null
    private var ecuOilUsedPercent: Int? = null
    private var ecuOilDidSource: String? = null
    private var pendingOilRemainingSample: Int? = null

    private var lastEstimatedGear: String? = null
    private var gearStableCount: Int = 0

    private lateinit var fuelTripGroupToggleBtn: Button

    private lateinit var oilGroupToggleBtn: Button
    private lateinit var oilGroupPanel: LinearLayout
    private lateinit var tvOilMileageTitle: TextView
    private lateinit var tvOilMileagePercent: TextView
    private lateinit var tvOilMileageValue: TextView
    private lateinit var oilProgressBar: DpfBarView
    private lateinit var tvOilScaleMin: TextView
    private lateinit var tvOilScaleMax: TextView
    private lateinit var oilTempBox: LinearLayout
    private lateinit var tvOilTempCardTitle: TextView
    private lateinit var tvOilTempCardValue: TextView
    private lateinit var tvOilTempCardHint: TextView

    private lateinit var dpfGroupToggleBtn: Button
    private lateinit var dpfGroupContent: LinearLayout
    private lateinit var tvDpfStatsSummary: TextView
    private lateinit var btnShowDpfRegenHistory: Button

    private lateinit var diagGroupToggleBtn: Button
    private lateinit var diagGroupPanel: LinearLayout
    private lateinit var tvDiagRailValue: TextView
    private lateinit var tvDiagEgrIatValue: TextView
    private lateinit var tvDiagCrankVoltValue: TextView
    private lateinit var tvDiagElmQualityValue: TextView
    private lateinit var tvDiagDtcValue: TextView
    private lateinit var btnScanDtc: Button
    private lateinit var btnClearDtc: Button

    private lateinit var tvFuelFactorLabel: TextView
    private lateinit var seekBarFuelFactor: SeekBar
    private lateinit var btnExportCsv: Button
    private lateinit var tvThresholdsSummary: TextView
    private lateinit var btnEditThresholds: Button

    private var dieselMafFuelFactor: Double = 0.31

    private var isEngineRunning = false
    private var tripStartElapsedMs: Long? = null
    private var lastSampleElapsedMs: Long? = null
    private var tripDistanceKm: Double = 0.0
    private var tripFuelLiters: Double = 0.0
    private var tripElapsedSec: Long = 0L
    private var isTripHistoryExpanded: Boolean = false
    private val tripHistory = mutableListOf<SavedTrip>()

    private val prefs by lazy {
        getSharedPreferences("insignia_diag_prefs", Context.MODE_PRIVATE)
    }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions.values.all { it }
            if (granted) {
                showBluetoothDevicePicker()
            } else {
                appendLog("Brak uprawnień Bluetooth.")
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                updateLiveConnectionNotification()
            } else {
                appendLog("Powiadomienia systemowe wyłączone w uprawnieniach.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tvAppTitle.text = "Insignia Diag"
        binding.tvDpfStatusHint.visibility = View.GONE
        binding.cardDpfWarning.visibility = View.GONE
        binding.tvInstantFuelTitle.text = "🔥 SPALANIE CHWILOWE"

        setupMainTilesSystem()
        buildFuelTripTabView()
        buildDpfGroupViews()
        loadDpfRegenHistory()
        buildDpfStatsUi()
        buildOilGroupViews()
        buildDiagGroupViews()
        buildLiveChartsUi()
        buildBackdropAndCornerClock()
        enhanceSettingsWithCalibrationAndThresholds()
        applyBiggerTypographyAndIcons()

        createNotificationChannels()
        requestNotificationsPermissionIfNeeded()

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        elmManager = Elm327Manager(bluetoothManager?.adapter)

        loadSavedDevice()
        loadThemeMode()
        loadSoundSettings()
        loadCalibrationAndThresholds()
        rebuildToneGenerator()

        binding.gaugeRpm.configure(min = 0f, max = 5000f, activeHex = "#111827", dangerZone = true)
        binding.gaugeSpeed.configure(min = 0f, max = 240f, activeHex = "#2563EB", dangerZone = false)
        updateDpfUi(
            sootPercent = null,
            statusByte = null,
            regenDistanceKm = null,
            egtTempC = null
        )

        loadTripHistory()
        renderTripHistory()
        updateTripUi()
        updateMainExtraCardsUi()
        updateFuelTripGroupState(animated = false)
        updateOilGroupUi(animated = false)
        updateDpfGroupState(animated = false)
        updateDpfStatsUi()
        updateDiagGroupState(animated = false)
        updateDiagGroupUi()
        updateLiveChartsUi(animated = false)
        updateCalibrationAndThresholdsUi()
        updateConnectionUi()
        updateLiveConnectionNotification()
        updateHomeWidgets()
        applyThemeNow()

        binding.btnToggleSettings.setOnClickListener {
            isSettingsExpanded = !isSettingsExpanded
            setPanelVisibilityAnimated(binding.layoutSettingsPanel, isSettingsExpanded)
            binding.btnToggleSettings.text =
                if (isSettingsExpanded) "⚙️ Ustawienia ▲" else "⚙️ Ustawienia ▼"
        }

        binding.btnToggleBtTab.setOnClickListener {
            isBtTabExpanded = !isBtTabExpanded
            setPanelVisibilityAnimated(binding.layoutBtOptions, isBtTabExpanded)
            binding.tvBtTabArrow.text = if (isBtTabExpanded) "▲" else "▼"
        }

        binding.btnToggleThemeTab.setOnClickListener {
            isThemeTabExpanded = !isThemeTabExpanded
            setPanelVisibilityAnimated(binding.layoutThemeOptions, isThemeTabExpanded)
            binding.tvThemeTabArrow.text = if (isThemeTabExpanded) "▲" else "▼"
        }

        binding.btnToggleSoundTab.setOnClickListener {
            isSoundTabExpanded = !isSoundTabExpanded
            setPanelVisibilityAnimated(binding.layoutSoundOptions, isSoundTabExpanded)
            binding.tvSoundTabArrow.text = if (isSoundTabExpanded) "▲" else "▼"
        }

        binding.btnSoundMute.setOnClickListener {
            setSoundEnabledState(enabled = false, playFeedback = false)
            appendLog("Dźwięk wyciszony.")
        }

        binding.btnSoundUnmute.setOnClickListener {
            if (soundVolumePercent <= 0) {
                soundVolumePercent = 75
            }
            setSoundEnabledState(enabled = true, playFeedback = true)
            appendLog("Dźwięk włączony (${soundVolumePercent}%).")
        }

        binding.seekBarSoundVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isUpdatingVolumeUi) return
                soundVolumePercent = progress.coerceIn(0, 100)
                if (fromUser) {
                    if (soundVolumePercent == 0) {
                        soundsEnabled = false
                    } else if (!soundsEnabled) {
                        soundsEnabled = true
                    }
                    rebuildToneGenerator()
                    saveSoundSettings()
                    updateSoundUi()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (soundsEnabled && soundVolumePercent > 0) {
                    playSound(SoundEvent.TRIP_SAVED)
                }
                appendLog(
                    if (soundsEnabled && soundVolumePercent > 0) {
                        "Głośność dźwięków: ${soundVolumePercent}%."
                    } else {
                        "Dźwięk wyciszony."
                    }
                )
            }
        })

        binding.btnConnect.setOnClickListener {
            ensurePermissionsAndPickDevice()
        }

        binding.tvSelectedDevice.setOnClickListener {
            ensurePermissionsAndPickDevice()
        }

        binding.btnQuickLastDevice.setOnClickListener {
            connectToLastSavedDevice()
        }

        binding.btnDisconnect.setOnClickListener {
            stopAutoRefresh()
            finalizeCurrentTripIfNeeded("rozłączenie BT")
            if (wasRegenActive) {
                recordCompletedDpfRegen(
                    endSootPercent = lastSootPercent,
                    egtTempC = null,
                    nowMs = System.currentTimeMillis(),
                    statusNote = "Rozłączono BT"
                )
            }
            elmManager.disconnect()
            isConnectedNow = false
            wasRegenActive = false
            regenStartSootPercent = null
            regenStartTimeMs = null
            activeRegenStartTimestamp = null
            activeRegenMaxEgtC = null
            activeRegenDistanceKm = null
            lastNotifiedRegenProgress = -1
            lastRegenProgress = null
            cancelDpfNotification()
            highThresholdAlerted = false
            updateConnectionUi()
            updateLiveConnectionNotification()
            updateHomeWidgets()
            playSound(SoundEvent.BT_DISCONNECTED)
            appendLog("Rozłączono.")
        }

        binding.btnCycleTheme.setOnClickListener {
            themeMode = when (themeMode) {
                ThemeMode.AUTO -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.DARK
                ThemeMode.DARK -> ThemeMode.AUTO
            }
            saveThemeMode()
            applyThemeNow()
        }

        binding.btnThemeLight.setOnClickListener {
            themeMode = ThemeMode.LIGHT
            saveThemeMode()
            applyThemeNow()
        }

        binding.btnThemeDark.setOnClickListener {
            themeMode = ThemeMode.DARK
            saveThemeMode()
            applyThemeNow()
        }

        binding.btnThemeAuto.setOnClickListener {
            themeMode = ThemeMode.AUTO
            saveThemeMode()
            applyThemeNow()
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

        binding.cardDpfRegen.setOnClickListener {
            appendLog("Regeneracja DPF: trwa automatycznie po spełnieniu warunków (temp. spalin ~580–650°C). Nie gaś silnika w trakcie wypalania.")
        }

        binding.btnSaveTrip.setOnClickListener {
            saveCurrentTripManual()
        }

        binding.btnResetTrip.setOnClickListener {
            resetCurrentTrip()
            appendLog("Wyzerowano licznik bieżącej trasy.")
        }

        binding.btnToggleTripHistory.setOnClickListener {
            isTripHistoryExpanded = !isTripHistoryExpanded
            setPanelVisibilityAnimated(binding.layoutTripHistoryContainer, isTripHistoryExpanded)
            binding.tvTripHistoryToggleLabel.text =
                if (isTripHistoryExpanded) "Ukryj ▲" else "Pokaż ▼"
        }

        binding.btnClearTripHistory.setOnClickListener {
            confirmAndClearTripHistory()
        }

        startThemeWatcher()
        startReconnectWatchdog()
        startCornerClock()
        runSplashLoadingAnimation()
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateLiveConnectionNotification()
        updateHomeWidgets()
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    // --- Etap 1: Konfigurowalne kafelki sekcji głównej (długie przytrzymanie) ---

    private fun makeSmallMainCard(
        emojiTitle: String,
        initialValue: String,
        initialHint: String,
        onClick: () -> Unit
    ): Triple<LinearLayout, TextView, Pair<TextView, TextView>> {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onClick() }
        }

        val titleTv = TextView(this).apply {
            text = emojiTitle
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
        }

        val valueTv = TextView(this).apply {
            text = initialValue
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }

        val hintTv = TextView(this).apply {
            text = initialHint
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        card.addView(titleTv)
        card.addView(valueTv)
        card.addView(hintTv)
        return Triple(card, titleTv, valueTv to hintTv)
    }

    private fun setupMainTilesSystem() {
        val rpmRow = binding.cardRpm.parent as? ViewGroup
        val coolantRow = binding.cardCoolant.parent as? ViewGroup
        val voltageRow = binding.cardVoltage.parent as? ViewGroup
        val mainContainer = rpmRow?.parent as? ViewGroup ?: return
        val insertIdx = mainContainer.indexOfChild(rpmRow).coerceAtLeast(0)

        rpmRow.removeView(binding.cardRpm)
        rpmRow.removeView(binding.cardSpeed)
        coolantRow?.removeView(binding.cardCoolant)
        coolantRow?.removeView(binding.cardBoost)
        voltageRow?.removeView(binding.cardVoltage)
        voltageRow?.removeView(binding.cardOilTemp)

        mainContainer.removeView(rpmRow)
        if (coolantRow != null && coolantRow.parent == mainContainer) {
            mainContainer.removeView(coolantRow)
        }
        if (voltageRow != null && voltageRow.parent == mainContainer) {
            mainContainer.removeView(voltageRow)
        }

        mainTilesHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        mainContainer.addView(mainTilesHost, insertIdx)

        val fuelParts = makeSmallMainCard(
            emojiTitle = MainTileId.FUEL_TANK.defaultTitle,
            initialValue = "— l (—%)",
            initialHint = MainTileId.FUEL_TANK.defaultHint
        ) {
            lifecycleScope.launch { fetchFuelTankLevelNow() }
        }
        cardMainFuelTank = fuelParts.first
        tvMainFuelTankTitle = fuelParts.second
        tvMainFuelTankValue = fuelParts.third.first
        tvMainFuelTankHint = fuelParts.third.second

        val iatParts = makeSmallMainCard(
            emojiTitle = MainTileId.IAT.defaultTitle,
            initialValue = "— °C",
            initialHint = MainTileId.IAT.defaultHint
        ) {
            lifecycleScope.launch { fetchDiagSensorsNow() }
        }
        cardMainIat = iatParts.first
        tvMainIatTitle = iatParts.second
        tvMainIatValue = iatParts.third.first
        tvMainIatHint = iatParts.third.second

        val railParts = makeSmallMainCard(
            emojiTitle = MainTileId.RAIL.defaultTitle,
            initialValue = "— bar",
            initialHint = MainTileId.RAIL.defaultHint
        ) {
            lifecycleScope.launch { fetchDiagSensorsNow() }
        }
        cardMainRail = railParts.first
        tvMainRailTitle = railParts.second
        tvMainRailValue = railParts.third.first
        tvMainRailHint = railParts.third.second

        val egrParts = makeSmallMainCard(
            emojiTitle = MainTileId.EGR.defaultTitle,
            initialValue = "—%",
            initialHint = MainTileId.EGR.defaultHint
        ) {
            lifecycleScope.launch { fetchDiagSensorsNow() }
        }
        cardMainEgr = egrParts.first
        tvMainEgrTitle = egrParts.second
        tvMainEgrValue = egrParts.third.first
        tvMainEgrHint = egrParts.third.second

        val mafParts = makeSmallMainCard(
            emojiTitle = MainTileId.MAF.defaultTitle,
            initialValue = "— g/s",
            initialHint = MainTileId.MAF.defaultHint
        ) {
            lifecycleScope.launch { fetchMafAndUpdateTripNow() }
        }
        cardMainMaf = mafParts.first
        tvMainMafTitle = mafParts.second
        tvMainMafValue = mafParts.third.first
        tvMainMafHint = mafParts.third.second

        mainTileViews[MainTileId.RPM] = binding.cardRpm
        mainTileViews[MainTileId.SPEED] = binding.cardSpeed
        mainTileViews[MainTileId.COOLANT] = binding.cardCoolant
        mainTileViews[MainTileId.BOOST] = binding.cardBoost
        mainTileViews[MainTileId.VOLTAGE] = binding.cardVoltage
        mainTileViews[MainTileId.OIL_TEMP] = binding.cardOilTemp
        mainTileViews[MainTileId.FUEL_TANK] = cardMainFuelTank
        mainTileViews[MainTileId.IAT] = cardMainIat
        mainTileViews[MainTileId.RAIL] = cardMainRail
        mainTileViews[MainTileId.EGR] = cardMainEgr
        mainTileViews[MainTileId.MAF] = cardMainMaf

        mainTileViews.forEach { (tileId, cardView) ->
            cardView.isLongClickable = true
            cardView.setOnLongClickListener {
                showMainTileActionDialog(tileId)
                true
            }
        }

        loadMainTilesConfig()
        applyCustomLabelsToMainTiles()
        rebuildMainTilesGrid()
    }

    private fun loadMainTilesConfig() {
        activeMainTiles.clear()
        customMainTileTitles.clear()
        customMainTileHints.clear()

        val savedOrder = prefs.getString("main_tiles_order", null)
        if (!savedOrder.isNullOrBlank()) {
            savedOrder.split(",")
                .mapNotNull { key -> MainTileId.entries.firstOrNull { it.key == key.trim() } }
                .distinct()
                .forEach { activeMainTiles.add(it) }
        }

        if (activeMainTiles.isEmpty()) {
            MainTileId.entries.filter { it.defaultVisible }.forEach { activeMainTiles.add(it) }
        }

        MainTileId.entries.forEach { id ->
            val t = prefs.getString("main_tile_title_${id.key}", null)
            if (!t.isNullOrBlank()) {
                customMainTileTitles[id] = t
            }
            val h = prefs.getString("main_tile_hint_${id.key}", null)
            if (!h.isNullOrBlank()) {
                customMainTileHints[id] = h
            }
        }
    }

    private fun saveMainTilesConfig() {
        val editor = prefs.edit()
        editor.putString("main_tiles_order", activeMainTiles.joinToString(",") { it.key })
        MainTileId.entries.forEach { id ->
            val t = customMainTileTitles[id]
            if (t.isNullOrBlank()) editor.remove("main_tile_title_${id.key}")
            else editor.putString("main_tile_title_${id.key}", t)

            val h = customMainTileHints[id]
            if (h.isNullOrBlank()) editor.remove("main_tile_hint_${id.key}")
            else editor.putString("main_tile_hint_${id.key}", h)
        }
        editor.apply()
    }

    private fun getEffectiveTileTitle(id: MainTileId): String {
        return customMainTileTitles[id]?.takeIf { it.isNotBlank() } ?: id.defaultTitle
    }

    private fun getEffectiveTileHint(id: MainTileId): String {
        return customMainTileHints[id]?.takeIf { it.isNotBlank() } ?: id.defaultHint
    }

    private fun applyCustomLabelsToMainTiles() {
        binding.tvRpmLabel.text = getEffectiveTileTitle(MainTileId.RPM)
        customMainTileHints[MainTileId.RPM]?.let { binding.tvRpmSub.text = it }

        binding.tvSpeedLabel.text = getEffectiveTileTitle(MainTileId.SPEED)
        customMainTileHints[MainTileId.SPEED]?.let { binding.tvSpeedUnit.text = it }

        binding.tvCoolantTitle.text = getEffectiveTileTitle(MainTileId.COOLANT)
        binding.tvCoolantHint.text = getEffectiveTileHint(MainTileId.COOLANT)

        binding.tvBoostTitle.text = getEffectiveTileTitle(MainTileId.BOOST)
        customMainTileHints[MainTileId.BOOST]?.let { binding.tvMapInfo.text = it }

        binding.tvVoltageTitle.text = getEffectiveTileTitle(MainTileId.VOLTAGE)
        binding.tvVoltageHint.text = getEffectiveTileHint(MainTileId.VOLTAGE)

        binding.tvOilTempTitle.text = getEffectiveTileTitle(MainTileId.OIL_TEMP)
        binding.tvOilTempHint.text = getEffectiveTileHint(MainTileId.OIL_TEMP)

        if (::tvMainFuelTankTitle.isInitialized) {
            tvMainFuelTankTitle.text = getEffectiveTileTitle(MainTileId.FUEL_TANK)
            tvMainFuelTankHint.text = getEffectiveTileHint(MainTileId.FUEL_TANK)
        }
        if (::tvMainIatTitle.isInitialized) {
            tvMainIatTitle.text = getEffectiveTileTitle(MainTileId.IAT)
            tvMainIatHint.text = getEffectiveTileHint(MainTileId.IAT)
        }
        if (::tvMainRailTitle.isInitialized) {
            tvMainRailTitle.text = getEffectiveTileTitle(MainTileId.RAIL)
            tvMainRailHint.text = getEffectiveTileHint(MainTileId.RAIL)
        }
        if (::tvMainEgrTitle.isInitialized) {
            tvMainEgrTitle.text = getEffectiveTileTitle(MainTileId.EGR)
            tvMainEgrHint.text = getEffectiveTileHint(MainTileId.EGR)
        }
        if (::tvMainMafTitle.isInitialized) {
            tvMainMafTitle.text = getEffectiveTileTitle(MainTileId.MAF)
            tvMainMafHint.text = getEffectiveTileHint(MainTileId.MAF)
        }
    }

    private fun rebuildMainTilesGrid() {
        if (!::mainTilesHost.isInitialized) return
        val density = resources.displayMetrics.density
        val gap = (10 * density).toInt()
        val halfGap = (5 * density).toInt()

        mainTileViews.values.forEach { v ->
            (v.parent as? ViewGroup)?.removeView(v)
        }
        mainTilesHost.removeAllViews()

        val rows = activeMainTiles.chunked(2)
        rows.forEach { pair ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = gap
                }
            }

            pair.forEachIndexed { idx, tileId ->
                val card = mainTileViews[tileId] ?: return@forEachIndexed
                card.visibility = View.VISIBLE
                card.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    if (pair.size == 2) {
                        if (idx == 0) rightMargin = halfGap else leftMargin = halfGap
                    }
                }
                rowLayout.addView(card)
            }

            mainTilesHost.addView(rowLayout)
        }
    }

    private fun showMainTileActionDialog(tileId: MainTileId) {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🧩 Kafelek: ${getEffectiveTileTitle(tileId)}"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val subTv = TextView(this).apply {
            text = "Sekcja główna · Pozycja ${activeMainTiles.indexOf(tileId) + 1} z ${activeMainTiles.size}"
            textSize = 12.5f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (3 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }
        box.addView(titleTv)
        box.addView(subTv)

        var dialogRef: AlertDialog? = null

        fun addActionButton(label: String, accentBg: Int? = null, textColor: Int = textPrimary, onClick: () -> Unit) {
            val btn = Button(this).apply {
                text = label
                textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setAllCaps(false)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textColor)
                backgroundTintList = null
                setPadding((14 * density).toInt(), (11 * density).toInt(), (14 * density).toInt(), (11 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                setOnClickListener {
                    dialogRef?.dismiss()
                    onClick()
                }
            }
            styleRoundedCard(
                btn,
                fillColor = accentBg ?: rowBg,
                strokeColor = accentBg ?: rowStroke,
                radiusDp = 12f
            )
            box.addView(btn)
        }

        addActionButton("⇄ Zamień miejscami z innym kafelkiem") {
            showSwapMainTileDialog(tileId)
        }

        addActionButton("✏️ Edytuj nazwę i opis kafelka") {
            showEditMainTileDialog(tileId)
        }

        val hiddenTiles = MainTileId.entries.filter { !activeMainTiles.contains(it) }
        if (hiddenTiles.isNotEmpty()) {
            addActionButton("➕ Dodaj kafelek (${hiddenTiles.size} dostępnych)") {
                showAddMainTileDialog(insertAfter = tileId)
            }
        }

        if (activeMainTiles.size > 1) {
            addActionButton(
                label = "🗑️ Ukryj / usuń ten kafelek z ekranu",
                accentBg = Color.parseColor(if (dark) "#3F151D" else "#FEE2E2"),
                textColor = Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
            ) {
                activeMainTiles.remove(tileId)
                saveMainTilesConfig()
                rebuildMainTilesGrid()
                appendLog("Ukryto kafelek: ${getEffectiveTileTitle(tileId)}")
            }
        }

        addActionButton("↺ Przywróć domyślny układ sekcji głównej") {
            activeMainTiles.clear()
            MainTileId.entries.filter { it.defaultVisible }.forEach { activeMainTiles.add(it) }
            customMainTileTitles.clear()
            customMainTileHints.clear()
            saveMainTilesConfig()
            applyCustomLabelsToMainTiles()
            rebuildMainTilesGrid()
            applyThemeNow()
            appendLog("Przywrócono domyślny układ sekcji głównej.")
        }

        val closeBtn = Button(this).apply {
            text = "Anuluj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textSecondary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (2 * density).toInt() }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            closeBtn,
            fillColor = Color.parseColor(if (dark) "#1E293B" else "#F1F5F9"),
            strokeColor = rowStroke,
            radiusDp = 12f
        )
        box.addView(closeBtn)

        dialogRef = showStyledCardDialog(box)
    }

    private fun showSwapMainTileDialog(sourceTile: MainTileId) {
        val candidates = activeMainTiles.filter { it != sourceTile }
        if (candidates.isEmpty()) return

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "⇄ Zamień „${getEffectiveTileTitle(sourceTile)}” z:"
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * density).toInt() }
        }
        box.addView(titleTv)

        var dialogRef: AlertDialog? = null

        candidates.forEach { targetTile ->
            val pos = activeMainTiles.indexOf(targetTile) + 1
            val btn = Button(this).apply {
                text = "#$pos · ${getEffectiveTileTitle(targetTile)}"
                textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setAllCaps(false)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textPrimary)
                backgroundTintList = null
                setPadding((14 * density).toInt(), (11 * density).toInt(), (14 * density).toInt(), (11 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                setOnClickListener {
                    val idxA = activeMainTiles.indexOf(sourceTile)
                    val idxB = activeMainTiles.indexOf(targetTile)
                    if (idxA != -1 && idxB != -1) {
                        activeMainTiles[idxA] = targetTile
                        activeMainTiles[idxB] = sourceTile
                        saveMainTilesConfig()
                        rebuildMainTilesGrid()
                        appendLog("Zamieniono miejscami: ${getEffectiveTileTitle(sourceTile)} ↔ ${getEffectiveTileTitle(targetTile)}")
                    }
                    dialogRef?.dismiss()
                }
            }
            styleRoundedCard(btn, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            box.addView(btn)
        }

        scroll.addView(box)
        dialogRef = showStyledCardDialog(scroll)
    }

    private fun showEditMainTileDialog(tileId: MainTileId) {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val inputBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val inputStroke = Color.parseColor(if (dark) "#3B4D6B" else "#CBD5E1")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "✏️ Edycja kafelka"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }
        box.addView(titleTv)

        val lblTitle = TextView(this).apply {
            text = "Nazwa kafelka"
            textSize = 12.5f
            setTextColor(textSecondary)
        }
        val etTitle = EditText(this).apply {
            setText(getEffectiveTileTitle(tileId))
            setTextColor(textPrimary)
            textSize = 14.5f
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (10 * density).toInt()
            }
        }
        styleRoundedCard(etTitle, fillColor = inputBg, strokeColor = inputStroke, radiusDp = 12f)

        val lblHint = TextView(this).apply {
            text = "Opis / norma pod wartością"
            textSize = 12.5f
            setTextColor(textSecondary)
        }
        val etHint = EditText(this).apply {
            setText(getEffectiveTileHint(tileId))
            setTextColor(textPrimary)
            textSize = 14f
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }
        styleRoundedCard(etHint, fillColor = inputBg, strokeColor = inputStroke, radiusDp = 12f)

        box.addView(lblTitle)
        box.addView(etTitle)
        box.addView(lblHint)
        box.addView(etHint)

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val resetBtn = Button(this).apply {
            text = "Domyślne"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener {
                customMainTileTitles.remove(tileId)
                customMainTileHints.remove(tileId)
                saveMainTilesConfig()
                applyCustomLabelsToMainTiles()
                updateMainExtraCardsUi()
                appendLog("Przywrócono domyślne napisy dla: ${tileId.defaultTitle}")
                dialogRef?.dismiss()
            }
        }
        styleRoundedCard(
            resetBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = inputStroke,
            radiusDp = 12f
        )

        val saveBtn = Button(this).apply {
            text = "✓ Zapisz"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6 * density).toInt()
            }
            setOnClickListener {
                val newTitle = etTitle.text.toString().trim()
                val newHint = etHint.text.toString().trim()
                if (newTitle.isNotEmpty() && newTitle != tileId.defaultTitle) {
                    customMainTileTitles[tileId] = newTitle
                } else {
                    customMainTileTitles.remove(tileId)
                }
                if (newHint.isNotEmpty() && newHint != tileId.defaultHint) {
                    customMainTileHints[tileId] = newHint
                } else {
                    customMainTileHints.remove(tileId)
                }
                saveMainTilesConfig()
                applyCustomLabelsToMainTiles()
                updateMainExtraCardsUi()
                appendLog("Zapisano ustawienia kafelka: ${getEffectiveTileTitle(tileId)}")
                dialogRef?.dismiss()
            }
        }
        styleRoundedCard(
            saveBtn,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        btnRow.addView(resetBtn)
        btnRow.addView(saveBtn)
        box.addView(btnRow)

        dialogRef = showStyledCardDialog(box)
    }

    private fun showAddMainTileDialog(insertAfter: MainTileId) {
        val available = MainTileId.entries.filter { !activeMainTiles.contains(it) }
        if (available.isEmpty()) return

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "➕ Dodaj kafelek do sekcji głównej"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * density).toInt() }
        }
        box.addView(titleTv)

        var dialogRef: AlertDialog? = null

        available.forEach { newTile ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                setOnClickListener {
                    val anchorIdx = activeMainTiles.indexOf(insertAfter)
                    if (anchorIdx != -1 && anchorIdx + 1 <= activeMainTiles.size) {
                        activeMainTiles.add(anchorIdx + 1, newTile)
                    } else {
                        activeMainTiles.add(newTile)
                    }
                    saveMainTilesConfig()
                    applyCustomLabelsToMainTiles()
                    rebuildMainTilesGrid()
                    applyThemeNow()
                    appendLog("Dodano kafelek: ${getEffectiveTileTitle(newTile)}")
                    dialogRef?.dismiss()
                }
            }
            styleRoundedCard(row, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)

            val tTv = TextView(this).apply {
                text = getEffectiveTileTitle(newTile)
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textPrimary)
            }
            val hTv = TextView(this).apply {
                text = getEffectiveTileHint(newTile)
                textSize = 12f
                setTextColor(textSecondary)
            }
            row.addView(tTv)
            row.addView(hTv)
            box.addView(row)
        }

        dialogRef = showStyledCardDialog(box)
    }

    private fun updateMainExtraCardsUi() {
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")

        if (::tvMainFuelTankValue.isInitialized) {
            val pct = lastFuelLevelPercent
            if (pct != null) {
                val liters = (pct / 100.0) * INSIGNIA_TANK_LITERS
                tvMainFuelTankValue.text = "${"%.1f".format(liters).replace('.', ',')} l ($pct%)"
                tvMainFuelTankValue.setTextColor(
                    when {
                        pct <= 12 -> Color.parseColor("#DC2626")
                        pct <= 22 -> Color.parseColor("#EA580C")
                        else -> primary
                    }
                )
                tvMainFuelTankHint.text = customMainTileHints[MainTileId.FUEL_TANK] ?: "Pozostało w baku (70 l)"
            } else {
                tvMainFuelTankValue.text = "— l (—%)"
                tvMainFuelTankValue.setTextColor(primary)
                tvMainFuelTankHint.text = getEffectiveTileHint(MainTileId.FUEL_TANK)
            }
        }

        if (::tvMainIatValue.isInitialized) {
            val iat = lastIatTempC
            if (iat != null) {
                tvMainIatValue.text = "$iat °C"
                tvMainIatValue.setTextColor(
                    when {
                        iat >= 55 -> Color.parseColor("#EA580C")
                        iat <= 0 -> Color.parseColor(if (dark) "#60A5FA" else "#2563EB")
                        else -> primary
                    }
                )
                tvMainIatHint.text = customMainTileHints[MainTileId.IAT] ?: "Powietrze za intercoolerem"
            } else {
                tvMainIatValue.text = "— °C"
                tvMainIatValue.setTextColor(primary)
                tvMainIatHint.text = getEffectiveTileHint(MainTileId.IAT)
            }
        }

        if (::tvMainRailValue.isInitialized) {
            val rail = lastRailPressureBar
            tvMainRailValue.text = rail?.let { "$it bar" } ?: "— bar"
            tvMainRailValue.setTextColor(primary)
            tvMainRailHint.text = getEffectiveTileHint(MainTileId.RAIL)
        }

        if (::tvMainEgrValue.isInitialized) {
            val egr = lastEgrPercent
            tvMainEgrValue.text = egr?.let { "$it%" } ?: "—%"
            tvMainEgrValue.setTextColor(primary)
            tvMainEgrHint.text = getEffectiveTileHint(MainTileId.EGR)
        }

        if (::tvMainMafValue.isInitialized) {
            val maf = lastMafGs
            tvMainMafValue.text = maf?.let { "${"%.1f".format(it).replace('.', ',')} g/s" } ?: "— g/s"
            tvMainMafValue.setTextColor(primary)
            tvMainMafHint.text = getEffectiveTileHint(MainTileId.MAF)
        }
    }

    // --- Dynamiczne kolory temperatur płynu chłodniczego i oleju ---

    private fun coolantColorForTemp(tempC: Int?, dark: Boolean): Int {
        if (tempC == null) {
            return Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        }
        val warmThreshold = (alertCoolantThreshold - 5).coerceAtLeast(90)
        return when {
            tempC >= alertCoolantThreshold -> Color.parseColor(if (dark) "#F87171" else "#DC2626")
            tempC >= warmThreshold -> Color.parseColor(if (dark) "#FB923C" else "#EA580C")
            tempC >= 75 -> Color.parseColor(if (dark) "#4ADE80" else "#15803D")
            else -> Color.parseColor(if (dark) "#60A5FA" else "#2563EB")
        }
    }

    private fun oilColorForTemp(tempC: Int?, dark: Boolean): Int {
        if (tempC == null) {
            return Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        }
        val warmThreshold = alertOilThreshold.coerceAtMost(125)
        return when {
            tempC >= warmThreshold -> Color.parseColor(if (dark) "#F87171" else "#DC2626")
            tempC >= 110 -> Color.parseColor(if (dark) "#FB923C" else "#EA580C")
            tempC >= 70 -> Color.parseColor(if (dark) "#4ADE80" else "#15803D")
            else -> Color.parseColor(if (dark) "#60A5FA" else "#2563EB")
        }
    }

    private fun applyThermalAccentToCard(card: View, accentColor: Int?, dark: Boolean) {
        val bgCard = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val neutralStroke = Color.parseColor(if (dark) "#263248" else "#E5E7EB")
        val stroke = if (accentColor != null) {
            Color.argb(175, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        } else {
            neutralStroke
        }
        styleRoundedCard(card, fillColor = bgCard, strokeColor = stroke)
    }

    private fun refreshThermalIndicatorsUi() {
        val dark = resolveDarkTheme()
        val coolantCol = coolantColorForTemp(lastCoolantC, dark)
        val oilCol = oilColorForTemp(lastOilTempC, dark)

        binding.tvCoolantValue.setTextColor(coolantCol)
        applyThermalAccentToCard(
            card = binding.cardCoolant,
            accentColor = if (lastCoolantC != null) coolantCol else null,
            dark = dark
        )

        binding.tvOilTempValue.setTextColor(oilCol)
        applyThermalAccentToCard(
            card = binding.cardOilTemp,
            accentColor = if (lastOilTempC != null) oilCol else null,
            dark = dark
        )

        if (::tvOilTempCardValue.isInitialized) {
            val tempVal = lastOilTempC
            tvOilTempCardValue.text = if (tempVal != null) {
                "$tempVal °C  ·  $lastOilSourceLabel"
            } else {
                "— °C  ·  $lastOilSourceLabel"
            }
            tvOilTempCardValue.setTextColor(oilCol)
        }

        if (::oilTempBox.isInitialized) {
            val subCardBg = Color.parseColor(if (dark) "#1A2336" else "#F9FAFB")
            val stroke = if (lastOilTempC != null) {
                Color.argb(150, Color.red(oilCol), Color.green(oilCol), Color.blue(oilCol))
            } else {
                Color.parseColor(if (dark) "#263248" else "#E5E7EB")
            }
            styleRoundedCard(oilTempBox, fillColor = subCardBg, strokeColor = stroke, radiusDp = 12f)
        }
    }

    // --- Pozostałe widoki i logika ---

    private fun buildBackdropAndCornerClock() {
        val density = resources.displayMetrics.density

        backdropView = TelemetryBackdropView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            alpha = 0.85f
        }
        binding.rootFrame.addView(backdropView, 0)

        val titleParent = binding.tvAppTitle.parent as? LinearLayout
        if (titleParent != null && !::tvCornerClock.isInitialized) {
            tvCornerClock = TextView(this).apply {
                text = formatCurrentClock()
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(
                    (10 * density).toInt(),
                    (5 * density).toInt(),
                    (10 * density).toInt(),
                    (5 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = (8 * density).toInt()
                }
            }
            titleParent.addView(tvCornerClock)
        }
    }

    private fun formatCurrentClock(): String {
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    }

    private fun startCornerClock() {
        clockJob?.cancel()
        clockJob = lifecycleScope.launch {
            while (isActive) {
                if (::tvCornerClock.isInitialized) {
                    tvCornerClock.text = formatCurrentClock()
                }
                delay(15_000L)
            }
        }
    }

    private fun pushChartSample(metric: ChartMetric, value: Float) {
        val queue = chartSeries[metric] ?: return
        if (queue.size >= 100) {
            queue.removeFirst()
        }
        queue.addLast(value)
        if (metric == selectedChartMetric) {
            refreshSelectedChartView()
        }
    }

    private fun buildLiveChartsUi() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        chartGroupToggleBtn = Button(this).apply {
            text = "📈 Wykresy i statystyki na żywo ▲"
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAllCaps(false)
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (13 * density).toInt(), pad, (13 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            setOnClickListener {
                isChartGroupExpanded = !isChartGroupExpanded
                updateLiveChartsUi(animated = true)
            }
        }

        chartGroupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }

        val metrics = ChartMetric.entries
        val rows = listOf(
            metrics.slice(0..2),
            metrics.slice(3..5),
            metrics.slice(6..7)
        )

        rows.forEachIndexed { rowIdx, rowMetrics ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = (6 * density).toInt()
                }
            }
            rowMetrics.forEachIndexed { colIdx, metric ->
                val btn = Button(this).apply {
                    text = metric.label
                    setAllCaps(false)
                    textSize = 11.5f
                    setTypeface(typeface, Typeface.BOLD)
                    backgroundTintList = null
                    minHeight = 0
                    minimumHeight = 0
                    setPadding((6 * density).toInt(), (7 * density).toInt(), (6 * density).toInt(), (7 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        if (colIdx > 0) leftMargin = (6 * density).toInt()
                    }
                    setOnClickListener {
                        selectedChartMetric = metric
                        refreshSelectedChartView()
                    }
                }
                chartMetricButtons[metric] = btn
                rowLayout.addView(btn)
            }
            chartGroupPanel.addView(rowLayout)
        }

        tvChartStatsHeader = TextView(this).apply {
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
        }

        telemetryChartView = TelemetryChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (180 * density).toInt()
            )
        }

        chartGroupPanel.addView(tvChartStatsHeader)
        chartGroupPanel.addView(telemetryChartView)

        val parent = binding.tvLog.parent as? ViewGroup
        if (parent != null) {
            val idx = parent.indexOfChild(binding.tvLog)
            parent.addView(chartGroupToggleBtn, idx)
            parent.addView(chartGroupPanel, idx + 1)
        }
    }

    private fun updateLiveChartsUi(animated: Boolean = true) {
        if (!::chartGroupToggleBtn.isInitialized || !::chartGroupPanel.isInitialized) return
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val chartFill = Color.parseColor(if (dark) "#0F172A" else "#EFF6FF")
        val chartStroke = Color.parseColor(if (dark) "#334155" else "#93C5FD")

        chartGroupToggleBtn.text = if (isChartGroupExpanded) {
            "📈 Wykresy i statystyki na żywo ▲"
        } else {
            "📈 Wykresy i statystyki na żywo ▼"
        }
        styleRoundedCard(chartGroupToggleBtn, fillColor = chartFill, strokeColor = chartStroke, radiusDp = 14f)
        chartGroupToggleBtn.backgroundTintList = null
        chartGroupToggleBtn.setTextColor(primary)

        styleRoundedCard(
            chartGroupPanel,
            fillColor = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF"),
            strokeColor = chartStroke,
            radiusDp = 14f
        )

        if (animated) {
            setPanelVisibilityAnimated(chartGroupPanel, isChartGroupExpanded)
        } else {
            chartGroupPanel.visibility = if (isChartGroupExpanded) View.VISIBLE else View.GONE
        }
        refreshSelectedChartView()
    }

    private fun refreshSelectedChartView() {
        if (!::telemetryChartView.isInitialized || !::tvChartStatsHeader.isInitialized) return
        val dark = resolveDarkTheme()
        val metric = selectedChartMetric
        val values = chartSeries[metric]?.toList().orEmpty()
        val accent = Color.parseColor(metric.accentHex)
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val inactiveBg = Color.parseColor(if (dark) "#1E293B" else "#F1F5F9")
        val inactiveStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")

        chartMetricButtons.forEach { (m, btn) ->
            val selected = m == metric
            val mColor = Color.parseColor(m.accentHex)
            styleRoundedCard(
                btn,
                fillColor = if (selected) mColor else inactiveBg,
                strokeColor = if (selected) mColor else inactiveStroke,
                radiusDp = 10f
            )
            btn.setTextColor(if (selected) Color.WHITE else primary)
        }

        fun fmtVal(v: Float): String = when (metric.unit) {
            "bar", "V", "l/100", "l/h" -> String.format(Locale.getDefault(), "%.2f %s", v, metric.unit).replace('.', ',')
            else -> String.format(Locale.getDefault(), "%d %s", v.toInt(), metric.unit)
        }

        if (values.isEmpty()) {
            tvChartStatsHeader.text = "${metric.label}: brak próbek · Połącz BT i uruchom odczyt"
        } else {
            val cur = when (metric) {
                ChartMetric.SPEED -> (lastSpeed ?: values.last().toInt()).toFloat()
                else -> values.last()
            }
            val minV = values.minOrNull() ?: cur
            val maxV = values.maxOrNull() ?: cur
            val avgV = values.average().toFloat()
            tvChartStatsHeader.text = String.format(
                Locale.getDefault(),
                "%s · Teraz: %s · Śr: %s\nMin: %s · Max: %s (%d/100)",
                metric.label,
                fmtVal(cur),
                fmtVal(avgV),
                fmtVal(minV),
                fmtVal(maxV),
                values.size
            )
        }
        tvChartStatsHeader.setTextColor(primary)

        telemetryChartView.setSeries(
            points = values,
            unit = metric.unit,
            lineColor = accent,
            darkTheme = dark
        )
    }

    private fun loadDpfRegenHistory() {
        dpfRegenHistory.clear()
        val rawJson = prefs.getString("dpf_regen_history_20", null) ?: return
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                dpfRegenHistory.add(
                    DpfRegenRecord(
                        startTimestamp = obj.optString("start", "—"),
                        endTimestamp = obj.optString("end", "—"),
                        durationSec = obj.optLong("dur", 0L),
                        sootStart = if (obj.has("sStart") && !obj.isNull("sStart")) obj.optInt("sStart") else null,
                        sootEnd = if (obj.has("sEnd") && !obj.isNull("sEnd")) obj.optInt("sEnd") else null,
                        maxEgtC = if (obj.has("maxEgt") && !obj.isNull("maxEgt")) obj.optInt("maxEgt") else null,
                        regenDistanceKm = if (obj.has("distKm") && !obj.isNull("distKm")) obj.optInt("distKm") else null,
                        statusNote = obj.optString("note", "Zakończono")
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun persistDpfRegenHistory() {
        val arr = JSONArray()
        for (item in dpfRegenHistory) {
            val obj = JSONObject().apply {
                put("start", item.startTimestamp)
                put("end", item.endTimestamp)
                put("dur", item.durationSec)
                put("sStart", item.sootStart ?: JSONObject.NULL)
                put("sEnd", item.sootEnd ?: JSONObject.NULL)
                put("maxEgt", item.maxEgtC ?: JSONObject.NULL)
                put("distKm", item.regenDistanceKm ?: JSONObject.NULL)
                put("note", item.statusNote)
            }
            arr.put(obj)
        }
        prefs.edit().putString("dpf_regen_history_20", arr.toString()).apply()
    }

    private fun buildDpfStatsUi() {
        if (!::dpfGroupContent.isInitialized) return
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()

        tvDpfStatsSummary = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }

        btnShowDpfRegenHistory = Button(this).apply {
            text = "📊 Historia i statystyki wypalań DPF"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            setOnClickListener { showDpfRegenHistoryDialog() }
        }

        dpfGroupContent.addView(tvDpfStatsSummary)
        dpfGroupContent.addView(btnShowDpfRegenHistory)
    }

    private fun updateDpfStatsUi() {
        if (!::tvDpfStatsSummary.isInitialized) return
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val cardBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val cardStroke = Color.parseColor(if (dark) "#0369A1" else "#0284C7")
        val btnBg = Color.parseColor(if (dark) "#0284C7" else "#0369A1")

        styleRoundedCard(tvDpfStatsSummary, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 12f)
        tvDpfStatsSummary.setTextColor(primary)

        styleRoundedCard(btnShowDpfRegenHistory, fillColor = btnBg, strokeColor = cardStroke, radiusDp = 12f)
        btnShowDpfRegenHistory.backgroundTintList = null
        btnShowDpfRegenHistory.setTextColor(Color.WHITE)

        val count = dpfRegenHistory.size
        val last = dpfRegenHistory.firstOrNull()
        val distances = dpfRegenHistory.mapNotNull { it.regenDistanceKm }
        val avgDistText = if (distances.isNotEmpty()) {
            "${distances.average().toInt()} km"
        } else {
            "— km"
        }

        val lastText = if (last != null) {
            val sootRange = "${last.sootStart?.let { "$it%" } ?: "—"}→${last.sootEnd?.let { "$it%" } ?: "—"}"
            "${last.startTimestamp} ($sootRange, ${formatTripDuration(last.durationSec)})"
        } else {
            "brak zapisów"
        }

        tvDpfStatsSummary.text =
            "📈 Wypalania ($count/20) · Śr. dystans: $avgDistText\n" +
                "🕒 Ostatnie: $lastText"
    }

    private fun recordCompletedDpfRegen(
        endSootPercent: Int?,
        egtTempC: Int?,
        nowMs: Long,
        statusNote: String
    ) {
        val startMs = regenStartTimeMs ?: nowMs
        val durationSec = ((nowMs - startMs) / 1000L).coerceAtLeast(1L)
        val nowStr = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(nowMs))
        val startStr = activeRegenStartTimestamp ?: nowStr
        val distKm = activeRegenDistanceKm ?: lastRegenDistanceKm

        val record = DpfRegenRecord(
            startTimestamp = startStr,
            endTimestamp = nowStr,
            durationSec = durationSec,
            sootStart = regenStartSootPercent,
            sootEnd = endSootPercent ?: lastSootPercent,
            maxEgtC = activeRegenMaxEgtC ?: egtTempC,
            regenDistanceKm = distKm,
            statusNote = statusNote
        )

        dpfRegenHistory.add(0, record)
        while (dpfRegenHistory.size > 20) {
            dpfRegenHistory.removeAt(dpfRegenHistory.lastIndex)
        }
        persistDpfRegenHistory()
        updateDpfStatsUi()
    }

    private fun showDpfRegenHistoryDialog() {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val cardPad = (12 * density).toInt()

        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(root, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "📊 Statystyki wypalań DPF (${dpfRegenHistory.size}/20)"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        root.addView(titleTv)

        val avgDurSec = if (dpfRegenHistory.isNotEmpty()) {
            dpfRegenHistory.map { it.durationSec }.average().toLong()
        } else {
            0L
        }
        val avgDist = if (dpfRegenHistory.any { it.regenDistanceKm != null }) {
            "${dpfRegenHistory.mapNotNull { it.regenDistanceKm }.average().toInt()} km"
        } else {
            "— km"
        }

        val summaryTv = TextView(this).apply {
            text = "Średni czas: ${if (dpfRegenHistory.isNotEmpty()) formatTripDuration(avgDurSec) else "—"} · Średni dystans: $avgDist"
            textSize = 12.5f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }
        root.addView(summaryTv)

        if (dpfRegenHistory.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Brak zapisanych wypalań DPF. Proces zapisze się automatycznie po wykryciu i zakończeniu regeneracji."
                textSize = 13.5f
                setTextColor(textSecondary)
                setPadding(cardPad, cardPad, cardPad, cardPad)
            }
            styleRoundedCard(emptyTv, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            root.addView(emptyTv)
        } else {
            dpfRegenHistory.forEachIndexed { idx, rec ->
                val itemTv = TextView(this).apply {
                    val sootInfo = "${rec.sootStart?.let { "$it%" } ?: "—"} → ${rec.sootEnd?.let { "$it%" } ?: "—"}"
                    val egtInfo = rec.maxEgtC?.let { "$it °C" } ?: "— °C"
                    val distInfo = rec.regenDistanceKm?.let { "$it km" } ?: "— km"
                    text = "#${idx + 1} · ${rec.startTimestamp} → ${rec.endTimestamp} (${rec.statusNote})\n" +
                        "Sadza: $sootInfo · Czas: ${formatTripDuration(rec.durationSec)} · Max EGT: $egtInfo · Dystans: $distInfo"
                    textSize = 12.5f
                    setTextColor(textPrimary)
                    setPadding(cardPad, (10 * density).toInt(), cardPad, (10 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * density).toInt() }
                }
                styleRoundedCard(itemTv, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
                root.addView(itemTv)
            }
        }

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        val exportBtn = Button(this).apply {
            text = "💾 Eksport"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener { exportDpfRegenHistoryToFile() }
        }
        styleRoundedCard(
            exportBtn,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        val closeBtn = Button(this).apply {
            text = "✕ Zamknij"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6 * density).toInt()
            }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            closeBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = rowStroke,
            radiusDp = 12f
        )

        btnRow.addView(exportBtn)
        btnRow.addView(closeBtn)
        root.addView(btnRow)

        scroll.addView(root)
        dialogRef = showStyledCardDialog(scroll)
    }

    private fun exportDpfRegenHistoryToFile() {
        if (dpfRegenHistory.isEmpty()) {
            appendLog("Brak wypalań DPF do eksportu.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_DPF_Wypalania_$stamp.txt"
        val body = buildString {
            appendLine("Insignia Diag (2.0 CDTi A20DTH) - Historia wypalań DPF")
            dpfRegenHistory.forEachIndexed { idx, r ->
                appendLine(
                    "${idx + 1}. ${r.startTimestamp} -> ${r.endTimestamp} | Sadza: ${r.sootStart ?: "-"}% -> ${r.sootEnd ?: "-"}% | " +
                        "Czas: ${formatTripDuration(r.durationSec)} | Max EGT: ${r.maxEgtC ?: "-"} C | " +
                        "Dystans: ${r.regenDistanceKm ?: "-"} km | ${r.statusNote}"
                )
            }
        }
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                outFile.writeText(body, Charsets.UTF_8)
                appendLog("Zapisano historię DPF w Pobrane: $fileName")
                return
            }
        } catch (_: Exception) {
        }
        try {
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(body, Charsets.UTF_8)
            appendLog("Zapisano historię DPF: ${outFile.absolutePath}")
        } catch (err: Exception) {
            appendLog("Błąd eksportu historii DPF: ${err.message}")
        }
    }

    private fun showStyledCardDialog(customView: View, cancelable: Boolean = true): AlertDialog {
        val dialog = AlertDialog.Builder(this)
            .setView(customView)
            .setCancelable(cancelable)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        return dialog
    }

    private fun styleModernSeekBar(seekBar: SeekBar, accentColor: Int, dark: Boolean) {
        val density = resources.displayMetrics.density
        val trackHeight = (8 * density).toInt()
        val thumbSize = (22 * density).toInt()

        val bgTrack = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackHeight / 2f
            setColor(Color.parseColor(if (dark) "#263248" else "#E2E8F0"))
            setSize(-1, trackHeight)
        }

        val progressFill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackHeight / 2f
            setColor(accentColor)
            setSize(-1, trackHeight)
        }

        val clipProgress = ClipDrawable(
            progressFill,
            Gravity.START,
            ClipDrawable.HORIZONTAL
        )

        val layerDrawable = LayerDrawable(arrayOf(bgTrack, clipProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(thumbSize, thumbSize)
            setColor(Color.WHITE)
            setStroke((3 * density).toInt(), accentColor)
        }

        seekBar.progressDrawable = layerDrawable
        seekBar.thumb = thumb
        seekBar.splitTrack = false
        seekBar.setPadding(
            (10 * density).toInt(),
            (8 * density).toInt(),
            (10 * density).toInt(),
            (8 * density).toInt()
        )
    }

    private fun setPanelVisibilityAnimated(view: View, show: Boolean) {
        if (show) {
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.translationY = -12f
                view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        } else {
            if (view.visibility == View.VISIBLE) {
                view.animate()
                    .alpha(0f)
                    .translationY(-8f)
                    .setDuration(160L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        view.visibility = View.GONE
                        view.alpha = 1f
                        view.translationY = 0f
                    }
                    .start()
            }
        }
    }

    private fun loadCalibrationAndThresholds() {
        dieselMafFuelFactor = (prefs.getFloat("maf_fuel_factor", 0.31f)).toDouble().coerceIn(0.20, 0.60)
        alertSootThreshold = prefs.getInt("alert_soot", 85).coerceIn(50, 99)
        alertCoolantThreshold = prefs.getInt("alert_coolant", 105).coerceIn(85, 130)
        alertOilThreshold = prefs.getInt("alert_oil", 125).coerceIn(95, 155)
        alertEgtThreshold = prefs.getInt("alert_egt", 680).coerceIn(500, 850)
    }

    private fun saveCalibrationAndThresholds() {
        prefs.edit()
            .putFloat("maf_fuel_factor", dieselMafFuelFactor.toFloat())
            .putInt("alert_soot", alertSootThreshold)
            .putInt("alert_coolant", alertCoolantThreshold)
            .putInt("alert_oil", alertOilThreshold)
            .putInt("alert_egt", alertEgtThreshold)
            .apply()
    }

    private fun enhanceSettingsWithCalibrationAndThresholds() {
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val gap = (10 * density).toInt()
        val container = binding.layoutSettingsPanel

        tvFuelFactorLabel = TextView(this).apply {
            text = "⚖️ Korekta spalania MAF: ${"%.2f".format(dieselMafFuelFactor).replace('.', ',')}"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
        }

        seekBarFuelFactor = SeekBar(this).apply {
            max = 40
            progress = ((dieselMafFuelFactor - 0.20) * 100.0).toInt().coerceIn(0, 40)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    dieselMafFuelFactor = 0.20 + (progress / 100.0)
                    updateCalibrationAndThresholdsUi()
                    if (fromUser) {
                        saveCalibrationAndThresholds()
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    saveCalibrationAndThresholds()
                    appendLog("Ustawiono współczynnik MAF: ${"%.2f".format(dieselMafFuelFactor).replace('.', ',')}")
                }
            })
        }

        btnExportCsv = Button(this).apply {
            text = "📄 Eksportuj historię tras do CSV"
            setAllCaps(false)
            textSize = 13f
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
            setOnClickListener { exportTripHistoryToCsv() }
        }

        tvThresholdsSummary = TextView(this).apply {
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
        }

        btnEditThresholds = Button(this).apply {
            text = "🚨 Zmień progi ostrzegawcze"
            setAllCaps(false)
            textSize = 13f
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            setOnClickListener { showThresholdsDialog() }
        }

        val btnConfigureWidgets = Button(this).apply {
            text = "🧩 Wybierz parametry widgetów"
            setAllCaps(false)
            textSize = 13f
            setPadding(pad, (10 * density).toInt(), pad, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            setOnClickListener { openWidgetSelectorDialog() }
        }

        container.addView(tvFuelFactorLabel)
        container.addView(seekBarFuelFactor)
        container.addView(btnExportCsv)
        container.addView(tvThresholdsSummary)
        container.addView(btnEditThresholds)
        container.addView(btnConfigureWidgets)
    }

    private fun openWidgetSelectorDialog() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        val targets: List<Triple<String, Class<out AppWidgetProvider>, String>> = listOf(
            Triple("1x1", Widget1x1Provider::class.java, "1x1"),
            Triple("1x2", Widget1x2Provider::class.java, "1x2"),
            Triple("2x1", Widget2x1Provider::class.java, "2x1"),
            Triple("4x1", InsigniaDiagWidgetProvider::class.java, "4x1"),
            Triple("2x2", Widget2x2Provider::class.java, "2x2"),
            Triple("2x3", Widget2x3Provider::class.java, "2x3"),
            Triple("4x2", Widget4x2Provider::class.java, "4x2"),
            Triple("3x3", Widget3x3Provider::class.java, "3x3"),
            Triple("4x4", Widget4x4Provider::class.java, "4x4")
        )

        val activeWidgets = mutableListOf<Triple<String, Int, String>>()
        targets.forEach { (label, clazz, tag) ->
            val ids = manager.getAppWidgetIds(ComponentName(this, clazz))
            ids.forEach { id ->
                activeWidgets.add(Triple("Widget $label (#$id)", id, tag))
            }
        }

        if (activeWidgets.isEmpty()) {
            appendLog("Brak dodanych widgetów na pulpicie. Dodaj widget na ekran i spróbuj ponownie.")
            return
        }

        val labels = activeWidgets.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Wybierz widget do konfiguracji")
            .setItems(labels) { _, which ->
                val (_, widgetId, tag) = activeWidgets[which]
                val intent = Intent(this, WidgetConfigActivity::class.java).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                    putExtra("size_tag", tag)
                }
                startActivity(intent)
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun updateCalibrationAndThresholdsUi() {
        if (!::tvFuelFactorLabel.isInitialized) return
        tvFuelFactorLabel.text =
            "⚖️ Korekta spalania MAF: ${"%.2f".format(dieselMafFuelFactor).replace('.', ',')}"
        seekBarFuelFactor.progress = ((dieselMafFuelFactor - 0.20) * 100.0).toInt().coerceIn(0, 40)
        tvThresholdsSummary.text =
            "🚨 Progi alarmowe: DPF ${alertSootThreshold}% · Płyn ${alertCoolantThreshold}°C · Olej ${alertOilThreshold}°C · EGT ${alertEgtThreshold}°C"
    }

    private fun showThresholdsDialog() {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val cardPad = (12 * density).toInt()

        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val subCardBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val subCardStroke = Color.parseColor(if (dark) "#263248" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(root, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🚨 Progi ostrzegawcze"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }

        val subTv = TextView(this).apply {
            text = "Przesuń suwaki, aby ustawić alarm dźwiękowy i kolory temperatur dla silnika A20DTH."
            textSize = 12.5f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }

        root.addView(titleTv)
        root.addView(subTv)

        fun makePrettySeekCard(
            title: String,
            unit: String,
            minVal: Int,
            maxVal: Int,
            step: Int,
            current: Int,
            accentHex: String,
            onChange: (Int) -> Unit
        ) {
            val accentColor = Color.parseColor(accentHex)
            val steps = ((maxVal - minVal) / step).coerceAtLeast(1)

            val itemCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(cardPad, (10 * density).toInt(), cardPad, (10 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (9 * density).toInt() }
            }
            styleRoundedCard(itemCard, fillColor = subCardBg, strokeColor = subCardStroke, radiusDp = 14f)

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val labelTv = TextView(this).apply {
                text = title
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val badgeTv = TextView(this).apply {
                text = "$current $unit"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(accentColor)
                setPadding((10 * density).toInt(), (3 * density).toInt(), (10 * density).toInt(), (3 * density).toInt())
            }
            val badgeFill = Color.argb(36, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            styleRoundedCard(badgeTv, fillColor = badgeFill, strokeColor = accentColor, radiusDp = 10f)

            topRow.addView(labelTv)
            topRow.addView(badgeTv)

            val sb = SeekBar(this).apply {
                max = steps
                progress = ((current - minVal) / step).coerceIn(0, steps)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val v = minVal + (progress * step)
                        badgeTv.text = "$v $unit"
                        onChange(v)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            styleModernSeekBar(sb, accentColor = accentColor, dark = dark)

            itemCard.addView(topRow)
            itemCard.addView(sb)
            root.addView(itemCard)
        }

        var tmpSoot = alertSootThreshold
        var tmpCoolant = alertCoolantThreshold
        var tmpOil = alertOilThreshold
        var tmpEgt = alertEgtThreshold

        makePrettySeekCard("🫧 Zapełnienie DPF", "%", 50, 99, 1, tmpSoot, "#F59E0B") { tmpSoot = it }
        makePrettySeekCard("🌡️ Temp. płynu chłod.", "°C", 85, 130, 1, tmpCoolant, "#3B82F6") { tmpCoolant = it }
        makePrettySeekCard("🛢️ Temp. oleju silnik.", "°C", 95, 155, 1, tmpOil, "#EA580C") { tmpOil = it }
        makePrettySeekCard("🔥 Temp. spalin EGT", "°C", 500, 850, 10, tmpEgt, "#EF4444") { tmpEgt = it }

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        val cancelBtn = Button(this).apply {
            text = "Anuluj"
            setAllCaps(false)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            cancelBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = subCardStroke,
            radiusDp = 12f
        )

        val saveBtn = Button(this).apply {
            text = "✓ Zapisz progi"
            setAllCaps(false)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6 * density).toInt()
            }
            setOnClickListener {
                alertSootThreshold = tmpSoot
                alertCoolantThreshold = tmpCoolant
                alertOilThreshold = tmpOil
                alertEgtThreshold = tmpEgt
                saveCalibrationAndThresholds()
                updateCalibrationAndThresholdsUi()
                refreshThermalIndicatorsUi()
                appendLog("Zaktualizowano progi ostrzegawcze.")
                dialogRef?.dismiss()
            }
        }
        styleRoundedCard(
            saveBtn,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        btnRow.addView(cancelBtn)
        btnRow.addView(saveBtn)
        root.addView(btnRow)

        dialogRef = showStyledCardDialog(root)
    }

    private fun exportTripHistoryToCsv() {
        if (tripHistory.isEmpty()) {
            appendLog("Brak tras w historii do eksportu CSV.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_Trasy_$stamp.csv"
        val csvContent = buildString {
            appendLine("Lp;Data_i_powod;Dystans_km;Spalanie_l_100;Paliwo_l;Czas_sek")
            tripHistory.forEachIndexed { idx, t ->
                appendLine(
                    "${idx + 1};\"${t.timestamp}\";${"%.2f".format(Locale.US, t.distanceKm)};" +
                        "${"%.2f".format(Locale.US, t.avgL100)};${"%.3f".format(Locale.US, t.fuelLiters)};${t.durationSec}"
                )
            }
        }
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                outFile.writeText(csvContent, Charsets.UTF_8)
                appendLog("Wyeksportowano CSV do Pobrane: $fileName")
                return
            }
        } catch (_: Exception) {
        }
        try {
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(csvContent, Charsets.UTF_8)
            appendLog("Wyeksportowano CSV: ${outFile.absolutePath}")
        } catch (err: Exception) {
            appendLog("Błąd eksportu CSV: ${err.message}")
        }
    }

    private fun buildDiagGroupViews() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        diagGroupToggleBtn = Button(this).apply {
            text = "🛠️ Diagnostyka A20DTH & DTC ▼"
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAllCaps(false)
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (13 * density).toInt(), pad, (13 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            setOnClickListener {
                isDiagGroupExpanded = !isDiagGroupExpanded
                updateDiagGroupState(animated = true)
            }
        }

        diagGroupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            visibility = View.GONE
        }

        tvDiagRailValue = TextView(this).apply {
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }
        tvDiagEgrIatValue = TextView(this).apply {
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }
        tvDiagCrankVoltValue = TextView(this).apply {
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }
        tvDiagElmQualityValue = TextView(this).apply {
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }
        tvDiagDtcValue = TextView(this).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
        }

        btnScanDtc = Button(this).apply {
            text = "🔍 Skanuj DTC"
            setAllCaps(false)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { rightMargin = (6 * density).toInt() }
            setOnClickListener { scanDtcCodesOnce() }
        }

        btnClearDtc = Button(this).apply {
            text = "🧹 Kasuj (04)"
            setAllCaps(false)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = (6 * density).toInt() }
            setOnClickListener { confirmClearDtcCodes(parentDialogToDismiss = null) }
        }

        btnRow.addView(btnScanDtc)
        btnRow.addView(btnClearDtc)

        diagGroupPanel.addView(tvDiagRailValue)
        diagGroupPanel.addView(tvDiagEgrIatValue)
        diagGroupPanel.addView(tvDiagCrankVoltValue)
        diagGroupPanel.addView(tvDiagElmQualityValue)
        diagGroupPanel.addView(tvDiagDtcValue)
        diagGroupPanel.addView(btnRow)

        val logView = binding.tvLog
        val parent = logView.parent as? ViewGroup
        if (parent != null) {
            val idx = parent.indexOfChild(logView)
            parent.addView(diagGroupToggleBtn, idx)
            parent.addView(diagGroupPanel, idx + 1)
        }
    }

    private fun updateDiagGroupState(animated: Boolean = true) {
        if (!::diagGroupToggleBtn.isInitialized || !::diagGroupPanel.isInitialized) return
        diagGroupToggleBtn.text = if (isDiagGroupExpanded) {
            "🛠️ Diagnostyka A20DTH & DTC ▲"
        } else {
            "🛠️ Diagnostyka A20DTH & DTC ▼"
        }
        if (animated) {
            setPanelVisibilityAnimated(diagGroupPanel, isDiagGroupExpanded)
        } else {
            diagGroupPanel.visibility = if (isDiagGroupExpanded) View.VISIBLE else View.GONE
        }
    }

    private fun updateDiagGroupUi() {
        if (!::tvDiagRailValue.isInitialized) return
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val secondary = Color.parseColor(if (dark) "#9CA3AF" else "#4B5563")

        tvDiagRailValue.setTextColor(primary)
        tvDiagEgrIatValue.setTextColor(secondary)
        tvDiagCrankVoltValue.setTextColor(secondary)
        tvDiagElmQualityValue.setTextColor(secondary)
        tvDiagDtcValue.setTextColor(primary)

        val railText = lastRailPressureBar?.let { "$it bar" } ?: "— bar"
        tvDiagRailValue.text = "⛽ Ciśnienie paliwa (Rail): $railText"

        val egrText = lastEgrPercent?.let { "$it%" } ?: "—%"
        val iatText = lastIatTempC?.let { "$it °C" } ?: "— °C"
        tvDiagEgrIatValue.text = "♻️ EGR: $egrText  ·  🌬️ Temp. dolotu (IAT): $iatText"

        val minVText = minCrankVoltage?.let { "${"%.2f".format(it).replace('.', ',')} V" } ?: "— V"
        tvDiagCrankVoltValue.text = "🔋 Min. napięcie rozruchu: $minVText"

        val rttText = lastRttMs?.let { "${it} ms" } ?: "— ms"
        tvDiagElmQualityValue.text = "📡 ELM327 RTT: $rttText  ·  OK: $obdOkCount / Błędy: $obdErrCount"

        tvDiagDtcValue.text = "⚠️ Kody DTC: $lastDtcSummary"
    }

    private fun scanDtcCodesOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            showDtcResultsWindow(codes = lastScannedDtcCodes, statusNote = "Tryb podglądu (brak połączenia BT)")
            return
        }
        lifecycleScope.launch {
            val codes = mutableListOf<String>()
            for (modeCmd in listOf("03", "07")) {
                val res = sendTimedObdCommand(modeCmd)
                res.onSuccess { raw ->
                    codes.addAll(parseStandardDtcCodes(raw))
                }
            }
            val unique = codes.distinct()
            lastScannedDtcCodes = unique
            lastDtcSummary = if (unique.isEmpty()) {
                "Brak zapisanych błędów (03/07)"
            } else {
                unique.joinToString(", ")
            }
            updateDiagGroupUi()
            appendLog("Skan DTC zakończony: $lastDtcSummary")
            showDtcResultsWindow(codes = unique, statusNote = "Odczytano tryby 03 + 07")
        }
    }

    private fun showDtcResultsWindow(codes: List<String>, statusNote: String) {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val cardPad = (13 * density).toInt()

        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val cardBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val cardStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val scrollView = ScrollView(this)
        val rootBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(rootBox, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleTv = TextView(this).apply {
            text = "⚠️ Kody błędów DTC"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val countBadge = TextView(this).apply {
            text = "${codes.size}"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            val badgeCol = if (codes.isEmpty()) Color.parseColor("#16A34A") else Color.parseColor("#DC2626")
            setTextColor(badgeCol)
            setPadding((10 * density).toInt(), (3 * density).toInt(), (10 * density).toInt(), (3 * density).toInt())
            val badgeFill = Color.argb(36, Color.red(badgeCol), Color.green(badgeCol), Color.blue(badgeCol))
            styleRoundedCard(this, fillColor = badgeFill, strokeColor = badgeCol, radiusDp = 10f)
        }

        headerRow.addView(titleTv)
        headerRow.addView(countBadge)
        rootBox.addView(headerRow)

        val infoTv = TextView(this).apply {
            text = "$statusNote · Dotknij błąd, aby wyszukać w Google."
            textSize = 12.5f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }
        rootBox.addView(infoTv)

        var dialogRef: AlertDialog? = null

        if (codes.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "✅ Brak aktywnych ani oczekujących kodów błędów."
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textPrimary)
                setPadding(cardPad, cardPad, cardPad, cardPad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (12 * density).toInt() }
            }
            styleRoundedCard(emptyTv, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 14f)
            rootBox.addView(emptyTv)
        } else {
            codes.forEachIndexed { idx, code ->
                val codeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(cardPad, (11 * density).toInt(), cardPad, (11 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * density).toInt() }
                    setOnClickListener { openGoogleSearchForDtc(code) }
                }
                styleRoundedCard(codeRow, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 14f)

                val codeTv = TextView(this).apply {
                    text = "${idx + 1}. $code"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(textPrimary)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }

                val googlePill = TextView(this).apply {
                    text = "🔎 Google ↗"
                    textSize = 12.5f
                    setTypeface(typeface, Typeface.BOLD)
                    val gCol = Color.parseColor(if (dark) "#60A5FA" else "#2563EB")
                    setTextColor(gCol)
                    setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                    val gFill = Color.argb(32, Color.red(gCol), Color.green(gCol), Color.blue(gCol))
                    styleRoundedCard(this, fillColor = gFill, strokeColor = gCol, radiusDp = 10f)
                }

                codeRow.addView(codeTv)
                codeRow.addView(googlePill)
                rootBox.addView(codeRow)
            }
        }

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4 * density).toInt() }
        }

        val btnSaveCodes = Button(this).apply {
            text = "💾 Zapisz"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (5 * density).toInt()
            }
            setOnClickListener { saveDtcCodesToFile(codes) }
        }
        styleRoundedCard(
            btnSaveCodes,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        val btnClearInModal = Button(this).apply {
            text = "🧹 Kasuj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5 * density).toInt()
                rightMargin = (5 * density).toInt()
            }
            setOnClickListener { confirmClearDtcCodes(parentDialogToDismiss = dialogRef) }
        }
        styleRoundedCard(
            btnClearInModal,
            fillColor = Color.parseColor("#DC2626"),
            strokeColor = Color.parseColor("#B91C1C"),
            radiusDp = 12f
        )

        val btnCloseModal = Button(this).apply {
            text = "✕ Zamknij"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5 * density).toInt()
            }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            btnCloseModal,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = cardStroke,
            radiusDp = 12f
        )

        actionRow.addView(btnSaveCodes)
        actionRow.addView(btnClearInModal)
        actionRow.addView(btnCloseModal)
        rootBox.addView(actionRow)

        scrollView.addView(rootBox)
        dialogRef = showStyledCardDialog(scrollView)
    }

    private fun openGoogleSearchForDtc(code: String) {
        val query = "Opel Insignia 2.0 CDTi A20DTH $code"
        val encoded = URLEncoder.encode(query, "UTF-8")
        val uri = Uri.parse("https://www.google.com/search?q=$encoded")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (err: Exception) {
            appendLog("Nie udało się otworzyć przeglądarki: ${err.message}")
        }
    }

    private fun saveDtcCodesToFile(codes: List<String>) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val humanStamp = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_DTC_$stamp.txt"
        val body = buildString {
            appendLine("Insignia Diag (2.0 CDTi A20DTH) - Raport kodów DTC")
            appendLine("Data odczytu: $humanStamp")
            if (codes.isEmpty()) {
                appendLine("Brak zapisanych/oczekujących błędów DTC.")
            } else {
                appendLine("Liczba błędów: ${codes.size}")
                codes.forEachIndexed { idx, c ->
                    appendLine("${idx + 1}. $c")
                }
            }
        }
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                outFile.writeText(body, Charsets.UTF_8)
                appendLog("Zapisano błędy DTC w Pobrane: $fileName")
                return
            }
        } catch (_: Exception) {
        }
        try {
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(body, Charsets.UTF_8)
            appendLog("Zapisano błędy DTC: ${outFile.absolutePath}")
        } catch (err: Exception) {
            appendLog("Błąd zapisu błędów DTC: ${err.message}")
        }
    }

    private fun parseStandardDtcCodes(raw: String): List<String> {
        val hexBytes = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16) }

        val found = mutableListOf<String>()
        var i = 0
        while (i + 1 < hexBytes.size) {
            val b1 = hexBytes[i]
            val b2 = hexBytes[i + 1]
            if (b1 == 0x43 || b1 == 0x47) {
                i += 1
                continue
            }
            if (!(b1 == 0x00 && b2 == 0x00)) {
                val sysChar = when ((b1 and 0xC0) shr 6) {
                    0 -> 'P'
                    1 -> 'C'
                    2 -> 'B'
                    else -> 'U'
                }
                val d1 = (b1 and 0x30) shr 4
                val d2 = b1 and 0x0F
                val d3 = (b2 and 0xF0) shr 4
                val d4 = b2 and 0x0F
                val code = "$sysChar$d1$d2$d3$d4"
                if (code.matches(Regex("[PCBU][0-9A-F]{4}"))) {
                    found.add(code)
                }
            }
            i += 2
        }
        return found
    }

    private fun confirmClearDtcCodes(parentDialogToDismiss: AlertDialog?) {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🧹 Kasowanie kodów DTC (04)"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val msgTv = TextView(this).apply {
            text = "Spowoduje to wyczyszczenie zapisanych kodów błędów i zgaszenie kontrolki MIL w ECU."
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }

        var confirmDialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val cancelBtn = Button(this).apply {
            text = "Anuluj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener { confirmDialogRef?.dismiss() }
        }
        styleRoundedCard(
            cancelBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = dialogStroke,
            radiusDp = 12f
        )

        val clearBtn = Button(this).apply {
            text = "🧹 Kasuj błędy"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6 * density).toInt()
            }
            setOnClickListener {
                confirmDialogRef?.dismiss()
                lifecycleScope.launch {
                    val res = sendTimedObdCommand("04")
                    res.onSuccess {
                        lastScannedDtcCodes = emptyList()
                        lastDtcSummary = "Skasowano błędy (Mode 04)"
                        updateDiagGroupUi()
                        appendLog("Wysłano komendę kasowania DTC (04).")
                        parentDialogToDismiss?.dismiss()
                    }.onFailure { err ->
                        appendLog("Błąd kasowania DTC: ${err.message}")
                    }
                }
            }
        }
        styleRoundedCard(
            clearBtn,
            fillColor = Color.parseColor("#DC2626"),
            strokeColor = Color.parseColor("#B91C1C"),
            radiusDp = 12f
        )

        btnRow.addView(cancelBtn)
        btnRow.addView(clearBtn)
        box.addView(titleTv)
        box.addView(msgTv)
        box.addView(btnRow)

        confirmDialogRef = showStyledCardDialog(box)
    }

    private fun buildFuelTripTabView() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        val oldHeaderRow = binding.tvEngineStateBadge.parent as? ViewGroup
        val parent = oldHeaderRow?.parent as? ViewGroup ?: return
        val insertIndex = parent.indexOfChild(oldHeaderRow).coerceAtLeast(0)

        fuelTripGroupToggleBtn = Button(this).apply {
            text = "⛽ Paliwo i komputer podróży ▲"
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAllCaps(false)
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (13 * density).toInt(), pad, (13 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            setOnClickListener {
                isFuelTripGroupExpanded = !isFuelTripGroupExpanded
                updateFuelTripGroupState(animated = true)
            }
        }

        parent.removeView(oldHeaderRow)
        parent.addView(fuelTripGroupToggleBtn, insertIndex)
    }

    private fun applyBiggerTypographyAndIcons() {
        if (::oilGroupToggleBtn.isInitialized) {
            oilGroupToggleBtn.textSize = 15.5f
            tvOilMileageTitle.textSize = 12.5f
            tvOilMileagePercent.textSize = 23f
            tvOilMileageValue.textSize = 14.5f
            tvOilScaleMin.textSize = 12f
            tvOilScaleMax.textSize = 12f
            tvOilTempCardTitle.textSize = 12.5f
            tvOilTempCardValue.textSize = 22.5f
            tvOilTempCardHint.textSize = 12f
            if (::oilProgressBar.isInitialized) {
                oilProgressBar.scaleY = 1.15f
            }
        }

        binding.tvInstantFuelTitle.textSize = 13f
        binding.tvInstantFuel100.textSize = 31f
        binding.tvInstantFuelUnit.textSize = 14f
        binding.tvFuelPerHour.textSize = 14f
        binding.tvMafInfo.textSize = 12.5f

        binding.tvTripCurrentTitle.textSize = 13f
        binding.tvTripElapsedTime.textSize = 13f
        binding.tvTripAvgFuel.textSize = 25f
        binding.tvTripAvgUnit.textSize = 14f
        binding.tvTripDistance.textSize = 14f
        binding.tvTripFuelUsed.textSize = 14f
        binding.btnSaveTrip.textSize = 13.5f
        binding.btnResetTrip.textSize = 13.5f

        binding.tvLastTripTitle.textSize = 13f
        binding.tvLastTripMeta.textSize = 12.5f
        binding.tvLastTripDistance.textSize = 23f
        binding.tvLastTripUnit.textSize = 14f
        binding.tvLastTripAvg.textSize = 13.5f
        binding.tvLastTripFuel.textSize = 13.5f
        binding.tvLastTripHint.textSize = 12f

        binding.tvTripHistoryTitle.textSize = 13.5f
        binding.tvTripHistoryToggleLabel.textSize = 13f
        binding.btnClearTripHistory.textSize = 12.5f
    }

    private fun buildOilGroupViews() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        oilGroupToggleBtn = Button(this).apply {
            text = "🛢️ Olej ▼"
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAllCaps(false)
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (13 * density).toInt(), pad, (13 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            setOnClickListener {
                isOilGroupExpanded = !isOilGroupExpanded
                updateOilGroupUi(animated = true)
            }
        }

        oilGroupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            visibility = View.GONE
        }

        val mileageHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        tvOilMileageTitle = TextView(this).apply {
            text = "INTERWAŁ OLEJOWY (ELM327 · 0–30 000 KM)"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        tvOilMileagePercent = TextView(this).apply {
            text = "—%"
            textSize = 23f
            setTypeface(typeface, Typeface.BOLD)
        }

        mileageHeaderRow.addView(tvOilMileageTitle)
        mileageHeaderRow.addView(tvOilMileagePercent)

        tvOilMileageValue = TextView(this).apply {
            text = "Oczekiwanie na odczyt interwału oleju z ELM327..."
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }
        }

        oilProgressBar = DpfBarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (22 * density).toInt()
            )
        }

        val scaleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }

        tvOilScaleMin = TextView(this).apply {
            text = "0% (0 km)"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        tvOilScaleMax = TextView(this).apply {
            text = "100% (30 000 km)"
            textSize = 12f
        }

        scaleRow.addView(tvOilScaleMin)
        scaleRow.addView(tvOilScaleMax)

        oilTempBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                (12 * density).toInt(),
                (10 * density).toInt(),
                (12 * density).toInt(),
                (10 * density).toInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * density).toInt()
            }
            setOnClickListener { fetchOilTempOnce() }
        }

        tvOilTempCardTitle = TextView(this).apply {
            text = "🌡️ TEMPERATURA OLEJU"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
        }

        tvOilTempCardValue = TextView(this).apply {
            text = "— °C"
            textSize = 22.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        tvOilTempCardHint = TextView(this).apply {
            text = "Skala interwału: 0–30 000 km (ELM327) · Norma temp.: ~90–108 °C · Dotknij, aby odświeżyć"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        oilTempBox.addView(tvOilTempCardTitle)
        oilTempBox.addView(tvOilTempCardValue)
        oilTempBox.addView(tvOilTempCardHint)

        oilGroupPanel.addView(mileageHeaderRow)
        oilGroupPanel.addView(tvOilMileageValue)
        oilGroupPanel.addView(oilProgressBar)
        oilGroupPanel.addView(scaleRow)
        oilGroupPanel.addView(oilTempBox)

        val tripHistoryCard = binding.cardTripHistory
        val targetParent = tripHistoryCard.parent as? ViewGroup
        if (targetParent != null) {
            val idx = targetParent.indexOfChild(tripHistoryCard) + 1
            targetParent.addView(oilGroupToggleBtn, idx)
            targetParent.addView(oilGroupPanel, idx + 1)
        }
    }

    private fun findCommonParentAndTopViews(views: List<View>): Pair<ViewGroup, List<View>>? {
        if (views.isEmpty()) return null
        val chains = views.map { start ->
            val chain = mutableListOf<View>()
            var cur: View? = start
            while (cur != null) {
                chain.add(cur)
                cur = cur.parent as? View
            }
            chain
        }
        val firstChain = chains.first()
        var commonParent: ViewGroup? = null
        for (candidate in firstChain) {
            val vg = candidate as? ViewGroup ?: continue
            if (chains.all { ch -> ch.contains(vg) }) {
                commonParent = vg
                break
            }
        }
        val parent = commonParent ?: return null

        val topChildren = views.mapNotNull { start ->
            var cur: View = start
            while (cur.parent != null && cur.parent != parent) {
                cur = cur.parent as? View ?: break
            }
            if (cur.parent == parent) cur else null
        }.distinct()

        if (topChildren.isEmpty()) return null
        return parent to topChildren
    }

    private fun buildDpfGroupViews() {
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val gap = (10 * density).toInt()

        val dpfSourceViews = listOf<View>(
            binding.tvDpfSectionHeader,
            binding.cardDpfSoot,
            binding.cardDpfRegen,
            binding.cardDpfDistance,
            binding.cardDpfTemp,
            binding.cardDpfDiff
        )

        val resolved = findCommonParentAndTopViews(dpfSourceViews) ?: return
        val container = resolved.first
        val viewsToMove = resolved.second

        val firstMoveIdx = viewsToMove.minOf { container.indexOfChild(it) }.coerceAtLeast(0)

        dpfGroupToggleBtn = Button(this).apply {
            text = "🫧 Filtr DPF ▲"
            textAlignment = View.TEXT_ALIGNMENT_TEXT_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setAllCaps(false)
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(pad, (12 * density).toInt(), pad, (12 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            setOnClickListener {
                isDpfGroupExpanded = !isDpfGroupExpanded
                updateDpfGroupState(animated = true)
            }
        }

        dpfGroupContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }

        viewsToMove.forEach { v ->
            container.removeView(v)
            dpfGroupContent.addView(v)
        }

        container.addView(dpfGroupToggleBtn, firstMoveIdx)
        container.addView(dpfGroupContent, firstMoveIdx + 1)
    }

    private fun updateDpfGroupState(animated: Boolean = true) {
        if (!::dpfGroupToggleBtn.isInitialized || !::dpfGroupContent.isInitialized) return
        dpfGroupToggleBtn.text = if (isDpfGroupExpanded) {
            "🫧 Filtr DPF ▲"
        } else {
            "🫧 Filtr DPF ▼"
        }
        if (animated) {
            setPanelVisibilityAnimated(dpfGroupContent, isDpfGroupExpanded)
        } else {
            dpfGroupContent.visibility = if (isDpfGroupExpanded) View.VISIBLE else View.GONE
        }
    }

    private fun updateOilGroupUi(animated: Boolean = false) {
        if (!::oilGroupToggleBtn.isInitialized) return
        val dark = resolveDarkTheme()

        oilGroupToggleBtn.text = if (isOilGroupExpanded) {
            "🛢️ Olej ▲"
        } else {
            "🛢️ Olej ▼"
        }
        if (animated) {
            setPanelVisibilityAnimated(oilGroupPanel, isOilGroupExpanded)
        } else {
            oilGroupPanel.visibility = if (isOilGroupExpanded) View.VISIBLE else View.GONE
        }

        val usedPct = ecuOilUsedPercent
        val remPct = ecuOilRemainingPercent

        if (usedPct != null || remPct != null) {
            val effectiveRem = (remPct ?: (100 - (usedPct ?: 100))).coerceIn(0, 100)
            val effectiveUsed = (100 - effectiveRem).coerceIn(0, 100)
            val remKm = ((effectiveRem / 100.0) * OIL_INTERVAL_MAX_KM).toInt().coerceAtLeast(0)
            val usedKm = ((effectiveUsed / 100.0) * OIL_INTERVAL_MAX_KM).toInt().coerceAtLeast(0)

            oilProgressBar.setDpfPercent(effectiveUsed, threshold = alertSootThreshold)

            val pctColor = when {
                effectiveUsed >= 90 -> Color.parseColor("#DC2626")
                effectiveUsed >= 75 -> Color.parseColor("#EA580C")
                effectiveUsed >= 50 -> Color.parseColor("#D97706")
                else -> Color.parseColor("#16A34A")
            }

            tvOilMileagePercent.text = "$effectiveUsed%"
            tvOilMileagePercent.setTextColor(pctColor)

            val srcLabel = ecuOilDidSource?.let { " · PID $it" } ?: ""
            tvOilMileageValue.text =
                "Pozostało: $effectiveRem% (~$remKm km) · Zużyto: ~$usedKm km / 30 000 km$srcLabel"
        } else {
            oilProgressBar.setDpfPercent(0, threshold = alertSootThreshold)
            tvOilMileagePercent.text = "—%"
            tvOilMileagePercent.setTextColor(Color.parseColor(if (dark) "#9CA3AF" else "#6B7280"))
            tvOilMileageValue.text = "Brak odczytu interwału oleju z ELM327 (skala 0–30 000 km)"
        }

        refreshThermalIndicatorsUi()
    }

    private fun updateFuelTripGroupState(animated: Boolean = true) {
        val vis = if (isFuelTripGroupExpanded) View.VISIBLE else View.GONE
        val cards = listOf(
            binding.cardInstantFuel,
            binding.cardTripCurrent,
            binding.cardLastTrip,
            binding.cardTripHistory
        )
        cards.forEach { card ->
            if (animated) {
                setPanelVisibilityAnimated(card, isFuelTripGroupExpanded)
            } else {
                card.visibility = vis
            }
        }

        if (::fuelTripGroupToggleBtn.isInitialized) {
            fuelTripGroupToggleBtn.text = if (isFuelTripGroupExpanded) {
                "⛽ Paliwo i komputer podróży ▲"
            } else {
                "⛽ Paliwo i komputer podróży ▼"
            }
        }
    }

    private fun saveTripToPhoneFile(index: Int, trip: SavedTrip) {
        val timeFormatted = formatTripDuration(trip.durationSec)
        val distText = "%.1f km".format(trip.distanceKm).replace('.', ',')
        val avgText = "%.1f l/100".format(trip.avgL100).replace('.', ',')
        val fuelText = "%.2f l".format(trip.fuelLiters).replace('.', ',')
        val safeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_Trasa_${index + 1}_$safeStamp.txt"

        val content = buildString {
            appendLine("Insignia Diag (2.0 CDTi A20DTH) - Zapis trasy")
            appendLine("Pozycja w historii: #${index + 1}")
            appendLine("Data i powód: ${trip.timestamp}")
            appendLine("Dystans: $distText")
            appendLine("Średnie spalanie: $avgText")
            appendLine("Spalone paliwo: $fuelText")
            appendLine("Czas trwania: $timeFormatted")
        }

        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                outFile.writeText(content, Charsets.UTF_8)
                appendLog("Zapisano na telefonie w Pobrane: $fileName")
                return
            }
        } catch (_: Exception) {
        }

        try {
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(content, Charsets.UTF_8)
            appendLog("Zapisano plik trasy: ${outFile.absolutePath}")
        } catch (err: Exception) {
            appendLog("Błąd zapisu trasy na telefonie: ${err.message}")
        }
    }

    private fun startReconnectWatchdog() {
        reconnectWatchdogJob?.cancel()
        reconnectWatchdogJob = lifecycleScope.launch {
            while (isActive) {
                delay(4_000L)
                val actuallyConnected = elmManager.isConnected()
                if (isConnectedNow && !actuallyConnected) {
                    isConnectedNow = false
                    updateConnectionUi()
                    updateLiveConnectionNotification()
                    updateHomeWidgets()
                    if (!lastSavedDeviceAddress.isNullOrBlank()) {
                        connectToLastSavedDevice()
                    }
                } else if (!isConnectedNow && actuallyConnected) {
                    isConnectedNow = true
                    updateConnectionUi()
                    updateLiveConnectionNotification()
                    updateHomeWidgets()
                }
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val liveChannel = NotificationChannel(
            CHANNEL_LIVE_ID,
            "Status połączenia i jazdy",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Stałe powiadomienie o połączeniu aplikacji z autem podczas jazdy"
        }

        val tripChannel = NotificationChannel(
            CHANNEL_TRIP_ID,
            "Trasy i spalanie",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Powiadomienia o przejechanej trasie: kilometry, czas i spalone paliwo"
        }

        val dpfChannel = NotificationChannel(
            CHANNEL_DPF_ID,
            "Regeneracja filtra DPF",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Powiadomienia o zapełnieniu filtra DPF i postępie wypalania"
        }

        manager.createNotificationChannel(liveChannel)
        manager.createNotificationChannel(tripChannel)
        manager.createNotificationChannel(dpfChannel)
    }

    private fun requestNotificationsPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun updateLiveConnectionNotification() {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val connected = isConnectedNow || elmManager.isConnected()
        val devName = selectedDevice?.name ?: selectedDevice?.address ?: lastSavedDeviceName ?: "ELM327"
        val speedVal = lastSpeed ?: 0
        val distText = "%.1f km".format(tripDistanceKm).replace('.', ',')
        val sootText = lastSootPercent?.let { "DPF $it%" } ?: "DPF —"
        val regenText = lastRegenProgress?.let { " · Wypalanie $it%" } ?: ""

        val title = if (connected) {
            "Połączono z autem · $devName"
        } else {
            "Aplikacja niepołączona · Oczekiwanie na BT"
        }

        val text = if (connected) {
            "Jazda aktywna ($speedVal km/h) · Trasa: $distText · $sootText$regenText"
        } else {
            "Dotknij aplikację, aby połączyć z adapterem OBD"
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_LIVE_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setOngoing(connected)
            .setAutoCancel(!connected)
            .build()

        manager.notify(NOTIF_ID_LIVE_STATUS, notification)
    }

    private fun updateHomeWidgets() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        val connected = isConnectedNow || elmManager.isConnected()
        InsigniaDiagWidgetProvider.pushAllWidgets(
            context = this,
            appWidgetManager = manager,
            connected = connected,
            sootPercent = lastSootPercent,
            coolantC = lastCoolantC,
            oilTempC = lastOilTempC,
            rpm = lastRpm,
            speedKmh = lastSpeed,
            tripKm = tripDistanceKm,
            tripAvgL100 = if (tripDistanceKm >= 0.1) (tripFuelLiters * 100.0) / tripDistanceKm else null,
            fuelPerHour = lastMafGs?.let { maf ->
                if ((lastRpm ?: 0.0) >= 400.0) (((maf / 16.5) * 3600.0) / 835.0) * dieselMafFuelFactor else 0.0
            }
        )
    }

    private fun formatTripDuration(durationSec: Long): String {
        val hours = durationSec / 3600L
        val mins = (durationSec / 60L) % 60L
        val secs = durationSec % 60L
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    private fun sendTripCompletedNotification(trip: SavedTrip) {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val distText = "%.1f km".format(trip.distanceKm).replace('.', ',')
        val timeText = formatTripDuration(trip.durationSec)
        val fuelText = "%.2f l".format(trip.fuelLiters).replace('.', ',')
        val avgText = "%.1f l/100".format(trip.avgL100).replace('.', ',')

        val body = "Dystans: $distText · Czas: $timeText · Paliwo: $fuelText ($avgText)"

        val notification = NotificationCompat.Builder(this, CHANNEL_TRIP_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Trasa zakończona · $distText")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        val id = nextTripNotifId++
        if (nextTripNotifId > 3999) nextTripNotifId = 3000
        manager.notify(id, notification)
    }

    private fun updateDpfRegenNotification(
        sootPercent: Int?,
        regenProgressPercent: Int,
        egtTempC: Int?
    ) {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val sootLabel = sootPercent?.let { "$it%" } ?: "—"
        val progressClamped = regenProgressPercent.coerceIn(0, 100)
        val egtLabel = egtTempC?.let { " · $it°C" } ?: ""

        val text = "Zapełnienie DPF: $sootLabel · Wypalanie: $progressClamped%$egtLabel"

        val notification = NotificationCompat.Builder(this, CHANNEL_DPF_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Wypalanie DPF: $progressClamped% (zapełnienie $sootLabel)")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setProgress(100, progressClamped, false)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()

        manager.notify(NOTIF_ID_DPF_REGEN, notification)
    }

    private fun sendDpfRegenFinishedNotification(sootPercent: Int?) {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIF_ID_DPF_REGEN)

        val sootLabel = sootPercent?.let { "$it%" } ?: "—"
        val text = "Wypalanie zakończone (100%) · Aktualne zapełnienie DPF: $sootLabel"

        val notification = NotificationCompat.Builder(this, CHANNEL_DPF_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Wypalanie DPF zakończone · Zapełnienie $sootLabel")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIF_ID_DPF_REGEN + 1, notification)
    }

    private fun cancelDpfNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIF_ID_DPF_REGEN)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                adjustSoundVolumeBy(stepPercent = 10)
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                adjustSoundVolumeBy(stepPercent = -10)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun adjustSoundVolumeBy(stepPercent: Int) {
        val next = (soundVolumePercent + stepPercent).coerceIn(0, 100)
        soundVolumePercent = next
        if (next <= 0) {
            soundsEnabled = false
        } else if (stepPercent > 0) {
            soundsEnabled = true
        }
        rebuildToneGenerator()
        saveSoundSettings()
        updateSoundUi()

        if (soundsEnabled && soundVolumePercent > 0) {
            playSound(SoundEvent.TRIP_SAVED)
            appendLog("Głośność: ${soundVolumePercent}%")
        } else {
            appendLog("Dźwięk: wyciszony")
        }
    }

    private fun setSoundEnabledState(enabled: Boolean, playFeedback: Boolean) {
        soundsEnabled = enabled
        rebuildToneGenerator()
        saveSoundSettings()
        updateSoundUi()
        if (enabled && playFeedback) {
            playSound(SoundEvent.BT_CONNECTED)
        }
    }

    private fun rebuildToneGenerator() {
        toneGenerator?.release()
        toneGenerator = null
        if (!soundsEnabled || soundVolumePercent <= 0) return
        try {
            val vol = soundVolumePercent.coerceIn(1, 100)
            toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
        } catch (_: Exception) {
            toneGenerator = null
        }
    }

    private fun loadSoundSettings() {
        soundsEnabled = prefs.getBoolean("sounds_enabled", true)
        soundVolumePercent = prefs.getInt("sound_volume_percent", 85).coerceIn(0, 100)
    }

    private fun saveSoundSettings() {
        prefs.edit()
            .putBoolean("sounds_enabled", soundsEnabled)
            .putInt("sound_volume_percent", soundVolumePercent)
            .apply()
    }

    private fun updateSoundUi() {
        val dark = resolveDarkTheme()
        val effectiveActive = soundsEnabled && soundVolumePercent > 0

        isUpdatingVolumeUi = true
        binding.seekBarSoundVolume.progress = soundVolumePercent
        isUpdatingVolumeUi = false

        binding.tvVolumeLabel.text = "Głośność dźwięków: ${soundVolumePercent}%"
        binding.tvSoundTabSummary.text = if (effectiveActive) {
            "Dźwięk · Głośność: ${soundVolumePercent}%"
        } else {
            "Wyciszenie"
        }

        val activeTint = Color.parseColor(if (dark) "#2563EB" else "#1D4ED8")
        val inactiveTint = Color.parseColor(if (dark) "#2E3D59" else "#F3F4F6")
        val inactiveText = Color.parseColor(if (dark) "#D1D5DB" else "#374151")

        if (!effectiveActive) {
            binding.btnSoundMute.backgroundTintList = ColorStateList.valueOf(activeTint)
            binding.btnSoundMute.setTextColor(Color.WHITE)
            binding.btnSoundUnmute.backgroundTintList = ColorStateList.valueOf(inactiveTint)
            binding.btnSoundUnmute.setTextColor(inactiveText)
        } else {
            binding.btnSoundUnmute.backgroundTintList = ColorStateList.valueOf(activeTint)
            binding.btnSoundUnmute.setTextColor(Color.WHITE)
            binding.btnSoundMute.backgroundTintList = ColorStateList.valueOf(inactiveTint)
            binding.btnSoundMute.setTextColor(inactiveText)
        }

        val alphaControls = if (effectiveActive) 1f else 0.55f
        binding.layoutVolumeControls.alpha = alphaControls
        binding.seekBarSoundVolume.alpha = alphaControls
    }

    private fun playSound(event: SoundEvent) {
        if (!soundsEnabled || soundVolumePercent <= 0) return
        if (toneGenerator == null) {
            rebuildToneGenerator()
        }
        val tg = toneGenerator ?: return

        lifecycleScope.launch {
            try {
                when (event) {
                    SoundEvent.BT_CONNECTED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
                    }
                    SoundEvent.BT_DISCONNECTED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_NACK, 140)
                    }
                    SoundEvent.TRIP_SAVED -> {
                        tg.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                    }
                    SoundEvent.DPF_REGEN_START -> {
                        tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
                        delay(280L)
                        tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 220)
                    }
                    SoundEvent.HIGH_THRESHOLD -> {
                        tg.startTone(ToneGenerator.TONE_SUP_ERROR, 260)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun evaluateThresholdAlerts(sootPercent: Int?, egtTempC: Int?) {
        val coolantOver = (lastCoolantC ?: 0) >= alertCoolantThreshold
        val oilOver = (lastOilTempC ?: 0) >= alertOilThreshold
        val egtOver = (egtTempC ?: 0) >= alertEgtThreshold
        val sootOver = (sootPercent ?: 0) >= alertSootThreshold

        val anyHigh = coolantOver || oilOver || egtOver || sootOver
        if (anyHigh && !highThresholdAlerted) {
            highThresholdAlerted = true
            playSound(SoundEvent.HIGH_THRESHOLD)
        } else if (!anyHigh) {
            highThresholdAlerted = false
        }
    }

    private fun startThemeWatcher() {
        themeWatcherJob?.cancel()
        themeWatcherJob = lifecycleScope.launch {
            while (isActive) {
                if (themeMode == ThemeMode.AUTO) {
                    applyThemeNow()
                }
                delay(30_000L)
            }
        }
    }

    private fun isNightBySchedule(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 19 || hour < 6
    }

    private fun resolveDarkTheme(): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> isNightBySchedule()
        }
    }

    private fun loadThemeMode() {
        val raw = prefs.getString("theme_mode", ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name
        themeMode = try {
            ThemeMode.valueOf(raw)
        } catch (_: Exception) {
            ThemeMode.AUTO
        }
    }

    private fun saveThemeMode() {
        prefs.edit().putString("theme_mode", themeMode.name).apply()
    }

    private fun styleRoundedCard(
        view: View,
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float = 14f,
        topRadiusDp: Float? = null,
        bottomRadiusDp: Float? = null
    ) {
        val density = resources.displayMetrics.density
        val t = (topRadiusDp ?: radiusDp) * density
        val b = (bottomRadiusDp ?: radiusDp) * density
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b)
            setColor(fillColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
        view.background = drawable
    }

    private fun applyThemeNow() {
        val dark = resolveDarkTheme()
        binding.cardDpfWarning.visibility = View.GONE

        val bgCard = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val bgSubCard = Color.parseColor(if (dark) "#1A2336" else "#F9FAFB")
        val bgSoft = Color.parseColor(if (dark) "#2E3D59" else "#E5E7EB")
        val bgSettingsPanel = Color.parseColor(if (dark) "#1E293B" else "#E2E8F0")
        val strokeSettingsPanel = Color.parseColor(if (dark) "#3B4D6B" else "#CBD5E1")

        val fuelTabFill = Color.parseColor(if (dark) "#2B1E0D" else "#FEF3C7")
        val fuelTabStroke = Color.parseColor(if (dark) "#92400E" else "#F59E0B")

        val oilTabFill = Color.parseColor(if (dark) "#2A2110" else "#FFEDD5")
        val oilTabStroke = Color.parseColor(if (dark) "#9A3412" else "#EA580C")

        val dpfTabFill = Color.parseColor(if (dark) "#0F2638" else "#E0F2FE")
        val dpfTabStroke = Color.parseColor(if (dark) "#0369A1" else "#0284C7")

        val diagTabFill = Color.parseColor(if (dark) "#1E1B4B" else "#EDE9FE")
        val diagTabStroke = Color.parseColor(if (dark) "#5B21B6" else "#7C3AED")

        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
        val textMedium = Color.parseColor(if (dark) "#E5E7EB" else "#374151")
        val dividerCol = Color.parseColor(if (dark) "#263248" else "#E5E7EB")
        val settingsDividerCol = Color.parseColor(if (dark) "#3B4D6B" else "#CBD5E1")

        binding.rootFrame.setBackgroundColor(Color.TRANSPARENT)
        binding.mainScrollView.setBackgroundColor(Color.TRANSPARENT)

        val cards = listOf(
            binding.cardTopHeader,
            binding.cardRpm,
            binding.cardSpeed,
            binding.cardCoolant,
            binding.cardBoost,
            binding.cardVoltage,
            binding.cardOilTemp,
            binding.cardDpfSoot,
            binding.cardDpfRegen,
            binding.cardDpfDistance,
            binding.cardDpfTemp,
            binding.cardDpfDiff,
            binding.tvLog
        )
        cards.forEach { styleRoundedCard(it, fillColor = bgCard, strokeColor = dividerCol) }

        if (::cardMainFuelTank.isInitialized) {
            listOf(cardMainFuelTank, cardMainIat, cardMainRail, cardMainEgr, cardMainMaf).forEach {
                styleRoundedCard(it, fillColor = bgCard, strokeColor = dividerCol)
            }
            listOf(
                tvMainFuelTankTitle, tvMainFuelTankHint,
                tvMainIatTitle, tvMainIatHint,
                tvMainRailTitle, tvMainRailHint,
                tvMainEgrTitle, tvMainEgrHint,
                tvMainMafTitle, tvMainMafHint
            ).forEach { it.setTextColor(textSecondary) }
            updateMainExtraCardsUi()
        }

        styleRoundedCard(
            binding.cardInstantFuel,
            fillColor = bgCard,
            strokeColor = dividerCol,
            topRadiusDp = 14f,
            bottomRadiusDp = 4f
        )
        styleRoundedCard(
            binding.cardTripCurrent,
            fillColor = bgCard,
            strokeColor = dividerCol,
            topRadiusDp = 4f,
            bottomRadiusDp = 4f
        )
        styleRoundedCard(
            binding.cardLastTrip,
            fillColor = bgCard,
            strokeColor = dividerCol,
            topRadiusDp = 4f,
            bottomRadiusDp = 4f
        )
        styleRoundedCard(
            binding.cardTripHistory,
            fillColor = bgCard,
            strokeColor = dividerCol,
            topRadiusDp = 4f,
            bottomRadiusDp = 14f
        )

        if (::fuelTripGroupToggleBtn.isInitialized) {
            styleRoundedCard(
                fuelTripGroupToggleBtn,
                fillColor = fuelTabFill,
                strokeColor = fuelTabStroke,
                radiusDp = 14f
            )
            fuelTripGroupToggleBtn.backgroundTintList = null
            fuelTripGroupToggleBtn.setTextColor(textPrimary)
        }

        if (::oilGroupToggleBtn.isInitialized) {
            styleRoundedCard(
                oilGroupToggleBtn,
                fillColor = oilTabFill,
                strokeColor = oilTabStroke,
                radiusDp = 14f
            )
            oilGroupToggleBtn.backgroundTintList = null
            oilGroupToggleBtn.setTextColor(textPrimary)

            styleRoundedCard(
                oilGroupPanel,
                fillColor = bgCard,
                strokeColor = oilTabStroke,
                radiusDp = 14f
            )
            styleRoundedCard(
                oilTempBox,
                fillColor = bgSubCard,
                strokeColor = dividerCol,
                radiusDp = 12f
            )
            tvOilMileageTitle.setTextColor(textSecondary)
            tvOilMileageValue.setTextColor(textPrimary)
            tvOilScaleMin.setTextColor(textSecondary)
            tvOilScaleMax.setTextColor(textSecondary)
            tvOilTempCardTitle.setTextColor(textSecondary)
            tvOilTempCardHint.setTextColor(textSecondary)
        }

        if (::dpfGroupToggleBtn.isInitialized) {
            styleRoundedCard(
                dpfGroupToggleBtn,
                fillColor = dpfTabFill,
                strokeColor = dpfTabStroke,
                radiusDp = 14f
            )
            dpfGroupToggleBtn.backgroundTintList = null
            dpfGroupToggleBtn.setTextColor(textPrimary)
        }

        if (::diagGroupToggleBtn.isInitialized) {
            styleRoundedCard(
                diagGroupToggleBtn,
                fillColor = diagTabFill,
                strokeColor = diagTabStroke,
                radiusDp = 14f
            )
            diagGroupToggleBtn.backgroundTintList = null
            diagGroupToggleBtn.setTextColor(textPrimary)

            styleRoundedCard(
                diagGroupPanel,
                fillColor = bgCard,
                strokeColor = diagTabStroke,
                radiusDp = 14f
            )
        }

        styleRoundedCard(
            binding.layoutSettingsPanel,
            fillColor = bgSettingsPanel,
            strokeColor = strokeSettingsPanel
        )

        if (::tvFuelFactorLabel.isInitialized) {
            tvFuelFactorLabel.setTextColor(textPrimary)
            tvThresholdsSummary.setTextColor(textMedium)
            styleModernSeekBar(seekBarFuelFactor, Color.parseColor("#10B981"), dark)
        }
        styleModernSeekBar(binding.seekBarSoundVolume, Color.parseColor("#3B82F6"), dark)

        binding.settingsDivider.setBackgroundColor(settingsDividerCol)
        binding.soundDivider.setBackgroundColor(settingsDividerCol)
        binding.tvSelectedDevice.setBackgroundColor(bgSoft)
        binding.btnCycleTheme.setBackgroundColor(bgSoft)
        binding.btnDisconnect.backgroundTintList = ColorStateList.valueOf(bgSoft)
        binding.btnResetTrip.backgroundTintList = ColorStateList.valueOf(bgSoft)
        binding.tvFuelPerHour.setBackgroundColor(bgSoft)

        val primaryTexts = listOf(
            binding.tvAppTitle,
            binding.tvRpmValue,
            binding.tvRpmLabel,
            binding.tvSpeedValue,
            binding.tvSpeedLabel,
            binding.tvBoostValue,
            binding.tvVoltageValue,
            binding.tvDpfSectionHeader,
            binding.tvDpfDistanceValue,
            binding.tvDpfTempValue,
            binding.tvDpfDiffValue,
            binding.tvInstantFuel100,
            binding.tvTripAvgFuel,
            binding.tvLastTripDistance,
            binding.tvTripHistoryTitle,
            binding.tvSelectedDevice,
            binding.btnCycleTheme,
            binding.tvSettingsBtTitle,
            binding.tvSettingsThemeTitle,
            binding.tvSoundTabTitle
        )
        primaryTexts.forEach { it.setTextColor(textPrimary) }

        val secondaryTexts = listOf(
            binding.tvQuickConnSummary,
            binding.tvRpmSub,
            binding.tvSpeedUnit,
            binding.tvCoolantTitle,
            binding.tvCoolantHint,
            binding.tvBoostTitle,
            binding.tvMapInfo,
            binding.tvVoltageTitle,
            binding.tvVoltageHint,
            binding.tvOilTempTitle,
            binding.tvOilTempHint,
            binding.tvDpfSectionSub,
            binding.tvDpfSootTitle,
            binding.tvDpfScaleMin,
            binding.tvDpfScaleMax,
            binding.tvDpfStatusHint,
            binding.tvRegenTitle,
            binding.tvRegenHint,
            binding.tvDpfDistTitle,
            binding.tvDpfDistHint,
            binding.tvDpfTempTitle,
            binding.tvDpfTempHint,
            binding.tvDpfDiffTitle,
            binding.tvDpfDiffHint,
            binding.tvInstantFuelTitle,
            binding.tvMafInfo,
            binding.tvTripCurrentTitle,
            binding.tvLastTripTitle,
            binding.tvLastTripHint,
            binding.tvBtTabSummary,
            binding.tvBtTabArrow,
            binding.tvThemeTabSummary,
            binding.tvThemeTabArrow,
            binding.tvSoundTabSummary,
            binding.tvSoundTabArrow,
            binding.tvVolumeHwHint,
            binding.tvThemeHint
        )
        secondaryTexts.forEach { it.setTextColor(textSecondary) }

        val mediumTexts = listOf(
            binding.tvInstantFuelUnit,
            binding.tvTripElapsedTime,
            binding.tvTripAvgUnit,
            binding.tvTripDistance,
            binding.tvTripFuelUsed,
            binding.tvLastTripUnit,
            binding.tvLastTripAvg,
            binding.tvLastTripFuel,
            binding.tvVolumeLabel,
            binding.tvLog
        )
        mediumTexts.forEach { it.setTextColor(textMedium) }

        val rpmNeedleHex = if (dark) "#F9FAFB" else "#111827"
        binding.gaugeRpm.configure(min = 0f, max = 5000f, activeHex = rpmNeedleHex, dangerZone = true)
        binding.gaugeSpeed.configure(min = 0f, max = 240f, activeHex = "#3B82F6", dangerZone = false)

        val modeLabel = when (themeMode) {
            ThemeMode.LIGHT -> "Jasny"
            ThemeMode.DARK -> "Ciemny"
            ThemeMode.AUTO -> if (dark) "Auto (Noc)" else "Auto (Dzień)"
        }
        binding.tvThemeTabSummary.text = when (themeMode) {
            ThemeMode.LIGHT -> "Jasny"
            ThemeMode.DARK -> "Ciemny"
            ThemeMode.AUTO -> if (dark) "Auto · Noc (19:00–06:00)" else "Auto · Dzień (06:00–19:00)"
        }
        binding.btnCycleTheme.text = when (themeMode) {
            ThemeMode.LIGHT -> "☀️ Jasny"
            ThemeMode.DARK -> "🌙 Ciemny"
            ThemeMode.AUTO -> if (dark) "🌙 Auto (Noc)" else "☀️ Auto (Dzień)"
        }
        binding.tvThemeHint.text = "Tryb: $modeLabel · Auto: dzień 06:00–19:00, noc 19:00–06:00"

        val activeBtnTint = Color.parseColor(if (dark) "#2563EB" else "#1D4ED8")
        val inactiveBtnTint = Color.parseColor(if (dark) "#2E3D59" else "#F3F4F6")
        val inactiveBtnText = Color.parseColor(if (dark) "#D1D5DB" else "#374151")

        listOf(
            binding.btnThemeLight to (themeMode == ThemeMode.LIGHT),
            binding.btnThemeDark to (themeMode == ThemeMode.DARK),
            binding.btnThemeAuto to (themeMode == ThemeMode.AUTO)
        ).forEach { (btn, selected) ->
            btn.backgroundTintList = ColorStateList.valueOf(
                if (selected) activeBtnTint else inactiveBtnTint
            )
            btn.setTextColor(if (selected) Color.WHITE else inactiveBtnText)
        }

        if (::backdropView.isInitialized) {
            backdropView.alpha = if (dark) 0.90f else 0.78f
            backdropView.setTheme(dark)
        }
        if (::tvCornerClock.isInitialized) {
            tvCornerClock.text = formatCurrentClock()
            tvCornerClock.setTextColor(Color.parseColor(if (dark) "#93C5FD" else "#1D4ED8"))
            styleRoundedCard(
                tvCornerClock,
                fillColor = Color.parseColor(if (dark) "#1E293B" else "#EFF6FF"),
                strokeColor = Color.parseColor(if (dark) "#3B82F6" else "#93C5FD"),
                radiusDp = 10f
            )
        }

        refreshThermalIndicatorsUi()
        updateFuelTripGroupState(animated = false)
        updateOilGroupUi(animated = false)
        updateDpfGroupState(animated = false)
        updateDpfStatsUi()
        updateDiagGroupState(animated = false)
        updateDiagGroupUi()
        updateLiveChartsUi(animated = false)
        updateCalibrationAndThresholdsUi()
        updateSoundUi()
        updateConnectionUi()
        renderTripHistory()
    }

    private fun loadSavedDevice() {
        lastSavedDeviceName = prefs.getString("last_bt_name", null)
        lastSavedDeviceAddress = prefs.getString("last_bt_address", null)
    }

    @SuppressLint("MissingPermission")
    private fun saveLastDevice(device: BluetoothDevice) {
        val name = device.name ?: device.address
        lastSavedDeviceName = name
        lastSavedDeviceAddress = device.address
        prefs.edit()
            .putString("last_bt_name", name)
            .putString("last_bt_address", device.address)
            .apply()
    }

    @SuppressLint("MissingPermission")
    private fun connectToLastSavedDevice() {
        val addr = lastSavedDeviceAddress
        if (addr.isNullOrBlank()) {
            ensurePermissionsAndPickDevice()
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            appendLog("Włącz Bluetooth w telefonie.")
            return
        }
        val dev = adapter.bondedDevices?.firstOrNull { it.address.equals(addr, ignoreCase = true) }
        if (dev != null) {
            selectedDevice = dev
            connectToDevice(dev)
        } else {
            appendLog("Nie znaleziono zapisanego urządzenia ($addr) wśród sparowanych.")
            ensurePermissionsAndPickDevice()
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateConnectionUi() {
        val dark = resolveDarkTheme()
        val displayDevice = selectedDevice?.let { it.name ?: it.address } ?: lastSavedDeviceName

        binding.tvSelectedDevice.text = if (displayDevice != null) {
            "Ostatnie: $displayDevice ▾"
        } else {
            "Ostatnie: brak ▾"
        }

        binding.btnConnect.text = if (displayDevice != null && !isConnectedNow) {
            "🔌 Połącz z $displayDevice"
        } else {
            "🔌 Połącz BT"
        }

        binding.tvBtTabSummary.text =
            "${if (isConnectedNow) "Połączono" else "Nie połączono"} · Ostatnie: ${displayDevice ?: "brak"}"

        if (isConnectedNow) {
            binding.tvStatus.text = "● Połączono (auto)"
            binding.tvStatus.setTextColor(Color.parseColor(if (dark) "#4ADE80" else "#15803D"))
            binding.tvStatus.setBackgroundColor(Color.parseColor(if (dark) "#052E16" else "#DCFCE7"))
        } else {
            binding.tvStatus.text = "● Nie połączono"
            binding.tvStatus.setTextColor(Color.parseColor(if (dark) "#FB7185" else "#E11D48"))
            binding.tvStatus.setBackgroundColor(Color.parseColor(if (dark) "#3F0D1A" else "#FEF2F2"))
        }

        val themeShort = when (themeMode) {
            ThemeMode.LIGHT -> "Jasny"
            ThemeMode.DARK -> "Ciemny"
            ThemeMode.AUTO -> if (dark) "Auto·Noc" else "Auto·Dzień"
        }
        val connShort = if (isConnectedNow) "● Połączono" else "● Nie połączono"
        binding.tvQuickConnSummary.text = "$connShort · $themeShort"
        binding.tvQuickConnSummary.setTextColor(
            if (isConnectedNow) {
                Color.parseColor(if (dark) "#4ADE80" else "#16A34A")
            } else {
                Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
            }
        )
    }

    private fun confirmAndClearTripHistory() {
        if (tripHistory.isEmpty()) {
            appendLog("Historia tras jest już pusta.")
            return
        }
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🗂️ Wyczyścić historię tras?"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val msgTv = TextView(this).apply {
            text = "Usunie to wszystkie zapisane trasy (${tripHistory.size})."
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val cancelBtn = Button(this).apply {
            text = "Anuluj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            cancelBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = dialogStroke,
            radiusDp = 12f
        )

        val clearBtn = Button(this).apply {
            text = "Wyczyść"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6 * density).toInt()
            }
            setOnClickListener {
                tripHistory.clear()
                prefs.edit().remove("trip_history_20").apply()
                renderTripHistory()
                updateTripUi()
                appendLog("Wyczyszczono historię tras.")
                dialogRef?.dismiss()
            }
        }
        styleRoundedCard(
            clearBtn,
            fillColor = Color.parseColor("#DC2626"),
            strokeColor = Color.parseColor("#B91C1C"),
            radiusDp = 12f
        )

        btnRow.addView(cancelBtn)
        btnRow.addView(clearBtn)
        box.addView(titleTv)
        box.addView(msgTv)
        box.addView(btnRow)

        dialogRef = showStyledCardDialog(box)
    }

    private fun runSplashLoadingAnimation() {
        binding.layoutSplashOverlay.visibility = View.VISIBLE
        binding.layoutSplashOverlay.alpha = 1f
        binding.splashGreenBar.setDpfPercent(0, threshold = alertSootThreshold)
        binding.tvSplashPercent.text = "0%"

        lifecycleScope.launch {
            for (pct in 0..100) {
                binding.splashGreenBar.setDpfPercent(pct, threshold = alertSootThreshold)
                binding.tvSplashPercent.text = "$pct%"
                binding.tvSplashStatus.text = when {
                    pct < 35 -> "Inicjalizacja zegarów i BT..."
                    pct < 75 -> "Ładowanie profili DPF (A20DTH)..."
                    pct < 100 -> "Przygotowanie komputera podróży..."
                    else -> "Gotowe!"
                }
                delay(if (pct == 100) 250L else 55L)
            }
            binding.layoutSplashOverlay.animate()
                .alpha(0f)
                .setDuration(300L)
                .withEndAction {
                    binding.layoutSplashOverlay.visibility = View.GONE
                    binding.layoutSplashOverlay.alpha = 1f
                }
                .start()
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

        val bonded = adapter.bondedDevices
            ?.toList()
            .orEmpty()
            .sortedWith(
                compareBy<BluetoothDevice> { dev ->
                    when {
                        dev.address.equals(lastSavedDeviceAddress, ignoreCase = true) -> 0
                        (dev.name ?: "").contains("vlink", ignoreCase = true) -> 1
                        else -> 2
                    }
                }.thenBy { (it.name ?: it.address ?: "").lowercase(Locale.getDefault()) }
            )

        if (bonded.isEmpty()) {
            appendLog("Brak sparowanych urządzeń BT. Sparuj adapter w ustawieniach telefonu.")
            return
        }

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val outerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(outerBox, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🔌 Wybierz urządzenie Bluetooth (${bonded.size})"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }
        outerBox.addView(titleTv)

        val maxScrollHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt()
        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxScrollHeight
            )
        }

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        var dialogRef: AlertDialog? = null

        bonded.forEach { dev ->
            val name = dev.name ?: "Nieznane urządzenie"
            val isLast = dev.address.equals(lastSavedDeviceAddress, ignoreCase = true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    (12 * density).toInt(),
                    (10 * density).toInt(),
                    (12 * density).toInt(),
                    (10 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                setOnClickListener {
                    dialogRef?.dismiss()
                    selectedDevice = dev
                    saveLastDevice(dev)
                    updateConnectionUi()
                    connectToDevice(dev)
                }
            }
            styleRoundedCard(row, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)

            val nameTv = TextView(this).apply {
                text = if (isLast) "$name ★ ostatnie" else name
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textPrimary)
            }
            val addrTv = TextView(this).apply {
                text = dev.address
                textSize = 12f
                setTextColor(textSecondary)
            }
            row.addView(nameTv)
            row.addView(addrTv)
            listBox.addView(row)
        }

        scrollView.addView(listBox)
        outerBox.addView(scrollView)

        val cancelBtn = Button(this).apply {
            text = "Anuluj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
            setOnClickListener { dialogRef?.dismiss() }
        }
        styleRoundedCard(
            cancelBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = rowStroke,
            radiusDp = 12f
        )
        outerBox.addView(cancelBtn)

        dialogRef = showStyledCardDialog(outerBox)
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        stopAutoRefresh()
        saveLastDevice(device)
        binding.tvStatus.text = "● Łączenie..."
        appendLog("Łączenie z ${device.name ?: device.address}...")

        lifecycleScope.launch {
            val result = elmManager.connect(device)
            result.onSuccess { msg ->
                isConnectedNow = true
                updateConnectionUi()
                updateLiveConnectionNotification()
                updateHomeWidgets()
                playSound(SoundEvent.BT_CONNECTED)
                appendLog(msg)
                elmManager.sendCommand("ATE0")
                elmManager.sendCommand("ATSP0")
                elmManager.sendCommand("ATST20")
                runDpfScanSuspend()
                fetchFuelTankLevelNow()
                fetchDiagSensorsNow()
                startAutoRefresh()
            }.onFailure { err ->
                isConnectedNow = false
                updateConnectionUi()
                updateLiveConnectionNotification()
                updateHomeWidgets()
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
                    fetchRpmNow()
                    fetchSpeedNow()
                    fetchMafAndUpdateTripNow()

                    when (tick % 5) {
                        0 -> fetchBoostPressureNow()
                        1 -> fetchCoolantTempNow()
                        2 -> fetchVoltageNow()
                        3 -> {
                            fetchBaroNow()
                            fetchFuelTankLevelNow()
                            fetchDiagSensorsNow()
                        }
                        4 -> fetchOilTempAndIntervalNow()
                    }
                }
                if (tick > 0 && tick % 10 == 0 && !isDpfCheckRunning) {
                    runDpfScanSuspend()
                }
                if (tick % 6 == 0) {
                    updateLiveConnectionNotification()
                    updateHomeWidgets()
                }
                tick++
                delay(200L)
            }
        }
    }

    private fun stopAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private fun fetchRpmOnce() = lifecycleScope.launch { fetchRpmNow() }
    private fun fetchSpeedOnce() = lifecycleScope.launch { fetchSpeedNow() }
    private fun fetchCoolantTempOnce() = lifecycleScope.launch { fetchCoolantTempNow() }
    private fun fetchBoostPressureOnce() = lifecycleScope.launch { fetchBoostPressureNow() }
    private fun fetchVoltageOnce() = lifecycleScope.launch { fetchVoltageNow() }
    private fun fetchOilTempOnce() = lifecycleScope.launch { fetchOilTempAndIntervalNow() }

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
            var egtTempC: Int? = null
            for (stdEgtPid in listOf("0178", "017C", "013C")) {
                val stdRes = sendTimedObdCommand(stdEgtPid)
                stdRes.onSuccess { raw ->
                    val modeResp = "41"
                    val pidByte = stdEgtPid.substring(2, 4)
                    val b = extractHexBytes(raw, modeResp, pidByte)
                    if (b != null) {
                        val candidateTemp = when {
                            b.size >= 3 -> (((b[1] * 256) + b[2]) / 10) - 40
                            b.size == 2 -> (((b[0] * 256) + b[1]) / 10) - 40
                            else -> null
                        }
                        if (candidateTemp != null && candidateTemp in 50..900 && candidateTemp != 78) {
                            egtTempC = candidateTemp
                        }
                    }
                }
                if (egtTempC != null) break
            }

            elmManager.sendCommand("ATSH 7E0")
            elmManager.sendCommand("ATCRA 7E8")
            delay(65L)

            val activeDpfPids = listOf(
                "223275",
                "223274",
                "223279",
                "22327B",
                "22115F",
                "22327A",
                "22327C",
                "221161",
                "223276",
                "223277",
                "223278",
                "22327D"
            )

            var sootPercent: Int? = null
            var statusByte: Int? = null
            var diffPressureKpa: Double? = null
            var regenDistanceKm: Int? = null

            for (pid in activeDpfPids) {
                if (!elmManager.isConnected()) break
                val res = sendTimedObdCommand(pid)
                res.onSuccess { raw ->
                    val bytes = parseDidPayload(raw, pid)
                    if (bytes != null && bytes.isNotEmpty()) {
                        when (pid.uppercase()) {
                            "223275" -> {
                                val v = bytes[0]
                                if (v in 0..100) sootPercent = v
                            }
                            "223274" -> statusByte = bytes[0]
                            "223279", "22327B", "22115F" -> {
                                if (egtTempC == null) {
                                    val candidate = if (bytes.size >= 2) {
                                        val w = (bytes[0] * 256) + bytes[1]
                                        if (w in 2730..12000) (w / 10) - 273 else (w / 10) - 40
                                    } else {
                                        bytes[0] - 40
                                    }
                                    if (candidate in 40..900) {
                                        egtTempC = candidate
                                    }
                                }
                            }
                            "22327A", "22327C", "221161" -> {
                                if (diffPressureKpa == null) {
                                    val kpa = when {
                                        bytes.size >= 2 -> ((bytes[0] * 256) + bytes[1]) / 100.0
                                        else -> bytes[0] / 10.0
                                    }
                                    if (kpa in 0.0..120.0) {
                                        diffPressureKpa = kpa
                                    }
                                }
                            }
                            "223276", "223277", "223278", "22327D" -> {
                                if (regenDistanceKm == null && bytes.size >= 2) {
                                    val candidate = (bytes[0] * 256) + bytes[1]
                                    if (candidate in 1..9999) {
                                        regenDistanceKm = candidate
                                    }
                                }
                            }
                        }
                    }
                }
                delay(45L)
            }

            elmManager.sendCommand("ATSH 7DF")
            elmManager.sendCommand("ATCR0")

            if (sootPercent != null) {
                lastSootPercent = sootPercent
                pushChartSample(ChartMetric.DPF, sootPercent!!.toFloat())
            }
            if (egtTempC != null) {
                pushChartSample(ChartMetric.EGT, egtTempC!!.toFloat())
            }

            updateDpfUi(
                sootPercent = sootPercent ?: lastSootPercent,
                statusByte = statusByte,
                regenDistanceKm = regenDistanceKm ?: lastRegenDistanceKm,
                egtTempC = egtTempC
            )

            if (egtTempC != null) {
                binding.tvDpfTempValue.text = "$egtTempC °C"
            }
            if (diffPressureKpa != null) {
                binding.tvDpfDiffValue.text = "${"%.2f".format(diffPressureKpa).replace('.', ',')} kPa"
            }

            evaluateThresholdAlerts(sootPercent = sootPercent ?: lastSootPercent, egtTempC = egtTempC)
            updateLiveConnectionNotification()
            updateHomeWidgets()
        } finally {
            isDpfCheckRunning = false
        }
    }

    private suspend fun fetchFuelTankLevelNow() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        sendTimedObdCommand("012F").onSuccess { raw ->
            val b = extractHexBytes(raw, "41", "2F")
            if (b != null && b.isNotEmpty()) {
                val pct = ((b[0] * 100.0) / 255.0).toInt().coerceIn(0, 100)
                lastFuelLevelPercent = pct
                updateMainExtraCardsUi()
            }
        }
    }

    private suspend fun fetchDiagSensorsNow() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return

        sendTimedObdCommand("0123").onSuccess { raw ->
            val b = extractHexBytes(raw, "41", "23")
            if (b != null && b.size >= 2) {
                val kpa = ((b[0] * 256) + b[1]) * 10
                val bar = (kpa / 100).coerceIn(0, 2500)
                lastRailPressureBar = bar
                pushChartSample(ChartMetric.RAIL, bar.toFloat())
            }
        }

        sendTimedObdCommand("010F").onSuccess { raw ->
            val b = extractHexBytes(raw, "41", "0F")
            if (b != null && b.isNotEmpty()) {
                lastIatTempC = (b[0] - 40).coerceIn(-40, 150)
            }
        }

        sendTimedObdCommand("012C").onSuccess { raw ->
            val b = extractHexBytes(raw, "41", "2C")
            if (b != null && b.isNotEmpty()) {
                lastEgrPercent = ((b[0] * 100.0) / 255.0).toInt().coerceIn(0, 100)
            }
        }

        updateMainExtraCardsUi()
        updateDiagGroupUi()
    }

    private fun computeRegenProgressPercent(sootPercent: Int?, nowMs: Long): Int {
        val startSoot = regenStartSootPercent
        if (sootPercent != null && startSoot != null && startSoot > 15) {
            val targetFloor = 12
            val totalDropNeeded = (startSoot - targetFloor).coerceAtLeast(10)
            val currentDrop = (startSoot - sootPercent).coerceAtLeast(0)
            val bySoot = ((currentDrop * 100.0) / totalDropNeeded.toDouble()).toInt()
            return bySoot.coerceIn(1, 99)
        }

        val startMs = regenStartTimeMs ?: nowMs
        val elapsedSec = ((nowMs - startMs) / 1000L).coerceAtLeast(0L)
        val byTime = ((elapsedSec * 100.0) / 780.0).toInt()
        return byTime.coerceIn(1, 99)
    }

    private fun updateDpfUi(
        sootPercent: Int?,
        statusByte: Int?,
        regenDistanceKm: Int?,
        egtTempC: Int?
    ) {
        val pct = sootPercent?.coerceIn(0, 100) ?: 0
        binding.dpfBigBar.setDpfPercent(pct, threshold = alertSootThreshold)

        if (regenDistanceKm != null) {
            lastRegenDistanceKm = regenDistanceKm
        }

        val sootColor = when {
            sootPercent == null -> Color.parseColor("#6B7280")
            pct >= alertSootThreshold -> Color.parseColor("#DC2626")
            pct >= 70 -> Color.parseColor("#EA580C")
            else -> Color.parseColor("#16A34A")
        }

        binding.tvDpfSootValue.setTextColor(sootColor)
        binding.tvDpfSootValue.text = if (sootPercent != null) "$pct %" else "— %"
        binding.tvDpfStateSubtitle.setTextColor(sootColor)
        binding.tvDpfStateSubtitle.text = when {
            sootPercent == null -> "Oczekiwanie na odczyt"
            pct >= alertSootThreshold -> "Wysokie zapełnienie – czas na wypalanie"
            pct >= 70 -> "Zbliża się próg wypalania"
            else -> "Stan prawidłowy – filtr drożny"
        }

        val isRegenActive = (statusByte != null && (statusByte and 0x01) != 0) || ((egtTempC ?: 0) >= 520)
        val nowMs = System.currentTimeMillis()

        if (isRegenActive) {
            if (!wasRegenActive) {
                wasRegenActive = true
                regenStartSootPercent = sootPercent
                regenStartTimeMs = nowMs
                activeRegenStartTimestamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(nowMs))
                activeRegenMaxEgtC = egtTempC
                activeRegenDistanceKm = regenDistanceKm ?: lastRegenDistanceKm
                lastNotifiedRegenProgress = -1
                playSound(SoundEvent.DPF_REGEN_START)
            } else {
                if (egtTempC != null) {
                    val prevMax = activeRegenMaxEgtC
                    activeRegenMaxEgtC = if (prevMax == null) egtTempC else kotlin.math.max(prevMax, egtTempC)
                }
                if (regenDistanceKm != null) {
                    activeRegenDistanceKm = regenDistanceKm
                }
            }

            val regenProgress = computeRegenProgressPercent(sootPercent = sootPercent, nowMs = nowMs)
            lastRegenProgress = regenProgress
            binding.tvRegenStatus.text = "🔥 Regeneracja $regenProgress% (DPF ${if (sootPercent != null) "$pct%" else "—"})"
            binding.tvRegenStatus.setTextColor(Color.parseColor("#EA580C"))
            binding.tvRegenHint.text = "Wypalanie: $regenProgress% · Zapełnienie: ${if (sootPercent != null) "$pct%" else "—"} · Nie gaś silnika"

            if (lastNotifiedRegenProgress < 0 || kotlin.math.abs(regenProgress - lastNotifiedRegenProgress) >= 5) {
                lastNotifiedRegenProgress = regenProgress
                updateDpfRegenNotification(
                    sootPercent = sootPercent,
                    regenProgressPercent = regenProgress,
                    egtTempC = egtTempC
                )
            }
        } else {
            if (wasRegenActive) {
                recordCompletedDpfRegen(
                    endSootPercent = sootPercent,
                    egtTempC = egtTempC,
                    nowMs = nowMs,
                    statusNote = "Zakończono"
                )
                sendDpfRegenFinishedNotification(sootPercent = sootPercent)
            }
            wasRegenActive = false
            regenStartSootPercent = null
            regenStartTimeMs = null
            activeRegenStartTimestamp = null
            activeRegenMaxEgtC = null
            activeRegenDistanceKm = null
            lastNotifiedRegenProgress = -1
            lastRegenProgress = null
            binding.tvRegenStatus.text = "● Nieaktywna"
            binding.tvRegenStatus.setTextColor(Color.parseColor("#16A34A"))
            binding.tvRegenHint.text = "Praca normalna filtra"
        }

        binding.tvDpfDistanceValue.text = regenDistanceKm?.let { "$it km" } ?: "— km"
    }

    private suspend fun fetchBaroNow() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        val res = sendTimedObdCommand("0133")
        res.onSuccess { raw ->
            val bytes = extractHexBytes(raw, "41", "33")
            if (bytes != null && bytes.isNotEmpty()) {
                lastBaroKpa = bytes[0].coerceIn(50, 120)
            }
        }
    }

    private suspend fun fetchMafAndUpdateTripNow() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        val res = sendTimedObdCommand("0110")
        res.onSuccess { raw ->
            val bytes = extractHexBytes(raw, "41", "10")
            val nowElapsed = SystemClock.elapsedRealtime()
            val rpmVal = lastRpm ?: 0.0
            val speedVal = (lastSpeed ?: 0).coerceAtLeast(0)

            val engineOnNow = rpmVal >= 400.0
            if (engineOnNow && tripStartElapsedMs == null) {
                tripStartElapsedMs = nowElapsed
                lastSampleElapsedMs = nowElapsed
            }

            if (isEngineRunning && !engineOnNow) {
                if (tripDistanceKm >= 0.1) {
                    finalizeCurrentTripIfNeeded("zgaszenie silnika")
                }
                if (wasRegenActive) {
                    recordCompletedDpfRegen(
                        endSootPercent = lastSootPercent,
                        egtTempC = null,
                        nowMs = System.currentTimeMillis(),
                        statusNote = "Zgaszono silnik"
                    )
                    wasRegenActive = false
                    regenStartSootPercent = null
                    regenStartTimeMs = null
                    activeRegenStartTimestamp = null
                    activeRegenMaxEgtC = null
                    activeRegenDistanceKm = null
                    lastNotifiedRegenProgress = -1
                    lastRegenProgress = null
                    cancelDpfNotification()
                }
            }
            isEngineRunning = engineOnNow

            if (engineOnNow && tripStartElapsedMs != null) {
                tripElapsedSec = ((nowElapsed - tripStartElapsedMs!!) / 1000L).coerceAtLeast(0L)
            }

            if (bytes != null && bytes.size >= 2) {
                val mafGs = ((bytes[0] * 256) + bytes[1]) / 100.0
                lastMafGs = mafGs
                updateMainExtraCardsUi()
                binding.tvMafInfo.text = "MAF: ${"%.1f".format(mafGs).replace('.', ',')} g/s · ECU"

                val baseFuelGramsPerSec = if (engineOnNow) mafGs / 16.5 else 0.0
                val litersPerHour = if (engineOnNow) {
                    ((baseFuelGramsPerSec * 3600.0) / 835.0) * dieselMafFuelFactor
                } else {
                    0.0
                }

                val prevElapsed = lastSampleElapsedMs
                if (prevElapsed != null && nowElapsed > prevElapsed) {
                    val dtSec = ((nowElapsed - prevElapsed) / 1000.0).coerceIn(0.05, 15.0)
                    if (engineOnNow) {
                        val deltaKm = (speedVal / 3.6) * dtSec / 1000.0
                        val deltaLiters = (litersPerHour / 3600.0) * dtSec
                        tripDistanceKm += deltaKm
                        tripFuelLiters += deltaLiters
                    }
                }
                lastSampleElapsedMs = nowElapsed

                val instant100: Double? = if (!engineOnNow) {
                    0.0
                } else if (speedVal >= 4) {
                    (litersPerHour * 100.0) / speedVal.toDouble()
                } else {
                    null
                }

                if (engineOnNow) {
                    pushChartSample(ChartMetric.FUEL_H, litersPerHour.toFloat())
                    instant100?.let {
                        pushChartSample(ChartMetric.FUEL_100, it.coerceIn(0.0, 30.0).toFloat())
                    }
                }

                updateInstantAndTripDisplay(
                    engineRunning = engineOnNow,
                    litersPerHour = if (engineOnNow) litersPerHour else null,
                    instant100 = instant100
                )
            } else {
                lastSampleElapsedMs = nowElapsed
                binding.tvMafInfo.text = "MAF: brak · ECU"
                updateInstantAndTripDisplay(
                    engineRunning = engineOnNow,
                    litersPerHour = null,
                    instant100 = null
                )
            }
        }
    }

    private fun updateInstantAndTripDisplay(
        engineRunning: Boolean,
        litersPerHour: Double?,
        instant100: Double?
    ) {
        val dark = resolveDarkTheme()
        if (engineRunning) {
            binding.tvEngineStateBadge.text = "Silnik: Praca"
            binding.tvEngineStateBadge.setBackgroundColor(Color.parseColor(if (dark) "#052E16" else "#DCFCE7"))
            binding.tvEngineStateBadge.setTextColor(Color.parseColor(if (dark) "#4ADE80" else "#166534"))
            binding.tvTripDot.setTextColor(Color.parseColor("#16A34A"))
        } else {
            binding.tvEngineStateBadge.text = "Silnik: Oczekiwanie"
            binding.tvEngineStateBadge.setBackgroundColor(Color.parseColor(if (dark) "#1E293B" else "#E5E7EB"))
            binding.tvEngineStateBadge.setTextColor(Color.parseColor(if (dark) "#D1D5DB" else "#374151"))
            binding.tvTripDot.setTextColor(Color.parseColor("#6B7280"))
        }

        binding.tvFuelPerHour.text = litersPerHour?.let {
            "${"%.1f".format(it).replace('.', ',')} l/h"
        } ?: "— l/h"

        binding.tvInstantFuel100.text = when {
            !engineRunning -> "—"
            instant100 == null -> "—"
            instant100 > 30.0 -> "30,0+"
            else -> "%.1f".format(instant100).replace('.', ',')
        }

        updateTripUi()
    }

    private fun updateTripUi() {
        val dark = resolveDarkTheme()
        binding.tvTripElapsedTime.text = "⏱️ Czas: ${formatTripDuration(tripElapsedSec)}"
        binding.tvTripDistance.text = "🛣️ ${"%.1f".format(tripDistanceKm).replace('.', ',')} km"
        binding.tvTripFuelUsed.text = "⛽ ${"%.2f".format(tripFuelLiters).replace('.', ',')} l"

        if (tripDistanceKm >= 0.1) {
            val avg = (tripFuelLiters * 100.0) / tripDistanceKm
            binding.tvTripAvgFuel.text = "%.1f".format(avg).replace('.', ',')
        } else {
            binding.tvTripAvgFuel.text = "—"
        }

        val last = tripHistory.firstOrNull()
        if (last != null) {
            binding.tvLastTripMeta.text = last.timestamp
            binding.tvLastTripMeta.setTextColor(Color.parseColor(if (dark) "#E5E7EB" else "#374151"))
            binding.tvLastTripDistance.text = "%.1f".format(last.distanceKm).replace('.', ',')
            binding.tvLastTripAvg.text = "📊 ${"%.1f".format(last.avgL100).replace('.', ',')} l/100"
            binding.tvLastTripFuel.text = "⛽ ${"%.2f".format(last.fuelLiters).replace('.', ',')} l"
        } else {
            binding.tvLastTripMeta.text = "Brak zapisu"
            binding.tvLastTripMeta.setTextColor(Color.parseColor(if (dark) "#6B7280" else "#9CA3AF"))
            binding.tvLastTripDistance.text = "—"
            binding.tvLastTripAvg.text = "📊 — l/100"
            binding.tvLastTripFuel.text = "⛽ — l"
        }

        binding.tvTripHistoryTitle.text = "🗂️ HISTORIA TRAS (${tripHistory.size}/20)"
    }

    private fun saveCurrentTripManual() {
        if (tripDistanceKm < 0.05 && tripFuelLiters < 0.02) {
            appendLog("Brak danych trasy do zapisu.")
            return
        }
        val saved = recordTripToHistory(reason = "ręczny zapis")
        resetCurrentTrip()
        sendTripCompletedNotification(saved)
        updateLiveConnectionNotification()
        updateHomeWidgets()
        playSound(SoundEvent.TRIP_SAVED)
        appendLog("Zapisano trasę do historii (max 20).")
    }

    private fun finalizeCurrentTripIfNeeded(reason: String) {
        if (tripDistanceKm >= 0.1 && tripFuelLiters > 0.01) {
            val saved = recordTripToHistory(reason = reason)
            resetCurrentTrip()
            sendTripCompletedNotification(saved)
            updateLiveConnectionNotification()
            updateHomeWidgets()
            playSound(SoundEvent.TRIP_SAVED)
            appendLog("Zapisano trasę ($reason).")
        }
    }

    private fun recordTripToHistory(reason: String): SavedTrip {
        val safeDist = tripDistanceKm.coerceAtLeast(0.1)
        val avg = (tripFuelLiters * 100.0) / safeDist
        val stamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())

        val entry = SavedTrip(
            timestamp = "$stamp · $reason",
            distanceKm = tripDistanceKm,
            fuelLiters = tripFuelLiters,
            avgL100 = avg,
            durationSec = tripElapsedSec
        )

        tripHistory.add(0, entry)
        while (tripHistory.size > 20) {
            tripHistory.removeAt(tripHistory.lastIndex)
        }

        persistTripHistory()
        renderTripHistory()
        updateTripUi()
        return entry
    }

    private fun resetCurrentTrip() {
        tripDistanceKm = 0.0
        tripFuelLiters = 0.0
        tripElapsedSec = 0L
        val nowElapsed = SystemClock.elapsedRealtime()
        tripStartElapsedMs = if (isEngineRunning) nowElapsed else null
        lastSampleElapsedMs = nowElapsed
        updateTripUi()
    }

    private fun persistTripHistory() {
        val arr = JSONArray()
        for (item in tripHistory) {
            val obj = JSONObject().apply {
                put("ts", item.timestamp)
                put("dist", item.distanceKm)
                put("fuel", item.fuelLiters)
                put("avg", item.avgL100)
                put("dur", item.durationSec)
            }
            arr.put(obj)
        }
        prefs.edit().putString("trip_history_20", arr.toString()).apply()
    }

    private fun loadTripHistory() {
        tripHistory.clear()
        val rawJson = prefs.getString("trip_history_20", null) ?: return
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                tripHistory.add(
                    SavedTrip(
                        timestamp = obj.optString("ts", "—"),
                        distanceKm = obj.optDouble("dist", 0.0),
                        fuelLiters = obj.optDouble("fuel", 0.0),
                        avgL100 = obj.optDouble("avg", 0.0),
                        durationSec = obj.optLong("dur", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun renderTripHistory() {
        val dark = resolveDarkTheme()
        binding.layoutTripHistoryItems.removeAllViews()
        binding.btnClearTripHistory.visibility = if (tripHistory.isEmpty()) View.GONE else View.VISIBLE

        if (tripHistory.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Brak zapisanych tras. Pojawią się tutaj (do 20 ostatnich)."
                setTextColor(Color.parseColor(if (dark) "#9CA3AF" else "#6B7280"))
                textSize = 13f
            }
            binding.layoutTripHistoryItems.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (10 * density).toInt()
        val rowBg = if (dark) Color.parseColor("#1A2336") else Color.parseColor("#F9FAFB")
        val rowStroke = if (dark) Color.parseColor("#263248") else Color.parseColor("#E5E7EB")
        val btnBg = Color.parseColor(if (dark) "#2563EB" else "#1D4ED8")

        tripHistory.forEachIndexed { idx, trip ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }
            styleRoundedCard(rowLayout, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 10f)

            val infoTv = TextView(this).apply {
                text = "#${idx + 1} · ${trip.timestamp}\n" +
                    "🛣️ ${"%.1f".format(trip.distanceKm).replace('.', ',')} km  |  " +
                    "📊 ${"%.1f".format(trip.avgL100).replace('.', ',')} l/100\n" +
                    "⛽ ${"%.2f".format(trip.fuelLiters).replace('.', ',')} l  |  " +
                    "⏱️ ${formatTripDuration(trip.durationSec)}"
                setTextColor(Color.parseColor(if (dark) "#F9FAFB" else "#111827"))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    rightMargin = (8 * density).toInt()
                }
            }

            val saveBtn = Button(this).apply {
                text = "💾 Zapisz"
                textSize = 12f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(btnBg)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
                setOnClickListener {
                    saveTripToPhoneFile(idx, trip)
                }
            }

            rowLayout.addView(infoTv)
            rowLayout.addView(saveBtn)
            binding.layoutTripHistoryItems.addView(rowLayout)
        }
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
        if (speed < 5 || rpm < 750) {
            lastEstimatedGear = null
            gearStableCount = 0
            binding.tvGearBadge.text = if (speed < 2) "BIEG N/0" else "BIEG —"
            return
        }
        val ratio = rpm / speed.toDouble()
        val candidate = when {
            ratio in 46.0..85.0 && speed < 40 -> "1"
            ratio in 29.0..45.9 && speed < 70 -> "2"
            ratio in 21.0..28.9 && speed < 105 -> "3"
            ratio in 15.8..20.9 && speed < 140 -> "4"
            ratio in 12.2..15.7 && speed >= 45 -> "5"
            ratio in 8.5..12.1 && speed >= 60 -> "6"
            else -> lastEstimatedGear ?: "?"
        }

        if (candidate == lastEstimatedGear) {
            gearStableCount++
        } else {
            lastEstimatedGear = candidate
            gearStableCount = 1
        }

        if (gearStableCount >= 2 || candidate == "?") {
            binding.tvGearBadge.text = if (candidate == "?") "BIEG ?" else "BIEG $candidate"
        }
    }

    private suspend fun sendTimedObdCommand(command: String): Result<String> {
        val start = System.nanoTime()
        val res = elmManager.sendCommand(command)
        val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
        lastRttMs = elapsedMs
        res.onSuccess { raw ->
            val cleaned = cleanLine(raw)
            if (cleaned.contains("NO DATA", true) || cleaned.contains("ERROR", true) || cleaned.contains("?", true)) {
                obdErrCount++
            } else {
                obdOkCount++
            }
        }.onFailure {
            obdErrCount++
        }
        return res
    }

    private suspend fun fetchRpmNow() {
        if (isDpfCheckRunning) return
        queryObd("010C") { raw ->
            val bytes = extractHexBytes(raw, "41", "0C")
            if (bytes != null && bytes.size >= 2) {
                val rpm = ((bytes[0] * 256) + bytes[1]) / 4.0
                lastRpm = rpm
                val formatted = "%.0f".format(rpm)
                val thousandths = "%.1f".format(rpm / 1000.0).replace('.', ',')
                binding.tvRpmValue.text = formatted
                if (!customMainTileHints.containsKey(MainTileId.RPM)) {
                    binding.tvRpmSub.text = "OBR./MIN ×1000: $thousandths"
                }
                binding.gaugeRpm.setValue(rpm.toFloat())
                updateGearEstimate()
                "Auto • Obroty: $formatted RPM"
            } else {
                "010C: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchSpeedNow() {
        if (isDpfCheckRunning) return
        queryObd("010D") { raw ->
            val bytes = extractHexBytes(raw, "41", "0D")
            if (bytes != null && bytes.isNotEmpty()) {
                val speed = bytes[0]
                lastSpeed = speed
                pushChartSample(ChartMetric.SPEED, speed.toFloat())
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
        if (isDpfCheckRunning) return
        queryObd("0105") { raw ->
            val bytes = extractHexBytes(raw, "41", "05")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = bytes[0] - 40
                lastCoolantC = temp
                binding.tvCoolantValue.text = "$temp °C"
                refreshThermalIndicatorsUi()
                evaluateThresholdAlerts(sootPercent = null, egtTempC = null)
                "Auto • Płyn chłodniczy: $temp °C"
            } else {
                "0105: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchBoostPressureNow() {
        if (isDpfCheckRunning) return
        queryObd("010B") { raw ->
            val bytes = extractHexBytes(raw, "41", "0B")
            if (bytes != null && bytes.isNotEmpty()) {
                val mapKpa = bytes[0]
                val refBaro = lastBaroKpa ?: 101
                val boostBar = (mapKpa - refBaro) / 100.0
                pushChartSample(ChartMetric.BOOST, boostBar.toFloat())
                val formattedBar = "%+.2f".format(boostBar).replace('.', ',')
                binding.tvBoostValue.text = "$formattedBar bar"
                if (!customMainTileHints.containsKey(MainTileId.BOOST)) {
                    binding.tvMapInfo.text = "MAP: $mapKpa kPa · baro: $refBaro kPa"
                }
                "Auto • MAP: $mapKpa kPa ($formattedBar bar)"
            } else {
                "010B: ${cleanLine(raw)}"
            }
        }
    }

    private suspend fun fetchVoltageNow() {
        if (isDpfCheckRunning) return
        queryObd("ATRV") { raw ->
            val line = cleanLine(raw)
            binding.tvVoltageValue.text = line
            val numericV = Regex("([0-9]+(?:[.,][0-9]+)?)")
                .find(line)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
            if (numericV != null && numericV in 5.0..18.0) {
                pushChartSample(ChartMetric.VOLTAGE, numericV.toFloat())
                if ((lastRpm ?: 0.0) in 400.0..1400.0 || minCrankVoltage == null) {
                    val prevMin = minCrankVoltage
                    minCrankVoltage = if (prevMin == null) numericV else kotlin.math.min(prevMin, numericV)
                }
            }
            "Auto • Napięcie: $line"
        }
    }

    private suspend fun fetchOilTempAndIntervalNow() {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        val res = sendTimedObdCommand("015C")
        var parsedTemp: Int? = null
        var sourceInfo = "Brak"

        res.onSuccess { raw ->
            val bytes = extractHexBytes(raw, "41", "5C")
            if (bytes != null && bytes.isNotEmpty()) {
                val temp = (bytes[0] - 40).coerceIn(-40, 215)
                parsedTemp = temp
                sourceInfo = "PID 015C"
            }
        }

        if (!isDpfCheckRunning) {
            try {
                elmManager.sendCommand("ATSH 7E0")
                elmManager.sendCommand("ATCRA 7E8")
                delay(45L)

                if (parsedTemp == null) {
                    for (did in listOf("22115C", "221310")) {
                        val didRes = sendTimedObdCommand(did)
                        didRes.onSuccess { rawDid ->
                            val didBytes = parseDidPayload(rawDid, did)
                            if (didBytes != null && didBytes.isNotEmpty()) {
                                val temp = (didBytes[0] - 40).coerceIn(-30, 180)
                                if (temp in -30..180) {
                                    parsedTemp = temp
                                    sourceInfo = "ECU $did"
                                }
                            }
                        }
                        if (parsedTemp != null) break
                    }
                }

                val oilLifeDids = listOf("221311", "221312", "221114", "220045")
                for (lifeDid in oilLifeDids) {
                    if (!elmManager.isConnected()) break
                    val lifeRes = sendTimedObdCommand(lifeDid)
                    var matched = false
                    lifeRes.onSuccess { rawLife ->
                        val lifeBytes = parseDidPayload(rawLife, lifeDid)
                        if (lifeBytes != null && lifeBytes.isNotEmpty()) {
                            val rawByte = lifeBytes[0]
                            val remainingPct = when {
                                rawByte in 2..100 -> rawByte
                                rawByte in 101..253 -> ((rawByte / 255.0) * 100.0).toInt().coerceIn(2, 99)
                                else -> -1
                            }
                            if (remainingPct in 2..99) {
                                val prevStable = ecuOilRemainingPercent
                                val isHugeJump = prevStable != null && kotlin.math.abs(prevStable - remainingPct) > 25
                                if (!isHugeJump || pendingOilRemainingSample == remainingPct) {
                                    ecuOilRemainingPercent = remainingPct
                                    ecuOilUsedPercent = (100 - remainingPct).coerceIn(0, 100)
                                    ecuOilDidSource = lifeDid
                                    pendingOilRemainingSample = null
                                } else {
                                    pendingOilRemainingSample = remainingPct
                                }
                                matched = true
                            }
                        }
                    }
                    if (matched) break
                }
            } finally {
                elmManager.sendCommand("ATSH 7DF")
                elmManager.sendCommand("ATCR0")
            }
        }

        val finalTemp = parsedTemp
        if (finalTemp != null) {
            lastOilTempC = finalTemp
            lastOilSourceLabel = sourceInfo
            binding.tvOilTempValue.text = "$finalTemp °C"
            refreshThermalIndicatorsUi()
            evaluateThresholdAlerts(sootPercent = null, egtTempC = null)
            appendLog("Auto • Temp. oleju: $finalTemp °C ($sourceInfo)")
        } else if (lastOilTempC == null) {
            lastOilSourceLabel = "Brak odczytu z ECU"
            binding.tvOilTempValue.text = "Brak"
            refreshThermalIndicatorsUi()
        }
        updateOilGroupUi(animated = false)
    }

    private suspend fun queryObd(command: String, onParsed: (String) -> String) {
        if (!elmManager.isConnected() || isDpfCheckRunning) return
        val res = sendTimedObdCommand(command)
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
            binding.tvLog.text = "ℹ️ $message"
        }
    }

    override fun onDestroy() {
        stopAutoRefresh()
        themeWatcherJob?.cancel()
        reconnectWatchdogJob?.cancel()
        clockJob?.cancel()
        finalizeCurrentTripIfNeeded("zamknięcie aplikacji")
        if (wasRegenActive) {
            recordCompletedDpfRegen(
                endSootPercent = lastSootPercent,
                egtTempC = null,
                nowMs = System.currentTimeMillis(),
                statusNote = "Zamknięto aplikację"
            )
        }
        elmManager.disconnect()
        isConnectedNow = false
        updateLiveConnectionNotification()
        updateHomeWidgets()
        toneGenerator?.release()
        toneGenerator = null
        super.onDestroy()
    }
}

class TelemetryBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var darkTheme: Boolean = false

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
    }
    private val horizonGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val roadLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun setTheme(dark: Boolean) {
        darkTheme = dark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val topColor = if (darkTheme) Color.parseColor("#070B14") else Color.parseColor("#E6EEF8")
        val midColor = if (darkTheme) Color.parseColor("#0D172A") else Color.parseColor("#DCE7F5")
        val botColor = if (darkTheme) Color.parseColor("#111F36") else Color.parseColor("#CBD9EC")

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(topColor, midColor, botColor),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, skyPaint)

        gridPaint.color = if (darkTheme) {
            Color.argb(38, 56, 189, 248)
        } else {
            Color.argb(45, 37, 99, 235)
        }
        val step = 72f
        var gx = 0f
        while (gx <= w) {
            canvas.drawLine(gx, 0f, gx, h * 0.72f, gridPaint)
            gx += step
        }
        var gy = 0f
        while (gy <= h * 0.72f) {
            canvas.drawLine(0f, gy, w, gy, gridPaint)
            gy += step
        }

        val roadY = h * 0.89f
        horizonGlowPaint.shader = RadialGradient(
            w * 0.52f,
            roadY - 26f,
            w * 0.52f,
            if (darkTheme) Color.argb(65, 37, 99, 235) else Color.argb(55, 59, 130, 246),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, roadY - 190f, w, roadY + 40f, horizonGlowPaint)

        roadLinePaint.color = if (darkTheme) {
            Color.argb(120, 100, 116, 139)
        } else {
            Color.argb(120, 71, 85, 105)
        }
        canvas.drawLine(0f, roadY, w, roadY, roadLinePaint)
    }
}

class TelemetryChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var points: List<Float> = emptyList()
    private var unit: String = ""
    private var lineColor: Int = Color.parseColor("#3B82F6")
    private var darkTheme: Boolean = true

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 24f
        textAlign = Paint.Align.RIGHT
    }
    private val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 32f
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun setSeries(points: List<Float>, unit: String, lineColor: Int, darkTheme: Boolean) {
        this.points = points
        this.unit = unit
        this.lineColor = lineColor
        this.darkTheme = darkTheme
        invalidate()
    }

    private fun fmtAxis(v: Float): String = when (unit) {
        "bar", "V", "l/100", "l/h" -> "%.1f".format(v).replace('.', ',')
        else -> "${v.toInt()}"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.color = Color.parseColor(if (darkTheme) "#0B1120" else "#F8FAFC")
        gridPaint.color = Color.parseColor(if (darkTheme) "#1E293B" else "#E2E8F0")
        borderPaint.color = Color.parseColor(if (darkTheme) "#334155" else "#CBD5E1")
        linePaint.color = lineColor
        axisTextPaint.color = Color.parseColor(if (darkTheme) "#94A3B8" else "#64748B")
        emptyTextPaint.color = Color.parseColor(if (darkTheme) "#94A3B8" else "#64748B")

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 24f, 24f, bgPaint)

        val leftAxisSpace = 86f
        val padRight = 20f
        val padTop = 22f
        val padBottom = 22f
        val plotLeft = leftAxisSpace
        val plotRight = (w - padRight).coerceAtLeast(plotLeft + 10f)
        val plotW = plotRight - plotLeft
        val plotH = (h - padTop - padBottom).coerceAtLeast(1f)

        val rawMin = points.minOrNull() ?: 0f
        val rawMax = points.maxOrNull() ?: 1f
        val span = (rawMax - rawMin).takeIf { it > 0.001f } ?: 1f

        for (i in 0..3) {
            val frac = i / 3f
            val y = padTop + (plotH * frac)
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            if (points.size >= 2) {
                val axisVal = rawMax - (span * frac)
                canvas.drawText(fmtAxis(axisVal), plotLeft - 10f, y + 8f, axisTextPaint)
            }
        }

        if (points.size < 2) {
            canvas.drawText("Zbieranie danych do wykresu...", (plotLeft + plotRight) / 2f, h / 2f + 10f, emptyTextPaint)
            canvas.drawRoundRect(rect.apply { inset(1.5f, 1.5f) }, 24f, 24f, borderPaint)
            return
        }

        val path = Path()
        points.forEachIndexed { idx, v ->
            val x = plotLeft + (plotW * idx.toFloat() / (points.size - 1).coerceAtLeast(1).toFloat())
            val norm = ((v - rawMin) / span).coerceIn(0f, 1f)
            val y = padTop + plotH - (norm * plotH)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        canvas.drawPath(path, linePaint)
        canvas.drawRoundRect(rect.apply { inset(1.5f, 1.5f) }, 24f, 24f, borderPaint)
    }
}

open class BaseInsigniaWidgetProvider(
    private val layoutResId: Int,
    private val sizeTag: String
) : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences("insignia_diag_prefs", Context.MODE_PRIVATE)
        val devName = prefs.getString("last_bt_name", "ELM327") ?: "ELM327"
        appWidgetIds.forEach { appWidgetId ->
            val views = RemoteViews(context.packageName, layoutResId)
            views.setTextViewText(R.id.tvWidgetTitle, "Insignia · $devName ($sizeTag)")
            views.setTextViewText(R.id.tvWidgetStatus, "Dotknij, aby otworzyć")
            applyFieldVisibility(context, appWidgetId, views)
            bindOpenIntent(context, appWidgetId, views)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("insignia_widget_fields_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        appWidgetIds.forEach { id -> editor.remove("widget_$id") }
        editor.apply()
    }

    private fun applyFieldVisibility(context: Context, appWidgetId: Int, views: RemoteViews) {
        val selected = WidgetFieldConfig.getSelectedFields(context, appWidgetId, sizeTag)

        fun setVis(viewId: Int, fieldKey: String) {
            try {
                views.setViewVisibility(
                    viewId,
                    if (selected.contains(fieldKey)) View.VISIBLE else View.GONE
                )
            } catch (_: Exception) {
            }
        }

        setVis(R.id.tvWidgetStatus, WidgetFieldConfig.FIELD_STATUS)
        setVis(R.id.tvWidgetDpf, WidgetFieldConfig.FIELD_DPF)
        setVis(R.id.tvWidgetCoolant, WidgetFieldConfig.FIELD_COOLANT)
        setVis(R.id.tvWidgetOil, WidgetFieldConfig.FIELD_OIL)
        setVis(R.id.tvWidgetRpmSpeed, WidgetFieldConfig.FIELD_RPM_SPEED)
        setVis(R.id.tvWidgetFuel, WidgetFieldConfig.FIELD_FUEL)
        setVis(R.id.tvWidgetTrip, WidgetFieldConfig.FIELD_TRIP)
    }

    protected fun bindOpenIntent(context: Context, appWidgetId: Int, views: RemoteViews) {
        val intent = Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context,
            appWidgetId + sizeTag.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widgetRoot, pi)
    }

    fun applyTelemetry(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        connected: Boolean,
        sootPercent: Int?,
        coolantC: Int?,
        oilTempC: Int?,
        rpm: Double?,
        speedKmh: Int?,
        tripKm: Double,
        tripAvgL100: Double?,
        fuelPerHour: Double?
    ) {
        appWidgetIds.forEach { appWidgetId ->
            val views = RemoteViews(context.packageName, layoutResId)
            views.setTextViewText(
                R.id.tvWidgetStatus,
                if (connected) "● Połączono" else "● Niepołączono"
            )
            views.setTextViewText(
                R.id.tvWidgetDpf,
                "DPF: ${sootPercent?.let { "$it%" } ?: "—"}"
            )
            views.setTextViewText(
                R.id.tvWidgetCoolant,
                "Płyn: ${coolantC?.let { "$it°C" } ?: "—"}"
            )
            views.setTextViewText(
                R.id.tvWidgetOil,
                "Olej: ${oilTempC?.let { "$it°C" } ?: "—"}"
            )
            views.setTextViewText(
                R.id.tvWidgetRpmSpeed,
                "${rpm?.toInt() ?: 0} RPM · ${speedKmh ?: 0} km/h"
            )
            val avgTxt = tripAvgL100?.let { "%.1f l/100".format(it).replace('.', ',') } ?: "— l/100"
            val fhTxt = fuelPerHour?.let { "%.1f l/h".format(it).replace('.', ',') } ?: "— l/h"
            views.setTextViewText(R.id.tvWidgetFuel, "Spalanie: $avgTxt · $fhTxt")
            views.setTextViewText(
                R.id.tvWidgetTrip,
                "Trasa: ${"%.1f km".format(tripKm).replace('.', ',')}"
            )
            applyFieldVisibility(context, appWidgetId, views)
            bindOpenIntent(context, appWidgetId, views)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

class InsigniaDiagWidgetProvider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_diag, "4x1") {
    companion object {
        fun pushAllWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            connected: Boolean,
            sootPercent: Int?,
            coolantC: Int?,
            oilTempC: Int?,
            rpm: Double?,
            speedKmh: Int?,
            tripKm: Double,
            tripAvgL100: Double?,
            fuelPerHour: Double?
        ) {
            val providers: List<Pair<Class<out BaseInsigniaWidgetProvider>, BaseInsigniaWidgetProvider>> = listOf(
                Widget1x1Provider::class.java to Widget1x1Provider(),
                Widget1x2Provider::class.java to Widget1x2Provider(),
                Widget2x1Provider::class.java to Widget2x1Provider(),
                InsigniaDiagWidgetProvider::class.java to InsigniaDiagWidgetProvider(),
                Widget2x2Provider::class.java to Widget2x2Provider(),
                Widget2x3Provider::class.java to Widget2x3Provider(),
                Widget4x2Provider::class.java to Widget4x2Provider(),
                Widget3x3Provider::class.java to Widget3x3Provider(),
                Widget4x4Provider::class.java to Widget4x4Provider()
            )
            providers.forEach { (clazz, instance) ->
                val ids = appWidgetManager.getAppWidgetIds(ComponentName(context, clazz))
                if (ids.isNotEmpty()) {
                    instance.applyTelemetry(
                        context = context,
                        appWidgetManager = appWidgetManager,
                        appWidgetIds = ids,
                        connected = connected,
                        sootPercent = sootPercent,
                        coolantC = coolantC,
                        oilTempC = oilTempC,
                        rpm = rpm,
                        speedKmh = speedKmh,
                        tripKm = tripKm,
                        tripAvgL100 = tripAvgL100,
                        fuelPerHour = fuelPerHour
                    )
                }
            }
        }
    }
}

class Widget1x1Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_1x1, "1x1")
class Widget1x2Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_1x2, "1x2")
class Widget2x1Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_2x1, "2x1")
class Widget2x2Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_2x2, "2x2")
class Widget2x3Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_2x3, "2x3")
class Widget4x2Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_4x2, "4x2")
class Widget3x3Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_3x3, "3x3")
class Widget4x4Provider : BaseInsigniaWidgetProvider(R.layout.widget_insignia_4x4, "4x4")
