package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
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
import android.provider.MediaStore
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
        VOLTAGE("Napięcie", "V", "#8B5CF6"),
        MAF("MAF", "g/s", "#14B8A6")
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

    private enum class SectionTileId(
        val key: String,
        val section: SectionGroupId,
        val defaultTitle: String,
        val defaultHint: String
    ) {
        FUEL_INSTANT("fuel_instant", SectionGroupId.FUEL_TRIP, "🔥 SPALANIE CHWILOWE", "Chwilowe l/100 oraz l/h"),
        FUEL_TRIP_CUR("fuel_trip_cur", SectionGroupId.FUEL_TRIP, "🧭 BIEŻĄCA TRASA", "Średnia, dystans, paliwo i czas"),
        FUEL_TRIP_LAST("fuel_trip_last", SectionGroupId.FUEL_TRIP, "🏁 OSTATNIA TRASA", "Podsumowanie ostatniego przejazdu"),
        FUEL_TRIP_HIST("fuel_trip_hist", SectionGroupId.FUEL_TRIP, "🗂️ HISTORIA TRAS", "Lista zapisanych tras i eksport"),

        OIL_INTERVAL("oil_interval", SectionGroupId.OIL, "🛢️ INTERWAŁ OLEJOWY (0–30 000 KM)", "Zużycie i pozostały dystans oleju"),
        OIL_TEMP_BOX("oil_temp_box", SectionGroupId.OIL, "🌡️ TEMPERATURA OLEJU", "Skala interwału: 0–30 000 km · Norma temp.: ~90–108 °C"),

        DPF_SOOT("dpf_soot", SectionGroupId.DPF, "🫧 ZAPEŁNIENIE SADZY DPF", "Poziom sadzy w filtrze cząstek stałych"),
        DPF_REGEN("dpf_regen", SectionGroupId.DPF, "🔥 STATUS REGENERACJI", "Stan wypalania filtra DPF"),
        DPF_DIST("dpf_dist", SectionGroupId.DPF, "📏 DYSTANS OD WYPALANIA", "Typowo co 400–800 km"),
        DPF_TEMP("dpf_temp", SectionGroupId.DPF, "🌡️ TEMP. SPALIN", "Wypalanie: ~550–650 °C"),
        DPF_DIFF("dpf_diff", SectionGroupId.DPF, "⚖️ CIŚN. RÓŻNICOWE", "Jałowy: zwykle < 1–2 kPa"),

        DIAG_RAIL("diag_rail", SectionGroupId.DIAG, "⛽ CIŚNIENIE PALIWA (RAIL)", "Ciśnienie na listwie Common Rail"),
        DIAG_EGR_IAT("diag_egr_iat", SectionGroupId.DIAG, "♻️ EGR I DOLOT (IAT)", "Otwarcie EGR oraz temperatura w dolocie"),
        DIAG_CRANK("diag_crank", SectionGroupId.DIAG, "🔋 NAPIĘCIE ROZRUCHU", "Minimalne napięcie podczas rozruchu"),
        DIAG_ELM("diag_elm", SectionGroupId.DIAG, "📡 JAKOŚĆ ŁĄCZA ELM327", "Czas odpowiedzi RTT oraz licznik ramek"),
        DIAG_DTC("diag_dtc", SectionGroupId.DIAG, "⚠️ KODY BŁĘDÓW DTC", "Zapisane i oczekujące kody błędów")
    }

    private enum class SectionGroupId(
        val key: String,
        val defaultTitle: String,
        val defaultExpanded: Boolean,
        val defaultVisible: Boolean
    ) {
        FUEL_TRIP("fuel_trip", "⛽ Paliwo i komputer podróży", true, true),
        OIL("oil", "🛢️ Olej", false, true),
        DPF("dpf", "🫧 Filtr DPF", true, true),
        CHARTS("charts", "📈 Wykresy i statystyki na żywo", true, true),
        DIAG("diag", "🛠️ Diagnostyka A20DTH & DTC", false, true)
    }

    private data class VehicleModuleSpec(
        val id: String,
        val name: String,
        val txHeader: String,
        val rxHeader: String,
        val probeCmd: String
    )

    private data class ModuleScanResult(
        val spec: VehicleModuleSpec,
        val connected: Boolean,
        val rttMs: Long?,
        val dtcCodes: List<String>,
        val detailNote: String
    )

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

        private val VEHICLE_MODULES: List<VehicleModuleSpec> = listOf(
            VehicleModuleSpec("ECM", "Silnik (ECM / ECU)", "7E0", "7E8", "010C"),
            VehicleModuleSpec("TCM", "Skrzynia biegów (TCM)", "7E1", "7E9", "0100"),
            VehicleModuleSpec("ABS", "ABS / ESP / Hamulce", "760", "768", "0100"),
            VehicleModuleSpec("BCM", "Nadwozie (BCM)", "740", "748", "0100"),
            VehicleModuleSpec("IPC", "Zegary (IPC)", "720", "728", "0100"),
            VehicleModuleSpec("SDM", "Poduszki / Airbag (SDM)", "750", "758", "0100"),
            VehicleModuleSpec("HVAC", "Klimatyzacja (HVAC)", "746", "74E", "0100"),
            VehicleModuleSpec("EPS", "Wspomaganie (EPS)", "730", "738", "0100"),
            VehicleModuleSpec("AWD", "Napęd 4x4 / Haldex", "762", "76A", "0100"),
            VehicleModuleSpec("SAS", "Czujnik kąta skrętu (SAS)", "764", "76C", "0100")
        )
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
    private var isModuleScanRunning = false
    private var isSettingsExpanded = false
    private var isFuelTripGroupExpanded = true
    private var isOilGroupExpanded = false
    private var isDpfGroupExpanded = true
    private var isDiagGroupExpanded = false
    private var isChartGroupExpanded = true
    private var isLogExpanded = false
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
    private val ifaceRttHistory = ArrayDeque<Float>()
    private val ifaceStabilityHistory = ArrayDeque<Float>()
    private lateinit var tvInterfaceHealthSummary: TextView
    private lateinit var interfaceRttChartView: TelemetryChartView
    private lateinit var interfaceStabilityChartView: TelemetryChartView

    private val toneLock = Any()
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

    private lateinit var logGroupToggleBtn: Button

    private lateinit var sectionsHost: LinearLayout
    private val activeSectionGroups = mutableListOf<SectionGroupId>()
    private val customSectionTitles = mutableMapOf<SectionGroupId, String>()
    private val sectionHeaderViews = mutableMapOf<SectionGroupId, View>()
    private val sectionBodyViews = mutableMapOf<SectionGroupId, View>()

    private val sectionTileViews = mutableMapOf<SectionTileId, View>()
    private val sectionTileOrder = mutableMapOf<SectionGroupId, MutableList<SectionTileId>>()
    private val hiddenSectionTiles = mutableSetOf<SectionTileId>()
    private val customSectionTileTitles = mutableMapOf<SectionTileId, String>()
    private val customSectionTileHints = mutableMapOf<SectionTileId, String>()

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

    private val moduleScanResults = mutableMapOf<String, ModuleScanResult>()
    private var isAllModulesTabSelected: Boolean = false
    private lateinit var btnTabDtc: Button
    private lateinit var btnTabAllModules: Button
    private lateinit var dtcSubPanel: LinearLayout
    private lateinit var allModulesSubPanel: LinearLayout
    private lateinit var tvModulesScanSummary: TextView
    private lateinit var btnScanAllModules: Button
    private lateinit var modulesGridHost: LinearLayout

    private var ecuOilRemainingPercent: Int? = null
    private var ecuOilUsedPercent: Int? = null
    private var ecuOilDidSource: String? = null
    private var pendingOilRemainingSample: Int? = null

    private lateinit var fuelTripGroupToggleBtn: Button

    private lateinit var oilGroupToggleBtn: Button
    private lateinit var oilGroupPanel: LinearLayout
    private lateinit var oilIntervalBox: LinearLayout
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
    private var fallbackDpfSootView: TextView? = null

    private lateinit var diagGroupToggleBtn: Button
    private lateinit var diagGroupPanel: LinearLayout
    private lateinit var diagRailBox: LinearLayout
    private lateinit var diagEgrIatBox: LinearLayout
    private lateinit var diagCrankBox: LinearLayout
    private lateinit var diagElmBox: LinearLayout
    private lateinit var diagDtcBox: LinearLayout
    private lateinit var tvDiagRailTitle: TextView
    private lateinit var tvDiagRailValue: TextView
    private lateinit var tvDiagEgrIatTitle: TextView
    private lateinit var tvDiagEgrIatValue: TextView
    private lateinit var tvDiagCrankTitle: TextView
    private lateinit var tvDiagCrankVoltValue: TextView
    private lateinit var tvDiagElmTitle: TextView
    private lateinit var tvDiagElmQualityValue: TextView
    private lateinit var tvDiagDtcTitle: TextView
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
    private var fallbackTripHistoryList: LinearLayout? = null

    private val prefs by lazy {
        getSharedPreferences("insignia_diag_prefs", Context.MODE_PRIVATE)
    }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions.values.isNotEmpty() && permissions.values.all { it }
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

    private fun bindViewByNames(vararg names: String): View? {
        for (name in names) {
            val v = runCatching {
                binding.javaClass.getField(name).get(binding) as? View
            }.getOrNull()
            if (v != null) return v
        }
        return null
    }

    private fun bindTextByNames(vararg names: String): TextView? {
        for (name in names) {
            val tv = runCatching {
                binding.javaClass.getField(name).get(binding) as? TextView
            }.getOrNull()
            if (tv != null) return tv
        }
        return null
    }

    private fun setGaugeThemeSafe(
        gauge: View,
        dark: Boolean,
        trackHex: String,
        activeHex: String,
        textHex: String
    ) {
        val mSetTheme = runCatching {
            gauge.javaClass.getMethod(
                "setTheme",
                Boolean::class.javaPrimitiveType,
                String::class.java,
                String::class.java,
                String::class.java
            )
        }.getOrNull()
        if (mSetTheme != null) {
            runCatching { mSetTheme.invoke(gauge, dark, trackHex, activeHex, textHex) }
            return
        }
        val mConfigure = runCatching {
            gauge.javaClass.getMethod(
                "configure",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                String::class.java,
                Boolean::class.javaPrimitiveType
            )
        }.getOrNull()
        if (mConfigure != null) {
            val isRpm = gauge == binding.gaugeRpm
            runCatching {
                mConfigure.invoke(
                    gauge,
                    0f,
                    if (isRpm) 5000f else 240f,
                    activeHex,
                    isRpm
                )
            }
        }
    }

    private fun setDpfBarThemeSafe(barView: View?, dark: Boolean, trackHex: String, textHex: String) {
        if (barView == null) return
        val mSetTheme = runCatching {
            barView.javaClass.getMethod(
                "setTheme",
                Boolean::class.javaPrimitiveType,
                String::class.java,
                String::class.java
            )
        }.getOrNull()
        if (mSetTheme != null) {
            runCatching { mSetTheme.invoke(barView, dark, trackHex, textHex) }
        }
    }

    private suspend fun initializeElmSafe(): Result<Unit> {
        for (methodName in listOf("initializeElm", "initialize", "initElm", "setupElm")) {
            val m = runCatching { elmManager.javaClass.getMethod(methodName) }.getOrNull()
            if (m != null) {
                val res = runCatching { m.invoke(elmManager) }
                val typed = res.getOrNull()
                if (typed is Result<*>) {
                    return if (typed.isSuccess) Result.success(Unit)
                    else Result.failure(typed.exceptionOrNull() ?: IllegalStateException("Błąd ELM"))
                }
                if (res.isSuccess) return Result.success(Unit)
            }
        }
        for (cmd in listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) {
            elmManager.sendCommand(cmd)
            delay(80L)
        }
        return Result.success(Unit)
    }

    private suspend fun resetBroadcastHeadersSafe() {
        runCatching {
            elmManager.sendCommand("ATAR")
            elmManager.sendCommand("ATCR0")
            elmManager.sendCommand("ATSH 7DF")
        }
    }

    private fun writeFileToDownloadsOrFallback(
        fileName: String,
        mimeType: String,
        content: String,
        successLabel: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    appendLog("Zapisano $successLabel w Pobrane: $fileName")
                    return
                }
            } catch (_: Exception) {
            }
        } else {
            try {
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                    val outFile = File(downloadsDir, fileName)
                    outFile.writeText(content, Charsets.UTF_8)
                    appendLog("Zapisano $successLabel w Pobrane: $fileName")
                    return
                }
            } catch (_: Exception) {
            }
        }

        try {
            val fallbackDir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(content, Charsets.UTF_8)
            appendLog("Zapisano $successLabel: ${outFile.absolutePath}")
        } catch (err: Exception) {
            appendLog("Błąd zapisu ($successLabel): ${err.message}")
        }
    }

    private fun setGaugeValueIfSupported(gauge: View, value: Float) {
        for (methodName in listOf("setValueAnimated", "setValue", "setProgress")) {
            val method = runCatching {
                gauge.javaClass.getMethod(methodName, Float::class.javaPrimitiveType)
            }.getOrNull()
            if (method != null) {
                runCatching { method.invoke(gauge, value) }
                return
            }
        }
    }

    private fun setDpfBarPercentSafe(percent: Int, threshold: Int) {
        val barView = runCatching {
            binding.javaClass.getField("dpfBarView").get(binding) as? DpfBarView
        }.getOrNull()
        barView?.setDpfPercent(percent, threshold = threshold)
    }

    private fun setDpfSootPercentSafe(text: String, color: Int) {
        val tv = bindTextByNames("tvDpfSootPercent")
        if (tv != null) {
            tv.text = text
            tv.setTextColor(color)
            return
        }
        if (fallbackDpfSootView == null && ::dpfGroupContent.isInitialized) {
            val density = resources.displayMetrics.density
            fallbackDpfSootView = TextView(this).apply {
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(
                    (12 * density).toInt(),
                    (6 * density).toInt(),
                    (12 * density).toInt(),
                    (6 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }
            dpfGroupContent.addView(fallbackDpfSootView, 1)
        }
        fallbackDpfSootView?.let {
            it.text = "Zapełnienie DPF: $text"
            it.setTextColor(color)
        }
    }

    private fun setRegenStatusSafe(text: String, color: Int) {
        bindTextByNames("tvRegenValue")?.apply {
            this.text = text
            setTextColor(color)
        }
    }

    private fun resolveTripHistoryListContainer(): LinearLayout {
        val fromBinding = runCatching {
            binding.javaClass.getField("layoutTripHistoryList").get(binding) as? LinearLayout
        }.getOrNull()
        if (fromBinding != null) return fromBinding

        if (fallbackTripHistoryList == null) {
            val density = resources.displayMetrics.density
            fallbackTripHistoryList = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt() }
            }
            binding.layoutTripHistoryContainer.addView(fallbackTripHistoryList)
        }
        return fallbackTripHistoryList!!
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
        setupCollapsibleBottomLog()
        setupSectionGroupsSystem()
        setupSectionTilesCustomization()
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
        updateBottomLogUi(animated = false)
        updateInterfaceHealthUi()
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
                    saveSoundSettings()
                    updateSoundUi()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                rebuildToneGenerator()
                if (soundsEnabled && soundVolumePercent > 0) {
                    playSound(SoundEvent.TRIP_SAVED)
                    appendLog("Głośność dźwięków: ${soundVolumePercent}%.")
                } else {
                    appendLog("Dźwięk wyciszony.")
                }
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
            lifecycleScope.launch {
                runCatching { elmManager.disconnect() }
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

    private fun setupCollapsibleBottomLog() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        val parent = binding.tvLog.parent as? ViewGroup ?: return

        if (!::logGroupToggleBtn.isInitialized) {
            logGroupToggleBtn = Button(this).apply {
                textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setAllCaps(false)
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                backgroundTintList = null
                setPadding(pad, (12 * density).toInt(), pad, (12 * density).toInt())
                setOnClickListener {
                    isLogExpanded = !isLogExpanded
                    updateBottomLogUi(animated = true)
                }
            }
        }

        (logGroupToggleBtn.parent as? ViewGroup)?.removeView(logGroupToggleBtn)
        (binding.tvLog.parent as? ViewGroup)?.removeView(binding.tvLog)

        logGroupToggleBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = gap
        }

        binding.tvLog.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (6 * density).toInt()
        }
        binding.tvLog.visibility = if (isLogExpanded) View.VISIBLE else View.GONE

        parent.addView(logGroupToggleBtn)
        parent.addView(binding.tvLog)
    }

    private fun updateBottomLogUi(animated: Boolean = true) {
        if (!::logGroupToggleBtn.isInitialized) return
        val dark = resolveDarkTheme()
        val arrow = if (isLogExpanded) "▲" else "▼"
        logGroupToggleBtn.text = "📜 Logi OBD $arrow"

        val fill = Color.parseColor(if (dark) "#1A2336" else "#F1F5F9")
        val stroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val textCol = Color.parseColor(if (dark) "#E5E7EB" else "#1F2937")
        styleRoundedCard(logGroupToggleBtn, fillColor = fill, strokeColor = stroke, radiusDp = 13f)
        logGroupToggleBtn.setTextColor(textCol)

        if (animated) {
            setPanelVisibilityAnimated(binding.tvLog, isLogExpanded)
        } else {
            binding.tvLog.visibility = if (isLogExpanded) View.VISIBLE else View.GONE
        }
    }

    private fun setupSectionTilesCustomization() {
        sectionTileViews.clear()
        sectionTileOrder.clear()

        SectionGroupId.entries.forEach { sec ->
            sectionTileOrder[sec] = SectionTileId.entries.filter { it.section == sec }.toMutableList()
        }

        sectionTileViews[SectionTileId.FUEL_INSTANT] = binding.cardInstantFuel
        sectionTileViews[SectionTileId.FUEL_TRIP_CUR] = binding.cardTripCurrent
        sectionTileViews[SectionTileId.FUEL_TRIP_LAST] = binding.cardLastTrip
        sectionTileViews[SectionTileId.FUEL_TRIP_HIST] = binding.cardTripHistory

        if (::oilIntervalBox.isInitialized) sectionTileViews[SectionTileId.OIL_INTERVAL] = oilIntervalBox
        if (::oilTempBox.isInitialized) sectionTileViews[SectionTileId.OIL_TEMP_BOX] = oilTempBox

        sectionTileViews[SectionTileId.DPF_SOOT] = binding.cardDpfSoot
        sectionTileViews[SectionTileId.DPF_REGEN] = binding.cardDpfRegen
        sectionTileViews[SectionTileId.DPF_DIST] = binding.cardDpfDistance
        sectionTileViews[SectionTileId.DPF_TEMP] = binding.cardDpfTemp
        sectionTileViews[SectionTileId.DPF_DIFF] = binding.cardDpfDiff

        if (::diagRailBox.isInitialized) sectionTileViews[SectionTileId.DIAG_RAIL] = diagRailBox
        if (::diagEgrIatBox.isInitialized) sectionTileViews[SectionTileId.DIAG_EGR_IAT] = diagEgrIatBox
        if (::diagCrankBox.isInitialized) sectionTileViews[SectionTileId.DIAG_CRANK] = diagCrankBox
        if (::diagElmBox.isInitialized) sectionTileViews[SectionTileId.DIAG_ELM] = diagElmBox
        if (::diagDtcBox.isInitialized) sectionTileViews[SectionTileId.DIAG_DTC] = diagDtcBox

        sectionTileViews.forEach { (tileId, view) ->
            view.isLongClickable = true
            view.setOnLongClickListener {
                showSectionTileActionDialog(tileId)
                true
            }
        }

        loadSectionTilesConfig()
        applyCustomLabelsToSectionTiles()
        rebuildSectionTileLayouts()
    }

    private fun getEffectiveSectionTileTitle(tileId: SectionTileId): String {
        return customSectionTileTitles[tileId]?.takeIf { it.isNotBlank() } ?: tileId.defaultTitle
    }

    private fun getEffectiveSectionTileHint(tileId: SectionTileId): String {
        return customSectionTileHints[tileId]?.takeIf { it.isNotBlank() } ?: tileId.defaultHint
    }

    private fun loadSectionTilesConfig() {
        hiddenSectionTiles.clear()
        customSectionTileTitles.clear()
        customSectionTileHints.clear()

        val hiddenRaw = prefs.getString("section_tiles_hidden", null)
        if (!hiddenRaw.isNullOrBlank()) {
            hiddenRaw.split(",").mapNotNull { k ->
                SectionTileId.entries.firstOrNull { it.key == k.trim() }
            }.forEach { hiddenSectionTiles.add(it) }
        }

        SectionGroupId.entries.forEach { sec ->
            val defaultList = SectionTileId.entries.filter { it.section == sec }
            val savedOrder = prefs.getString("section_tile_order_${sec.key}", null)
            val ordered = mutableListOf<SectionTileId>()
            if (!savedOrder.isNullOrBlank()) {
                savedOrder.split(",").mapNotNull { k ->
                    defaultList.firstOrNull { it.key == k.trim() }
                }.distinct().forEach { ordered.add(it) }
            }
            defaultList.forEach { if (!ordered.contains(it)) ordered.add(it) }
            sectionTileOrder[sec] = ordered
        }

        SectionTileId.entries.forEach { id ->
            val t = prefs.getString("section_tile_title_${id.key}", null)
            if (!t.isNullOrBlank()) customSectionTileTitles[id] = t
            val h = prefs.getString("section_tile_hint_${id.key}", null)
            if (!h.isNullOrBlank()) customSectionTileHints[id] = h
        }
    }

    private fun saveSectionTilesConfig() {
        val editor = prefs.edit()
        editor.putString("section_tiles_hidden", hiddenSectionTiles.joinToString(",") { it.key })
        SectionGroupId.entries.forEach { sec ->
            val list = sectionTileOrder[sec].orEmpty()
            editor.putString("section_tile_order_${sec.key}", list.joinToString(",") { it.key })
        }
        SectionTileId.entries.forEach { id ->
            val t = customSectionTileTitles[id]
            if (t.isNullOrBlank()) editor.remove("section_tile_title_${id.key}")
            else editor.putString("section_tile_title_${id.key}", t)

            val h = customSectionTileHints[id]
            if (h.isNullOrBlank()) editor.remove("section_tile_hint_${id.key}")
            else editor.putString("section_tile_hint_${id.key}", h)
        }
        editor.apply()
    }

    private fun applyCustomLabelsToSectionTiles() {
        customSectionTileTitles[SectionTileId.FUEL_INSTANT]?.let { binding.tvInstantFuelTitle.text = it }
        customSectionTileTitles[SectionTileId.FUEL_TRIP_CUR]?.let { binding.tvTripCurrentTitle.text = it }
        customSectionTileTitles[SectionTileId.FUEL_TRIP_LAST]?.let { binding.tvLastTripTitle.text = it }
        customSectionTileHints[SectionTileId.FUEL_TRIP_LAST]?.let { binding.tvLastTripHint.text = it }
        customSectionTileTitles[SectionTileId.FUEL_TRIP_HIST]?.let { binding.tvTripHistoryTitle.text = it }

        if (::tvOilMileageTitle.isInitialized) {
            tvOilMileageTitle.text = getEffectiveSectionTileTitle(SectionTileId.OIL_INTERVAL)
            tvOilTempCardTitle.text = getEffectiveSectionTileTitle(SectionTileId.OIL_TEMP_BOX)
            tvOilTempCardHint.text = getEffectiveSectionTileHint(SectionTileId.OIL_TEMP_BOX)
        }

        customSectionTileTitles[SectionTileId.DPF_SOOT]?.let { bindTextByNames("tvDpfSootTitle")?.text = it }
        customSectionTileTitles[SectionTileId.DPF_REGEN]?.let { bindTextByNames("tvRegenTitle")?.text = it }
        customSectionTileTitles[SectionTileId.DPF_DIST]?.let { bindTextByNames("tvDpfDistTitle")?.text = it }
        customSectionTileHints[SectionTileId.DPF_DIST]?.let { bindTextByNames("tvDpfDistHint")?.text = it }
        customSectionTileTitles[SectionTileId.DPF_TEMP]?.let { binding.tvDpfTempTitle.text = it }
        customSectionTileHints[SectionTileId.DPF_TEMP]?.let { binding.tvDpfTempHint.text = it }
        customSectionTileTitles[SectionTileId.DPF_DIFF]?.let { binding.tvDpfDiffTitle.text = it }
        customSectionTileHints[SectionTileId.DPF_DIFF]?.let { binding.tvDpfDiffHint.text = it }

        if (::tvDiagRailTitle.isInitialized) {
            tvDiagRailTitle.text = getEffectiveSectionTileTitle(SectionTileId.DIAG_RAIL)
            tvDiagEgrIatTitle.text = getEffectiveSectionTileTitle(SectionTileId.DIAG_EGR_IAT)
            tvDiagCrankTitle.text = getEffectiveSectionTileTitle(SectionTileId.DIAG_CRANK)
            tvDiagElmTitle.text = getEffectiveSectionTileTitle(SectionTileId.DIAG_ELM)
            tvDiagDtcTitle.text = getEffectiveSectionTileTitle(SectionTileId.DIAG_DTC)
        }
    }

    private fun rebuildSectionTileLayouts() {
        val density = resources.displayMetrics.density
        val margin = (8 * density).toInt()

        val fuelBody = sectionBodyViews[SectionGroupId.FUEL_TRIP] as? LinearLayout
        if (fuelBody != null) {
            val ordered = sectionTileOrder[SectionGroupId.FUEL_TRIP].orEmpty()
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                (v.parent as? ViewGroup)?.removeView(v)
            }
            ordered.forEachIndexed { idx, tid ->
                val v = sectionTileViews[tid] ?: return@forEachIndexed
                if (hiddenSectionTiles.contains(tid)) {
                    v.visibility = View.GONE
                } else {
                    v.visibility = View.VISIBLE
                    (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (idx == 0) 0 else margin
                    fuelBody.addView(v)
                }
            }
        }

        if (::oilGroupPanel.isInitialized) {
            val ordered = sectionTileOrder[SectionGroupId.OIL].orEmpty()
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                (v.parent as? ViewGroup)?.removeView(v)
            }
            var addedCount = 0
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                if (hiddenSectionTiles.contains(tid)) {
                    v.visibility = View.GONE
                } else {
                    v.visibility = View.VISIBLE
                    (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (addedCount == 0) 0 else margin
                    oilGroupPanel.addView(v)
                    addedCount++
                }
            }
        }

        if (::dpfGroupContent.isInitialized) {
            val ordered = sectionTileOrder[SectionGroupId.DPF].orEmpty()
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                (v.parent as? ViewGroup)?.removeView(v)
            }
            val headerIdx = dpfGroupContent.indexOfChild(binding.tvDpfSectionHeader)
            val startIdx = if (headerIdx >= 0) headerIdx + 1 else 0
            var addedCount = 0
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                if (hiddenSectionTiles.contains(tid)) {
                    v.visibility = View.GONE
                } else {
                    v.visibility = View.VISIBLE
                    (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (addedCount == 0) 0 else margin
                    dpfGroupContent.addView(v, (startIdx + addedCount).coerceAtMost(dpfGroupContent.childCount))
                    addedCount++
                }
            }
        }

        if (::dtcSubPanel.isInitialized) {
            val ordered = sectionTileOrder[SectionGroupId.DIAG].orEmpty()
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                (v.parent as? ViewGroup)?.removeView(v)
            }
            var addedCount = 0
            ordered.forEach { tid ->
                val v = sectionTileViews[tid] ?: return@forEach
                if (hiddenSectionTiles.contains(tid)) {
                    v.visibility = View.GONE
                } else {
                    v.visibility = View.VISIBLE
                    (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (addedCount == 0) 0 else margin
                    dtcSubPanel.addView(v, addedCount.coerceAtMost(dtcSubPanel.childCount))
                    addedCount++
                }
            }
        }
    }

    private fun showSectionTileActionDialog(tileId: SectionTileId) {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val sec = tileId.section
        val orderedList = sectionTileOrder[sec].orEmpty()
        val pos = orderedList.indexOf(tileId) + 1

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "🧩 Kafelek: ${getEffectiveSectionTileTitle(tileId)}"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val subTv = TextView(this).apply {
            text = "${getEffectiveSectionTitle(sec)} · Pozycja $pos z ${orderedList.size}"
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

        addActionButton("✏️ Edytuj nazwę i opis kafelka") {
            showEditSectionTileDialog(tileId)
        }

        val candidates = orderedList.filter { it != tileId && !hiddenSectionTiles.contains(it) }
        if (candidates.isNotEmpty()) {
            addActionButton("⇄ Zamień miejscami w sekcji") {
                showSwapSectionTileDialog(tileId)
            }
        }

        val hiddenInSec = orderedList.filter { hiddenSectionTiles.contains(it) }
        if (hiddenInSec.isNotEmpty()) {
            addActionButton("➕ Przywróć ukryte kafelki (${hiddenInSec.size})") {
                hiddenSectionTiles.removeAll(hiddenInSec.toSet())
                saveSectionTilesConfig()
                rebuildSectionTileLayouts()
                applyThemeNow()
                appendLog("Przywrócono ukryte kafelki w sekcji.")
            }
        }

        val visibleCount = orderedList.count { !hiddenSectionTiles.contains(it) }
        if (visibleCount > 1) {
            addActionButton(
                label = "🗑️ Ukryj ten kafelek",
                accentBg = Color.parseColor(if (dark) "#3F151D" else "#FEE2E2"),
                textColor = Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
            ) {
                hiddenSectionTiles.add(tileId)
                saveSectionTilesConfig()
                rebuildSectionTileLayouts()
                appendLog("Ukryto kafelek: ${getEffectiveSectionTileTitle(tileId)}")
            }
        }

        addActionButton("↺ Przywróć domyślny układ sekcji") {
            SectionTileId.entries.filter { it.section == sec }.forEach { item ->
                hiddenSectionTiles.remove(item)
                customSectionTileTitles.remove(item)
                customSectionTileHints.remove(item)
            }
            sectionTileOrder[sec] = SectionTileId.entries.filter { it.section == sec }.toMutableList()
            saveSectionTilesConfig()
            applyCustomLabelsToSectionTiles()
            rebuildSectionTileLayouts()
            applyThemeNow()
            appendLog("Przywrócono domyślne kafelki dla: ${getEffectiveSectionTitle(sec)}")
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

    private fun showSwapSectionTileDialog(sourceTile: SectionTileId) {
        val sec = sourceTile.section
        val ordered = sectionTileOrder[sec].orEmpty()
        val candidates = ordered.filter { it != sourceTile && !hiddenSectionTiles.contains(it) }
        if (candidates.isEmpty()) return

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "⇄ Zamień „${getEffectiveSectionTileTitle(sourceTile)}” z:"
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
            val btn = Button(this).apply {
                text = getEffectiveSectionTileTitle(targetTile)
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
                    val list = sectionTileOrder[sec]
                    if (list != null) {
                        val idxA = list.indexOf(sourceTile)
                        val idxB = list.indexOf(targetTile)
                        if (idxA != -1 && idxB != -1) {
                            list[idxA] = targetTile
                            list[idxB] = sourceTile
                            saveSectionTilesConfig()
                            rebuildSectionTileLayouts()
                            applyThemeNow()
                        }
                    }
                    dialogRef?.dismiss()
                }
            }
            styleRoundedCard(btn, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            box.addView(btn)
        }

        dialogRef = showStyledCardDialog(box)
    }

    private fun showEditSectionTileDialog(tileId: SectionTileId) {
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
            text = "✏️ Edycja kafelka w sekcji"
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
            setText(getEffectiveSectionTileTitle(tileId))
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
            text = "Opis / norma"
            textSize = 12.5f
            setTextColor(textSecondary)
        }
        val etHint = EditText(this).apply {
            setText(getEffectiveSectionTileHint(tileId))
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

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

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
                customSectionTileTitles.remove(tileId)
                customSectionTileHints.remove(tileId)
                saveSectionTilesConfig()
                applyCustomLabelsToSectionTiles()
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
                    customSectionTileTitles[tileId] = newTitle
                } else {
                    customSectionTileTitles.remove(tileId)
                }
                if (newHint.isNotEmpty() && newHint != tileId.defaultHint) {
                    customSectionTileHints[tileId] = newHint
                } else {
                    customSectionTileHints.remove(tileId)
                }
                saveSectionTilesConfig()
                applyCustomLabelsToSectionTiles()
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

    private fun getEffectiveSectionTitle(groupId: SectionGroupId): String {
        return customSectionTitles[groupId]?.takeIf { it.isNotBlank() } ?: groupId.defaultTitle
    }

    private fun isSectionExpanded(groupId: SectionGroupId): Boolean = when (groupId) {
        SectionGroupId.FUEL_TRIP -> isFuelTripGroupExpanded
        SectionGroupId.OIL -> isOilGroupExpanded
        SectionGroupId.DPF -> isDpfGroupExpanded
        SectionGroupId.CHARTS -> isChartGroupExpanded
        SectionGroupId.DIAG -> isDiagGroupExpanded
    }

    private fun formatSectionHeaderText(groupId: SectionGroupId): String {
        val arrow = if (isSectionExpanded(groupId)) "▲" else "▼"
        return "${getEffectiveSectionTitle(groupId)} $arrow"
    }

    private fun setupSectionGroupsSystem() {
        if (!::fuelTripGroupToggleBtn.isInitialized ||
            !::oilGroupToggleBtn.isInitialized ||
            !::dpfGroupToggleBtn.isInitialized ||
            !::chartGroupToggleBtn.isInitialized ||
            !::diagGroupToggleBtn.isInitialized
        ) return

        val parent = fuelTripGroupToggleBtn.parent as? ViewGroup ?: return
        val insertIdx = parent.indexOfChild(fuelTripGroupToggleBtn).coerceAtLeast(0)

        val fuelTripBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            binding.cardInstantFuel,
            binding.cardTripCurrent,
            binding.cardLastTrip,
            binding.cardTripHistory
        ).forEach { v ->
            (v.parent as? ViewGroup)?.removeView(v)
            fuelTripBody.addView(v)
        }

        val oilBody = oilGroupPanel
        val dpfBody = dpfGroupContent
        val chartsBody = chartGroupPanel
        val diagBody = diagGroupPanel

        sectionHeaderViews[SectionGroupId.FUEL_TRIP] = fuelTripGroupToggleBtn
        sectionBodyViews[SectionGroupId.FUEL_TRIP] = fuelTripBody

        sectionHeaderViews[SectionGroupId.OIL] = oilGroupToggleBtn
        sectionBodyViews[SectionGroupId.OIL] = oilBody

        sectionHeaderViews[SectionGroupId.DPF] = dpfGroupToggleBtn
        sectionBodyViews[SectionGroupId.DPF] = dpfBody

        sectionHeaderViews[SectionGroupId.CHARTS] = chartGroupToggleBtn
        sectionBodyViews[SectionGroupId.CHARTS] = chartsBody

        sectionHeaderViews[SectionGroupId.DIAG] = diagGroupToggleBtn
        sectionBodyViews[SectionGroupId.DIAG] = diagBody

        SectionGroupId.entries.forEach { gid ->
            val hdr = sectionHeaderViews[gid]
            val bdy = sectionBodyViews[gid]
            (hdr?.parent as? ViewGroup)?.removeView(hdr)
            (bdy?.parent as? ViewGroup)?.removeView(bdy)

            hdr?.isLongClickable = true
            hdr?.setOnLongClickListener {
                showSectionGroupActionDialog(gid)
                true
            }
        }

        sectionsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        parent.addView(sectionsHost, insertIdx)

        loadSectionGroupsConfig()
        rebuildSectionGroupsOrder()
    }

    private fun loadSectionGroupsConfig() {
        activeSectionGroups.clear()
        customSectionTitles.clear()

        val savedOrder = prefs.getString("section_groups_order", null)
        if (!savedOrder.isNullOrBlank()) {
            savedOrder.split(",")
                .mapNotNull { key -> SectionGroupId.entries.firstOrNull { it.key == key.trim() } }
                .distinct()
                .forEach { activeSectionGroups.add(it) }
        }
        if (activeSectionGroups.isEmpty()) {
            SectionGroupId.entries.filter { it.defaultVisible }.forEach { activeSectionGroups.add(it) }
        }

        SectionGroupId.entries.forEach { gid ->
            val t = prefs.getString("section_group_title_${gid.key}", null)
            if (!t.isNullOrBlank()) {
                customSectionTitles[gid] = t
            }
        }
    }

    private fun saveSectionGroupsConfig() {
        val editor = prefs.edit()
        editor.putString("section_groups_order", activeSectionGroups.joinToString(",") { it.key })
        SectionGroupId.entries.forEach { gid ->
            val t = customSectionTitles[gid]
            if (t.isNullOrBlank()) editor.remove("section_group_title_${gid.key}")
            else editor.putString("section_group_title_${gid.key}", t)
        }
        editor.apply()
    }

    private fun rebuildSectionGroupsOrder() {
        if (!::sectionsHost.isInitialized) return
        val density = resources.displayMetrics.density
        val gap = (10 * density).toInt()

        sectionHeaderViews.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        sectionBodyViews.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        sectionsHost.removeAllViews()

        activeSectionGroups.forEachIndexed { idx, gid ->
            val hdr = sectionHeaderViews[gid] ?: return@forEachIndexed
            val bdy = sectionBodyViews[gid] ?: return@forEachIndexed
            hdr.visibility = View.VISIBLE
            (hdr.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (idx == 0) 0 else gap
            sectionsHost.addView(hdr)
            sectionsHost.addView(bdy)
        }

        applyThemeNow()
    }

    private fun showSectionGroupActionDialog(groupId: SectionGroupId) {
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
            text = "🧩 Grupa: ${getEffectiveSectionTitle(groupId)}"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val subTv = TextView(this).apply {
            text = "Pozycja ${activeSectionGroups.indexOf(groupId) + 1} z ${activeSectionGroups.size}"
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

        addActionButton("⇄ Zamień miejscami z inną grupą") {
            showSwapSectionGroupDialog(groupId)
        }

        addActionButton("✏️ Edytuj nazwę grupy") {
            showEditSectionGroupDialog(groupId)
        }

        val hiddenGroups = SectionGroupId.entries.filter { !activeSectionGroups.contains(it) }
        if (hiddenGroups.isNotEmpty()) {
            addActionButton("➕ Dodaj grupę (${hiddenGroups.size} dostępnych)") {
                showAddSectionGroupDialog(insertAfter = groupId)
            }
        }

        if (activeSectionGroups.size > 1) {
            addActionButton(
                label = "🗑️ Ukryj tę grupę z ekranu",
                accentBg = Color.parseColor(if (dark) "#3F151D" else "#FEE2E2"),
                textColor = Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
            ) {
                activeSectionGroups.remove(groupId)
                saveSectionGroupsConfig()
                rebuildSectionGroupsOrder()
                appendLog("Ukryto grupę: ${getEffectiveSectionTitle(groupId)}")
            }
        }

        addActionButton("↺ Przywróć domyślny układ grup") {
            activeSectionGroups.clear()
            SectionGroupId.entries.filter { it.defaultVisible }.forEach { activeSectionGroups.add(it) }
            customSectionTitles.clear()
            saveSectionGroupsConfig()
            rebuildSectionGroupsOrder()
            appendLog("Przywrócono domyślny układ grup.")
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

    private fun showSwapSectionGroupDialog(sourceGroup: SectionGroupId) {
        val candidates = activeSectionGroups.filter { it != sourceGroup }
        if (candidates.isEmpty()) return

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "⇄ Zamień „${getEffectiveSectionTitle(sourceGroup)}” z:"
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

        candidates.forEach { targetGroup ->
            val pos = activeSectionGroups.indexOf(targetGroup) + 1
            val btn = Button(this).apply {
                text = "#$pos · ${getEffectiveSectionTitle(targetGroup)}"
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
                    val idxA = activeSectionGroups.indexOf(sourceGroup)
                    val idxB = activeSectionGroups.indexOf(targetGroup)
                    if (idxA != -1 && idxB != -1) {
                        activeSectionGroups[idxA] = targetGroup
                        activeSectionGroups[idxB] = sourceGroup
                        saveSectionGroupsConfig()
                        rebuildSectionGroupsOrder()
                        appendLog("Zamieniono grupy: ${getEffectiveSectionTitle(sourceGroup)} ↔ ${getEffectiveSectionTitle(targetGroup)}")
                    }
                    dialogRef?.dismiss()
                }
            }
            styleRoundedCard(btn, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            box.addView(btn)
        }

        dialogRef = showStyledCardDialog(box)
    }

    private fun showEditSectionGroupDialog(groupId: SectionGroupId) {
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
            text = "✏️ Edycja nazwy grupy"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }
        box.addView(titleTv)

        val lbl = TextView(this).apply {
            text = "Nowa nazwa grupy"
            textSize = 12.5f
            setTextColor(textSecondary)
        }
        val et = EditText(this).apply {
            setText(getEffectiveSectionTitle(groupId))
            setTextColor(textPrimary)
            textSize = 14.5f
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }
        styleRoundedCard(et, fillColor = inputBg, strokeColor = inputStroke, radiusDp = 12f)
        box.addView(lbl)
        box.addView(et)

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val resetBtn = Button(this).apply {
            text = "Domyślna"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener {
                customSectionTitles.remove(groupId)
                saveSectionGroupsConfig()
                applyThemeNow()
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
                val newName = et.text.toString().trim()
                if (newName.isNotEmpty() && newName != groupId.defaultTitle) {
                    customSectionTitles[groupId] = newName
                } else {
                    customSectionTitles.remove(groupId)
                }
                saveSectionGroupsConfig()
                applyThemeNow()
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

    private fun showAddSectionGroupDialog(insertAfter: SectionGroupId) {
        val available = SectionGroupId.entries.filter { !activeSectionGroups.contains(it) }
        if (available.isEmpty()) return

        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(box, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "➕ Dodaj grupę na ekran"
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

        available.forEach { newGroup ->
            val btn = Button(this).apply {
                text = getEffectiveSectionTitle(newGroup)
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
                    val idx = activeSectionGroups.indexOf(insertAfter)
                    if (idx != -1 && idx + 1 <= activeSectionGroups.size) {
                        activeSectionGroups.add(idx + 1, newGroup)
                    } else {
                        activeSectionGroups.add(newGroup)
                    }
                    saveSectionGroupsConfig()
                    rebuildSectionGroupsOrder()
                    appendLog("Dodano grupę: ${getEffectiveSectionTitle(newGroup)}")
                    dialogRef?.dismiss()
                }
            }
            styleRoundedCard(btn, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            box.addView(btn)
        }

        dialogRef = showStyledCardDialog(box)
    }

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

    private fun buildBackdropAndCornerClock() {
        val density = resources.displayMetrics.density

        backdropView = TelemetryBackdropView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            alpha = 0.85f
        }
        val rootContainer = (bindViewByNames("rootFrame") as? ViewGroup) ?: (binding.root as? ViewGroup)
        rootContainer?.addView(backdropView, 0)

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
        synchronized(queue) {
            if (queue.size >= 100) {
                queue.removeFirst()
            }
            queue.addLast(value)
        }
        if (metric == selectedChartMetric) {
            refreshSelectedChartView()
        }
    }

    private fun recordInterfaceHealthSample() {
        val rtt = lastRttMs ?: return
        synchronized(ifaceRttHistory) {
            if (ifaceRttHistory.size >= 80) ifaceRttHistory.removeFirst()
            ifaceRttHistory.addLast(rtt.toFloat())
        }

        val total = (obdOkCount + obdErrCount).coerceAtLeast(1)
        val stabilityPct = ((obdOkCount * 100.0) / total).toFloat().coerceIn(0f, 100f)
        synchronized(ifaceStabilityHistory) {
            if (ifaceStabilityHistory.size >= 80) ifaceStabilityHistory.removeFirst()
            ifaceStabilityHistory.addLast(stabilityPct)
        }

        updateInterfaceHealthUi()
    }

    private fun buildLiveChartsUi() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        chartGroupToggleBtn = Button(this).apply {
            text = formatSectionHeaderText(SectionGroupId.CHARTS)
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
        val rows = metrics.chunked(3)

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

        chartGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.CHARTS)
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
        val queue = chartSeries[metric]
        val values: List<Float> = if (queue != null) {
            synchronized(queue) { queue.toList() }
        } else {
            emptyList()
        }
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
            "bar", "V", "l/100", "l/h", "g/s" -> String.format(Locale.getDefault(), "%.2f %s", v, metric.unit).replace('.', ',')
            else -> String.format(Locale.getDefault(), "%d %s", v.toInt(), metric.unit)
        }

        if (values.isEmpty()) {
            tvChartStatsHeader.text = "${metric.label}: brak próbek · Połącz BT i uruchom odczyt"
        } else {
            val lastVal = values.lastOrNull() ?: 0f
            val cur = when (metric) {
                ChartMetric.SPEED -> (lastSpeed ?: lastVal.toInt()).toFloat()
                else -> lastVal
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
                val obj = arr.optJSONObject(i) ?: continue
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
        for (item in dpfRegenHistory.toList()) {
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

        val snapshot = dpfRegenHistory.toList()
        val count = snapshot.size
        val last = snapshot.firstOrNull()
        val distances = snapshot.mapNotNull { it.regenDistanceKm }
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

        val historySnapshot = dpfRegenHistory.toList()
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        styleRoundedCard(root, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(this).apply {
            text = "📊 Statystyki wypalań DPF (${historySnapshot.size}/20)"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        root.addView(titleTv)

        val avgDurSec = if (historySnapshot.isNotEmpty()) {
            historySnapshot.map { it.durationSec }.average().toLong()
        } else {
            0L
        }
        val avgDist = if (historySnapshot.any { it.regenDistanceKm != null }) {
            "${historySnapshot.mapNotNull { it.regenDistanceKm }.average().toInt()} km"
        } else {
            "— km"
        }

        val summaryTv = TextView(this).apply {
            text = "Średni czas: ${if (historySnapshot.isNotEmpty()) formatTripDuration(avgDurSec) else "—"} · Średni dystans: $avgDist"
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

        if (historySnapshot.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Brak zapisanych wypalań DPF. Proces zapisze się automatycznie po wykryciu i zakończeniu regeneracji."
                textSize = 13.5f
                setTextColor(textSecondary)
                setPadding(cardPad, cardPad, cardPad, cardPad)
            }
            styleRoundedCard(emptyTv, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            root.addView(emptyTv)
        } else {
            historySnapshot.forEachIndexed { idx, rec ->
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
        val snapshot = dpfRegenHistory.toList()
        if (snapshot.isEmpty()) {
            appendLog("Brak wypalań DPF do eksportu.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_DPF_Wypalania_$stamp.txt"
        val body = buildString {
            appendLine("Insignia Diag (2.0 CDTi A20DTH) - Historia wypalań DPF")
            snapshot.forEachIndexed { idx, r ->
                appendLine(
                    "${idx + 1}. ${r.startTimestamp} -> ${r.endTimestamp} | Sadza: ${r.sootStart ?: "-"}% -> ${r.sootEnd ?: "-"}% | " +
                        "Czas: ${formatTripDuration(r.durationSec)} | Max EGT: ${r.maxEgtC ?: "-"} C | " +
                        "Dystans: ${r.regenDistanceKm ?: "-"} km | ${r.statusNote}"
                )
            }
        }
        writeFileToDownloadsOrFallback(
            fileName = fileName,
            mimeType = "text/plain",
            content = body,
            successLabel = "historię DPF"
        )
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
        view.animate().cancel()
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
            } else {
                view.alpha = 1f
                view.translationY = 0f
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
            } else {
                view.alpha = 1f
                view.translationY = 0f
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

        tvInterfaceHealthSummary = TextView(this).apply {
            text = "📡 Połączenie i stabilność ELM327: brak próbek"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }

        interfaceRttChartView = TelemetryChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (125 * density).toInt()
            )
        }

        interfaceStabilityChartView = TelemetryChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (125 * density).toInt()
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }

        container.addView(tvFuelFactorLabel)
        container.addView(seekBarFuelFactor)
        container.addView(btnExportCsv)
        container.addView(tvThresholdsSummary)
        container.addView(btnEditThresholds)
        container.addView(btnConfigureWidgets)
        container.addView(tvInterfaceHealthSummary)
        container.addView(interfaceRttChartView)
        container.addView(interfaceStabilityChartView)
    }

    private fun updateInterfaceHealthUi() {
        if (!::tvInterfaceHealthSummary.isInitialized) return
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val total = obdOkCount + obdErrCount
        val stabPct = if (total > 0) (obdOkCount * 100.0) / total else 100.0
        val rttTxt = lastRttMs?.let { "${it} ms" } ?: "— ms"
        tvInterfaceHealthSummary.setTextColor(primary)
        tvInterfaceHealthSummary.text = String.format(
            Locale.getDefault(),
            "📡 Interfejs ELM327 · RTT: %s · Stabilność: %.1f%% (%d/%d)",
            rttTxt,
            stabPct,
            obdOkCount,
            total
        ).replace('.', ',')

        val rttSnapshot = synchronized(ifaceRttHistory) { ifaceRttHistory.toList() }
        val stabSnapshot = synchronized(ifaceStabilityHistory) { ifaceStabilityHistory.toList() }

        if (::interfaceRttChartView.isInitialized) {
            interfaceRttChartView.setSeries(
                points = rttSnapshot,
                unit = "ms",
                lineColor = Color.parseColor("#06B6D4"),
                darkTheme = dark
            )
        }
        if (::interfaceStabilityChartView.isInitialized) {
            interfaceStabilityChartView.setSeries(
                points = stabSnapshot,
                unit = "%",
                lineColor = Color.parseColor("#10B981"),
                darkTheme = dark
            )
        }
    }

    private fun openWidgetSelectorDialog() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        val targets: List<Triple<String, Class<out AppWidgetProvider>, String>> = listOf(
            Triple("4x1", InsigniaDiagWidgetProvider::class.java, "4x1")
        )

        val activeWidgets = mutableListOf<Triple<String, Int, String>>()
        targets.forEach { (label, clazz, tag) ->
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(this, clazz))
            }.getOrNull() ?: IntArray(0)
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
            "🚨 Progi ostrzegawcze: DPF ${alertSootThreshold}% · Płyn ${alertCoolantThreshold}°C · Olej ${alertOilThreshold}°C · EGT ${alertEgtThreshold}°C"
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
        val snapshot = tripHistory.toList()
        if (snapshot.isEmpty()) {
            appendLog("Brak tras w historii do eksportu CSV.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "Insignia_Trasy_$stamp.csv"
        val csvContent = buildString {
            appendLine("Lp;Data_i_powod;Dystans_km;Spalanie_l_100;Paliwo_l;Czas_sek")
            snapshot.forEachIndexed { idx, t ->
                appendLine(
                    "${idx + 1};\"${t.timestamp}\";${"%.2f".format(Locale.US, t.distanceKm)};" +
                        "${"%.2f".format(Locale.US, t.avgL100)};${"%.3f".format(Locale.US, t.fuelLiters)};${t.durationSec}"
                )
            }
        }
        writeFileToDownloadsOrFallback(
            fileName = fileName,
            mimeType = "text/csv",
            content = csvContent,
            successLabel = "CSV"
        )
    }

    private fun makeDiagSensorCard(title: String, initialValue: String): Pair<LinearLayout, Pair<TextView, TextView>> {
        val density = resources.displayMetrics.density
        val pad = (11 * density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (9 * density).toInt(), pad, (9 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val titleTv = TextView(this).apply {
            text = title
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
        }
        val valTv = TextView(this).apply {
            text = initialValue
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (2 * density).toInt() }
        }
        box.addView(titleTv)
        box.addView(valTv)
        return box to (titleTv to valTv)
    }

    private fun buildDiagGroupViews() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val gap = (10 * density).toInt()

        diagGroupToggleBtn = Button(this).apply {
            text = formatSectionHeaderText(SectionGroupId.DIAG)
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

        val subTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        btnTabDtc = Button(this).apply {
            text = "⚠️ DTC i czujniki"
            setAllCaps(false)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (5 * density).toInt()
            }
            setOnClickListener {
                isAllModulesTabSelected = false
                refreshDiagSubTabs()
            }
        }

        btnTabAllModules = Button(this).apply {
            text = "🧩 Moduły wszystkie"
            setAllCaps(false)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5 * density).toInt()
            }
            setOnClickListener {
                isAllModulesTabSelected = true
                refreshDiagSubTabs()
                if (moduleScanResults.isEmpty() && elmManager.isConnected()) {
                    scanAllVehicleModulesAndDtc()
                }
            }
        }

        subTabRow.addView(btnTabDtc)
        subTabRow.addView(btnTabAllModules)
        diagGroupPanel.addView(subTabRow)

        dtcSubPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val railCard = makeDiagSensorCard(SectionTileId.DIAG_RAIL.defaultTitle, "— bar")
        diagRailBox = railCard.first
        tvDiagRailTitle = railCard.second.first
        tvDiagRailValue = railCard.second.second

        val egrCard = makeDiagSensorCard(SectionTileId.DIAG_EGR_IAT.defaultTitle, "EGR: —% · IAT: — °C")
        diagEgrIatBox = egrCard.first
        tvDiagEgrIatTitle = egrCard.second.first
        tvDiagEgrIatValue = egrCard.second.second

        val crankCard = makeDiagSensorCard(SectionTileId.DIAG_CRANK.defaultTitle, "— V")
        diagCrankBox = crankCard.first
        tvDiagCrankTitle = crankCard.second.first
        tvDiagCrankVoltValue = crankCard.second.second

        val elmCard = makeDiagSensorCard(SectionTileId.DIAG_ELM.defaultTitle, "RTT: — ms · OK: 0 / Błędy: 0")
        diagElmBox = elmCard.first
        tvDiagElmTitle = elmCard.second.first
        tvDiagElmQualityValue = elmCard.second.second

        val dtcCard = makeDiagSensorCard(SectionTileId.DIAG_DTC.defaultTitle, lastDtcSummary)
        diagDtcBox = dtcCard.first
        tvDiagDtcTitle = dtcCard.second.first
        tvDiagDtcValue = dtcCard.second.second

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

        dtcSubPanel.addView(diagRailBox)
        dtcSubPanel.addView(diagEgrIatBox)
        dtcSubPanel.addView(diagCrankBox)
        dtcSubPanel.addView(diagElmBox)
        dtcSubPanel.addView(diagDtcBox)
        dtcSubPanel.addView(btnRow)

        allModulesSubPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
        }

        tvModulesScanSummary = TextView(this).apply {
            text = "Moduły (0/${VEHICLE_MODULES.size} aktywne) · Dotknij „Skanuj moduły i DTC”"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * density).toInt() }
        }

        btnScanAllModules = Button(this).apply {
            text = "🔎 Skanuj moduły i DTC"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
            setOnClickListener { scanAllVehicleModulesAndDtc() }
        }

        modulesGridHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        allModulesSubPanel.addView(tvModulesScanSummary)
        allModulesSubPanel.addView(btnScanAllModules)
        allModulesSubPanel.addView(modulesGridHost)

        diagGroupPanel.addView(dtcSubPanel)
        diagGroupPanel.addView(allModulesSubPanel)

        rebuildModulesTilesGrid()
        refreshDiagSubTabs()

        val logView = binding.tvLog
        val parent = logView.parent as? ViewGroup
        if (parent != null) {
            val idx = parent.indexOfChild(logView)
            parent.addView(diagGroupToggleBtn, idx)
            parent.addView(diagGroupPanel, idx + 1)
        }
    }

    private fun refreshDiagSubTabs() {
        if (!::dtcSubPanel.isInitialized || !::allModulesSubPanel.isInitialized) return
        val dark = resolveDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val inactiveBg = Color.parseColor(if (dark) "#1E293B" else "#F1F5F9")
        val inactiveStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val activeCol = Color.parseColor(if (dark) "#7C3AED" else "#6D28D9")

        dtcSubPanel.visibility = if (isAllModulesTabSelected) View.GONE else View.VISIBLE
        allModulesSubPanel.visibility = if (isAllModulesTabSelected) View.VISIBLE else View.GONE

        styleRoundedCard(
            btnTabDtc,
            fillColor = if (!isAllModulesTabSelected) activeCol else inactiveBg,
            strokeColor = if (!isAllModulesTabSelected) activeCol else inactiveStroke,
            radiusDp = 11f
        )
        btnTabDtc.setTextColor(if (!isAllModulesTabSelected) Color.WHITE else primary)

        styleRoundedCard(
            btnTabAllModules,
            fillColor = if (isAllModulesTabSelected) activeCol else inactiveBg,
            strokeColor = if (isAllModulesTabSelected) activeCol else inactiveStroke,
            radiusDp = 11f
        )
        btnTabAllModules.setTextColor(if (isAllModulesTabSelected) Color.WHITE else primary)

        if (::btnScanAllModules.isInitialized) {
            styleRoundedCard(
                btnScanAllModules,
                fillColor = Color.parseColor(if (dark) "#2563EB" else "#1D4ED8"),
                strokeColor = Color.parseColor("#1E40AF"),
                radiusDp = 12f
            )
            btnScanAllModules.setTextColor(Color.WHITE)
        }
    }

    private fun rebuildModulesTilesGrid() {
        if (!::modulesGridHost.isInitialized) return
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val gap = (8 * density).toInt()
        val halfGap = (4 * density).toInt()
        val pad = (11 * density).toInt()

        modulesGridHost.removeAllViews()

        val activeCount = VEHICLE_MODULES.count { moduleScanResults[it.id]?.connected == true }
        val totalDtc = moduleScanResults.values.flatMap { it.dtcCodes }.distinct().size
        if (::tvModulesScanSummary.isInitialized) {
            tvModulesScanSummary.setTextColor(Color.parseColor(if (dark) "#F9FAFB" else "#111827"))
            tvModulesScanSummary.text = if (moduleScanResults.isEmpty()) {
                "Moduły (${VEHICLE_MODULES.size} na liście) · Kliknij „Skanuj moduły i DTC”"
            } else {
                "Moduły podłączone: $activeCount/${VEHICLE_MODULES.size} · Wykryte DTC: $totalDtc"
            }
        }

        VEHICLE_MODULES.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            }

            pair.forEachIndexed { idx, spec ->
                val res = moduleScanResults[spec.id]
                val isOk = res?.connected == true
                val hasScanned = res != null
                val dtcList = res?.dtcCodes.orEmpty()

                val bgCol = when {
                    !hasScanned -> Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
                    isOk -> Color.parseColor(if (dark) "#062B19" else "#DCFCE7")
                    else -> Color.parseColor(if (dark) "#3B1018" else "#FEE2E2")
                }
                val strokeCol = when {
                    !hasScanned -> Color.parseColor(if (dark) "#334155" else "#CBD5E1")
                    isOk -> Color.parseColor(if (dark) "#22C55E" else "#16A34A")
                    else -> Color.parseColor(if (dark) "#F87171" else "#DC2626")
                }
                val badgeCol = when {
                    !hasScanned -> Color.parseColor(if (dark) "#9CA3AF" else "#64748B")
                    isOk -> Color.parseColor(if (dark) "#4ADE80" else "#15803D")
                    else -> Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C")
                }

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad, pad, pad)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (pair.size == 2) {
                            if (idx == 0) rightMargin = halfGap else leftMargin = halfGap
                        }
                    }
                    setOnClickListener {
                        showModuleDetailDialog(spec, res)
                    }
                }
                styleRoundedCard(card, fillColor = bgCol, strokeColor = strokeCol, radiusDp = 12f)

                val statusTv = TextView(this).apply {
                    text = when {
                        !hasScanned -> "● Nie skanowano (${spec.txHeader})"
                        isOk -> "● Podłączony (${spec.txHeader})"
                        else -> "● Brak odpowiedzi (${spec.txHeader})"
                    }
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(badgeCol)
                }

                val nameTv = TextView(this).apply {
                    text = spec.name
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(if (dark) "#F9FAFB" else "#111827"))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * density).toInt() }
                }

                val infoTv = TextView(this).apply {
                    text = when {
                        !hasScanned -> "Dotknij: test / DTC"
                        !isOk -> "Nieobecny lub uśpiony"
                        dtcList.isEmpty() -> "DTC: brak (${res?.rttMs ?: 0} ms)"
                        else -> "DTC (${dtcList.size}): ${dtcList.joinToString(", ")}"
                    }
                    textSize = 11.5f
                    setTextColor(
                        if (hasScanned && dtcList.isNotEmpty()) badgeCol
                        else Color.parseColor(if (dark) "#CBD5E1" else "#475569")
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * density).toInt() }
                }

                card.addView(statusTv)
                card.addView(nameTv)
                card.addView(infoTv)
                row.addView(card)
            }

            modulesGridHost.addView(row)
        }
    }

    private fun showModuleDetailDialog(spec: VehicleModuleSpec, res: ModuleScanResult?) {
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
            text = "${spec.name} (${spec.txHeader} → ${spec.rxHeader})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val statusStr = when {
            res == null -> "Status: jeszcze nie skanowano"
            res.connected -> "Status: PODŁĄCZONY (RTT: ${res.rttMs ?: 0} ms)"
            else -> "Status: BRAK ODPOWIEDZI"
        }
        val dtcList = res?.dtcCodes.orEmpty()
        val dtcStr = if (dtcList.isEmpty()) {
            "Błędy DTC: brak"
        } else {
            "Błędy DTC: ${dtcList.joinToString(", ")}"
        }
        val bodyTv = TextView(this).apply {
            text = "$statusStr\n$dtcStr\n${res?.detailNote ?: "Dotknij „Skanuj moduł”, aby odpytać ten sterownik."}"
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }

        box.addView(titleTv)
        box.addView(bodyTv)

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val scanOneBtn = Button(this).apply {
            text = "🔍 Skanuj moduł"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener {
                dialogRef?.dismiss()
                if (!elmManager.isConnected()) {
                    appendLog("Najpierw połącz się z ELM327.")
                    return@setOnClickListener
                }
                if (isModuleScanRunning) {
                    appendLog("Skanowanie modułów jest już w toku.")
                    return@setOnClickListener
                }
                lifecycleScope.launch {
                    isModuleScanRunning = true
                    isDpfCheckRunning = true
                    val singleRes = try {
                        probeSingleVehicleModule(spec)
                    } finally {
                        resetBroadcastHeadersSafe()
                        isModuleScanRunning = false
                        isDpfCheckRunning = false
                    }
                    moduleScanResults[spec.id] = singleRes
                    rebuildModulesTilesGrid()
                    appendLog("${spec.name}: ${if (singleRes.connected) "OK (DTC: ${singleRes.dtcCodes.size})" else "brak odpowiedzi"}")
                }
            }
        }
        styleRoundedCard(
            scanOneBtn,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        val closeBtn = Button(this).apply {
            text = "Zamknij"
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
            strokeColor = dialogStroke,
            radiusDp = 12f
        )

        btnRow.addView(scanOneBtn)
        btnRow.addView(closeBtn)
        box.addView(btnRow)

        dialogRef = showStyledCardDialog(box)
    }

    private fun scanAllVehicleModulesAndDtc() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        if (isModuleScanRunning) return
        lifecycleScope.launch {
            isModuleScanRunning = true
            isDpfCheckRunning = true
            try {
                appendLog("Skanowanie ${VEHICLE_MODULES.size} modułów i błędów DTC...")
                val allCodes = mutableListOf<String>()
                for (spec in VEHICLE_MODULES) {
                    if (!elmManager.isConnected()) break
                    val res = probeSingleVehicleModule(spec)
                    moduleScanResults[spec.id] = res
                    if (res.connected) {
                        allCodes.addAll(res.dtcCodes)
                    }
                    rebuildModulesTilesGrid()
                    delay(35L)
                }

                val unique = allCodes.distinct()
                if (unique.isNotEmpty()) {
                    lastScannedDtcCodes = (lastScannedDtcCodes + unique).distinct()
                    lastDtcSummary = lastScannedDtcCodes.joinToString(", ")
                }
                updateDiagGroupUi()
                val okCnt = moduleScanResults.values.count { it.connected }
                appendLog("Skan modułów zakończony: $okCnt/${VEHICLE_MODULES.size} aktywnych, DTC: ${unique.size}.")
            } finally {
                resetBroadcastHeadersSafe()
                isModuleScanRunning = false
                isDpfCheckRunning = false
            }
        }
    }

    private suspend fun probeSingleVehicleModule(spec: VehicleModuleSpec): ModuleScanResult {
        elmManager.sendCommand("ATSH ${spec.txHeader}")
        elmManager.sendCommand("ATCRA ${spec.rxHeader}")
        delay(25L)

        var connected = false
        var bestRtt: Long? = null
        val dtcs = mutableListOf<String>()

        val probeRes = sendTimedObdCommand(spec.probeCmd)
        probeRes.onSuccess { raw ->
            bestRtt = lastRttMs
            val cleaned = cleanLine(raw)
            val hasHex = Regex("[0-9A-F]{2}").containsMatchIn(cleaned.uppercase())
            if (hasHex && !cleaned.contains("NO DATA", true) && !cleaned.contains("ERROR", true) && !cleaned.contains("?", true)) {
                connected = true
            }
        }

        if (connected) {
            for (modeCmd in listOf("03", "07")) {
                val dtcRes = sendTimedObdCommand(modeCmd)
                dtcRes.onSuccess { rawDtc ->
                    dtcs.addAll(parseStandardDtcCodes(rawDtc))
                }
            }
        }

        return ModuleScanResult(
            spec = spec,
            connected = connected,
            rttMs = bestRtt,
            dtcCodes = dtcs.distinct(),
            detailNote = if (connected) "Odpowiedź CAN ${spec.rxHeader} prawidłowa." else "Brak odpowiedzi CAN w oknie czasowym."
        )
    }

    private fun updateDiagGroupState(animated: Boolean = true) {
        if (!::diagGroupToggleBtn.isInitialized || !::diagGroupPanel.isInitialized) return
        diagGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.DIAG)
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
        val secondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")
        val subBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val subStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")

        listOf(diagRailBox, diagEgrIatBox, diagCrankBox, diagElmBox, diagDtcBox).forEach {
            styleRoundedCard(it, fillColor = subBg, strokeColor = subStroke, radiusDp = 11f)
        }
        listOf(tvDiagRailTitle, tvDiagEgrIatTitle, tvDiagCrankTitle, tvDiagElmTitle, tvDiagDtcTitle).forEach {
            it.setTextColor(secondary)
        }

        tvDiagRailValue.setTextColor(primary)
        tvDiagEgrIatValue.setTextColor(primary)
        tvDiagCrankVoltValue.setTextColor(primary)
        tvDiagElmQualityValue.setTextColor(primary)
        tvDiagDtcValue.setTextColor(primary)

        val railText = lastRailPressureBar?.let { "$it bar" } ?: "— bar"
        tvDiagRailValue.text = railText

        val egrText = lastEgrPercent?.let { "$it%" } ?: "—%"
        val iatText = lastIatTempC?.let { "$it °C" } ?: "— °C"
        tvDiagEgrIatValue.text = "EGR: $egrText  ·  IAT: $iatText"

        val minVText = minCrankVoltage?.let { "${"%.2f".format(it).replace('.', ',')} V" } ?: "— V"
        tvDiagCrankVoltValue.text = minVText

        val rttText = lastRttMs?.let { "${it} ms" } ?: "— ms"
        tvDiagElmQualityValue.text = "RTT: $rttText  ·  OK: $obdOkCount / Błędy: $obdErrCount"

        tvDiagDtcValue.text = lastDtcSummary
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
        writeFileToDownloadsOrFallback(
            fileName = fileName,
            mimeType = "text/plain",
            content = body,
            successLabel = "błędy DTC"
        )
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
            text = formatSectionHeaderText(SectionGroupId.FUEL_TRIP)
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
            text = formatSectionHeaderText(SectionGroupId.OIL)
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

        oilIntervalBox = LinearLayout(this).apply {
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
            )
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

        oilIntervalBox.addView(mileageHeaderRow)
        oilIntervalBox.addView(tvOilMileageValue)
        oilIntervalBox.addView(oilProgressBar)
        oilIntervalBox.addView(scaleRow)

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

        oilGroupPanel.addView(oilIntervalBox)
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
        val firstChain = chains.firstOrNull() ?: return null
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
            text = formatSectionHeaderText(SectionGroupId.DPF)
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
        dpfGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.DPF)
        if (animated) {
            setPanelVisibilityAnimated(dpfGroupContent, isDpfGroupExpanded)
        } else {
            dpfGroupContent.visibility = if (isDpfGroupExpanded) View.VISIBLE else View.GONE
        }
    }

    private fun updateOilGroupUi(animated: Boolean = false) {
        if (!::oilGroupToggleBtn.isInitialized) return
        val dark = resolveDarkTheme()

        oilGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.OIL)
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
        val fuelTripBody = sectionBodyViews[SectionGroupId.FUEL_TRIP]
        if (fuelTripBody != null) {
            if (animated) {
                setPanelVisibilityAnimated(fuelTripBody, isFuelTripGroupExpanded)
            } else {
                fuelTripBody.visibility = if (isFuelTripGroupExpanded) View.VISIBLE else View.GONE
            }
        } else {
            val vis = if (isFuelTripGroupExpanded) View.VISIBLE else View.GONE
            listOf(
                binding.cardInstantFuel,
                binding.cardTripCurrent,
                binding.cardLastTrip,
                binding.cardTripHistory
            ).forEach { card ->
                if (animated) setPanelVisibilityAnimated(card, isFuelTripGroupExpanded) else card.visibility = vis
            }
        }

        if (::fuelTripGroupToggleBtn.isInitialized) {
            fuelTripGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.FUEL_TRIP)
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

        writeFileToDownloadsOrFallback(
            fileName = fileName,
            mimeType = "text/plain",
            content = content,
            successLabel = "trasę"
        )
    }

    private fun startReconnectWatchdog() {
        reconnectWatchdogJob?.cancel()
        reconnectWatchdogJob = lifecycleScope.launch {
            while (isActive) {
                delay(4_000L)
                val actuallyConnected = runCatching { elmManager.isConnected() }.getOrDefault(false)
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

        runCatching {
            manager.createNotificationChannel(liveChannel)
            manager.createNotificationChannel(tripChannel)
            manager.createNotificationChannel(dpfChannel)
        }
    }

    private fun requestNotificationsPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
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

        val connected = isConnectedNow || runCatching { elmManager.isConnected() }.getOrDefault(false)
        val devName = selectedDevice?.let { safeDeviceName(it) ?: it.address } ?: lastSavedDeviceName ?: "ELM327"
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

        runCatching {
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
    }

    private fun updateHomeWidgets() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        val connected = isConnectedNow || runCatching { elmManager.isConnected() }.getOrDefault(false)
        runCatching {
            InsigniaDiagWidgetProvider.pushAllWidgets(
                context = this,
                appWidgetManager = manager,
                connected = connected,
                sootPercent = lastSootPercent,
                coolantC = lastCoolantC?.toDouble(),
                oilTempC = lastOilTempC?.toDouble(),
                rpm = lastRpm,
                speedKmh = lastSpeed?.toDouble(),
                tripKm = tripDistanceKm,
                tripAvgL100 = if (tripDistanceKm >= 0.1) (tripFuelLiters * 100.0) / tripDistanceKm else null,
                fuelPerHour = lastMafGs?.let { maf ->
                    if ((lastRpm ?: 0.0) >= 400.0) (((maf / 16.5) * 3600.0) / 835.0) * dieselMafFuelFactor else 0.0
                }
            )
        }
    }

    private fun formatTripDuration(durationSec: Long): String {
        val safeSec = durationSec.coerceAtLeast(0L)
        val hours = safeSec / 3600L
        val mins = (safeSec / 60L) % 60L
        val secs = safeSec % 60L
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, mins, secs)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendTripCompletedNotification(trip: SavedTrip) {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val distText = "%.1f km".format(trip.distanceKm).replace('.', ',')
        val timeText = formatTripDuration(trip.durationSec)
        val fuelText = "%.2f l".format(trip.fuelLiters).replace('.', ',')
        val avgText = "%.1f l/100".format(trip.avgL100).replace('.', ',')

        val body = "Dystans: $distText · Czas: $timeText · Paliwo: $fuelText ($avgText)"

        runCatching {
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
    }

    @SuppressLint("MissingPermission")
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

        runCatching {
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
    }

    @SuppressLint("MissingPermission")
    private fun sendDpfRegenFinishedNotification(sootPercent: Int?) {
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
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
    }

    private fun cancelDpfNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(NOTIF_ID_DPF_REGEN) }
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
        synchronized(toneLock) {
            runCatching { toneGenerator?.release() }
            toneGenerator = null
            if (!soundsEnabled || soundVolumePercent <= 0) return
            runCatching {
                val vol = soundVolumePercent.coerceIn(1, 100)
                toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
            }
        }
    }

    private fun loadSoundSettings() {
        soundsEnabled = prefs.getBoolean("sounds_enabled", true)
        soundVolumePercent = prefs.getInt("sound_volume_percent", 85).coerceIn(0, 100)
    }

    private fun saveSoundSettings() {
        prefs.edit()
            .putBoolean("sounds_enabled", soundsEnabled)
            .putInt("sound_volume_percent", soundVolumePercent.coerceIn(0, 100))
            .apply()
    }

    private fun updateSoundUi() {
        val active = soundsEnabled && soundVolumePercent > 0
        binding.tvSoundStatus.text = if (active) {
            "Dźwięki: włączone (${soundVolumePercent}%)"
        } else {
            "Dźwięki: wyciszone (0%)"
        }
        binding.tvSoundVolumeValue.text = "${soundVolumePercent}%"
        isUpdatingVolumeUi = true
        binding.seekBarSoundVolume.progress = soundVolumePercent.coerceIn(0, 100)
        isUpdatingVolumeUi = false
    }

    private fun playSound(event: SoundEvent) {
        if (!soundsEnabled || soundVolumePercent <= 0) return
        lifecycleScope.launch {
            synchronized(toneLock) {
                if (toneGenerator == null && soundsEnabled && soundVolumePercent > 0) {
                    rebuildToneGenerator()
                }
                val tg = toneGenerator ?: return@launch
                runCatching {
                    when (event) {
                        SoundEvent.BT_CONNECTED -> {
                            tg.startTone(ToneGenerator.TONE_PROP_ACK, 160)
                        }
                        SoundEvent.BT_DISCONNECTED -> {
                            tg.startTone(ToneGenerator.TONE_PROP_NACK, 200)
                        }
                        SoundEvent.DPF_REGEN_START -> {
                            tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 260)
                        }
                        SoundEvent.HIGH_THRESHOLD -> {
                            tg.startTone(ToneGenerator.TONE_CDMA_ALERT_INCALL_LITE, 320)
                        }
                        SoundEvent.TRIP_SAVED -> {
                            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                        }
                    }
                }
            }
        }
    }

    private fun runSplashLoadingAnimation() {
        val targets = listOf<View>(
            binding.cardRpm,
            binding.cardSpeed,
            binding.cardCoolant,
            binding.cardBoost,
            binding.cardVoltage,
            binding.cardOilTemp
        )
        targets.forEachIndexed { idx, view ->
            view.alpha = 0.25f
            view.translationY = 18f
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(idx * 45L)
                .setDuration(320L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun loadThemeMode() {
        val raw = prefs.getString("theme_mode", ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name
        themeMode = runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.AUTO)
    }

    private fun saveThemeMode() {
        prefs.edit().putString("theme_mode", themeMode.name).apply()
    }

    private fun isNightByTime(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 19 || hour < 6
    }

    private fun resolveDarkTheme(): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> isNightByTime()
        }
    }

    private fun startThemeWatcher() {
        themeWatcherJob?.cancel()
        themeWatcherJob = lifecycleScope.launch {
            while (isActive) {
                delay(60_000L)
                if (themeMode == ThemeMode.AUTO) {
                    applyThemeNow()
                }
            }
        }
    }

    private fun styleRoundedCard(
        view: View,
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float = 16f
    ) {
        val density = resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fillColor)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), strokeColor)
        }
        view.background = shape
    }

    private fun applyThemeNow() {
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val modeLabel = when (themeMode) {
            ThemeMode.AUTO -> if (dark) "Auto (Noc)" else "Auto (Dzień)"
            ThemeMode.DARK -> "Ciemny"
            ThemeMode.LIGHT -> "Jasny"
        }
        binding.btnCycleTheme.text = "🌓 $modeLabel"

        val bgScreen = Color.parseColor(if (dark) "#0B0F17" else "#F4F6F9")
        val bgCard = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val bgSubCard = Color.parseColor(if (dark) "#1A2336" else "#F9FAFB")
        val bgSettingsPanel = Color.parseColor(if (dark) "#111726" else "#F8FAFC")
        val strokeNeutral = Color.parseColor(if (dark) "#263248" else "#E5E7EB")
        val strokeAccent = Color.parseColor(if (dark) "#334155" else "#CBD5E1")

        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
        val textLog = Color.parseColor(if (dark) "#D1D5DB" else "#374151")

        binding.root.setBackgroundColor(bgScreen)
        if (::backdropView.isInitialized) {
            backdropView.setDarkTheme(dark)
        }
        if (::tvCornerClock.isInitialized) {
            tvCornerClock.setTextColor(textPrimary)
            styleRoundedCard(tvCornerClock, fillColor = bgSubCard, strokeColor = strokeAccent, radiusDp = 10f)
        }

        binding.tvAppTitle.setTextColor(textPrimary)
        binding.tvConnectionStatus.setTextColor(textSecondary)
        binding.tvSelectedDevice.setTextColor(textPrimary)
        binding.tvLastDeviceHint.setTextColor(textSecondary)
        binding.tvDpfSectionHeader.setTextColor(textPrimary)
        binding.tvLog.setTextColor(textLog)

        styleRoundedCard(binding.layoutSettingsPanel, fillColor = bgSettingsPanel, strokeColor = strokeAccent, radiusDp = 16f)
        styleRoundedCard(binding.layoutBtOptions, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)
        styleRoundedCard(binding.layoutThemeOptions, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)
        styleRoundedCard(binding.layoutSoundOptions, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)

        val tabHeaderBg = Color.parseColor(if (dark) "#1A2336" else "#FFFFFF")
        listOf(binding.btnToggleBtTab, binding.btnToggleThemeTab, binding.btnToggleSoundTab).forEach { tabBtn ->
            styleRoundedCard(tabBtn, fillColor = tabHeaderBg, strokeColor = strokeNeutral, radiusDp = 12f)
        }
        binding.tvBtTabTitle.setTextColor(textPrimary)
        binding.tvBtTabArrow.setTextColor(textSecondary)
        binding.tvThemeTabTitle.setTextColor(textPrimary)
        binding.tvThemeTabArrow.setTextColor(textSecondary)
        binding.tvSoundTabTitle.setTextColor(textPrimary)
        binding.tvSoundTabArrow.setTextColor(textSecondary)

        binding.tvSoundStatus.setTextColor(textPrimary)
        binding.tvSoundVolumeLabel.setTextColor(textSecondary)
        binding.tvSoundVolumeValue.setTextColor(textPrimary)

        val soundAccent = Color.parseColor(if (dark) "#38BDF8" else "#0284C7")
        styleModernSeekBar(binding.seekBarSoundVolume, accentColor = soundAccent, dark = dark)

        val muteBg = Color.parseColor(if (dark) "#3B1D24" else "#FEE2E2")
        val muteStroke = Color.parseColor(if (dark) "#991B1B" else "#FCA5A5")
        val muteText = Color.parseColor(if (dark) "#FCA5A5" else "#991B1B")
        styleRoundedCard(binding.btnSoundMute, fillColor = muteBg, strokeColor = muteStroke, radiusDp = 10f)
        binding.btnSoundMute.backgroundTintList = null
        binding.btnSoundMute.setTextColor(muteText)

        val unmuteBg = Color.parseColor(if (dark) "#143326" else "#DCFCE7")
        val unmuteStroke = Color.parseColor(if (dark) "#166534" else "#86EFAC")
        val unmuteText = Color.parseColor(if (dark) "#86EFAC" else "#166534")
        styleRoundedCard(binding.btnSoundUnmute, fillColor = unmuteBg, strokeColor = unmuteStroke, radiusDp = 10f)
        binding.btnSoundUnmute.backgroundTintList = null
        binding.btnSoundUnmute.setTextColor(unmuteText)

        val themeBtnBg = Color.parseColor(if (dark) "#1E293B" else "#FFFFFF")
        val themeBtnStroke = Color.parseColor(if (dark) "#475569" else "#CBD5E1")
        listOf(binding.btnThemeLight, binding.btnThemeDark, binding.btnThemeAuto).forEach { tBtn ->
            styleRoundedCard(tBtn, fillColor = themeBtnBg, strokeColor = themeBtnStroke, radiusDp = 10f)
            tBtn.backgroundTintList = null
            tBtn.setTextColor(textPrimary)
        }

        val quickBtnBg = Color.parseColor(if (dark) "#1E3A5F" else "#EFF6FF")
        val quickBtnStroke = Color.parseColor(if (dark) "#2563EB" else "#93C5FD")
        val quickBtnText = Color.parseColor(if (dark) "#93C5FD" else "#1D4ED8")
        styleRoundedCard(binding.btnQuickLastDevice, fillColor = quickBtnBg, strokeColor = quickBtnStroke, radiusDp = 12f)
        binding.btnQuickLastDevice.backgroundTintList = null
        binding.btnQuickLastDevice.setTextColor(quickBtnText)

        val settingsBtnBg = Color.parseColor(if (dark) "#1E293B" else "#E2E8F0")
        styleRoundedCard(binding.btnToggleSettings, fillColor = settingsBtnBg, strokeColor = strokeAccent, radiusDp = 12f)
        binding.btnToggleSettings.backgroundTintList = null
        binding.btnToggleSettings.setTextColor(textPrimary)

        val cycleBtnBg = Color.parseColor(if (dark) "#1E293B" else "#E2E8F0")
        styleRoundedCard(binding.btnCycleTheme, fillColor = cycleBtnBg, strokeColor = strokeAccent, radiusDp = 12f)
        binding.btnCycleTheme.backgroundTintList = null
        binding.btnCycleTheme.setTextColor(textPrimary)

        val connectBtnBg = Color.parseColor(if (dark) "#1D4ED8" else "#2563EB")
        styleRoundedCard(binding.btnConnect, fillColor = connectBtnBg, strokeColor = connectBtnBg, radiusDp = 12f)
        binding.btnConnect.backgroundTintList = null
        binding.btnConnect.setTextColor(Color.WHITE)

        val disconnectBtnBg = Color.parseColor(if (dark) "#273043" else "#E5E7EB")
        styleRoundedCard(binding.btnDisconnect, fillColor = disconnectBtnBg, strokeColor = strokeAccent, radiusDp = 12f)
        binding.btnDisconnect.backgroundTintList = null
        binding.btnDisconnect.setTextColor(textPrimary)

        val mainCards = listOf<View>(
            binding.cardRpm,
            binding.cardSpeed,
            binding.cardCoolant,
            binding.cardBoost,
            binding.cardVoltage,
            binding.cardOilTemp
        )
        mainCards.forEach { card ->
            styleRoundedCard(card, fillColor = bgCard, strokeColor = strokeNeutral)
        }
        if (::cardMainFuelTank.isInitialized) {
            styleRoundedCard(cardMainFuelTank, fillColor = bgCard, strokeColor = strokeNeutral)
            tvMainFuelTankTitle.setTextColor(textSecondary)
            tvMainFuelTankValue.setTextColor(textPrimary)
            tvMainFuelTankHint.setTextColor(textSecondary)
        }
        if (::cardMainIat.isInitialized) {
            styleRoundedCard(cardMainIat, fillColor = bgCard, strokeColor = strokeNeutral)
            tvMainIatTitle.setTextColor(textSecondary)
            tvMainIatValue.setTextColor(textPrimary)
            tvMainIatHint.setTextColor(textSecondary)
        }
        if (::cardMainRail.isInitialized) {
            styleRoundedCard(cardMainRail, fillColor = bgCard, strokeColor = strokeNeutral)
            tvMainRailTitle.setTextColor(textSecondary)
            tvMainRailValue.setTextColor(textPrimary)
            tvMainRailHint.setTextColor(textSecondary)
        }
        if (::cardMainEgr.isInitialized) {
            styleRoundedCard(cardMainEgr, fillColor = bgCard, strokeColor = strokeNeutral)
            tvMainEgrTitle.setTextColor(textSecondary)
            tvMainEgrValue.setTextColor(textPrimary)
            tvMainEgrHint.setTextColor(textSecondary)
        }
        if (::cardMainMaf.isInitialized) {
            styleRoundedCard(cardMainMaf, fillColor = bgCard, strokeColor = strokeNeutral)
            tvMainMafTitle.setTextColor(textSecondary)
            tvMainMafValue.setTextColor(textPrimary)
            tvMainMafHint.setTextColor(textSecondary)
        }

        binding.tvRpmLabel.setTextColor(textSecondary)
        binding.tvRpmValue.setTextColor(textPrimary)
        binding.tvRpmSub.setTextColor(textSecondary)

        binding.tvSpeedLabel.setTextColor(textSecondary)
        binding.tvSpeedValue.setTextColor(textPrimary)
        binding.tvSpeedUnit.setTextColor(textSecondary)

        binding.tvCoolantTitle.setTextColor(textSecondary)
        binding.tvCoolantValue.setTextColor(textPrimary)
        binding.tvCoolantHint.setTextColor(textSecondary)

        binding.tvBoostTitle.setTextColor(textSecondary)
        binding.tvBoostValue.setTextColor(textPrimary)
        binding.tvMapInfo.setTextColor(textSecondary)

        binding.tvVoltageTitle.setTextColor(textSecondary)
        binding.tvVoltageValue.setTextColor(textPrimary)
        binding.tvVoltageHint.setTextColor(textSecondary)

        binding.tvOilTempTitle.setTextColor(textSecondary)
        binding.tvOilTempValue.setTextColor(textPrimary)
        binding.tvOilTempHint.setTextColor(textSecondary)

        val rpmActiveHex = if (dark) "#60A5FA" else "#111827"
        val speedActiveHex = if (dark) "#38BDF8" else "#2563EB"
        val gaugeTrackHex = if (dark) "#263248" else "#E5E7EB"
        val gaugeTextHex = if (dark) "#F9FAFB" else "#111827"

        setGaugeThemeSafe(
            gauge = binding.gaugeRpm,
            dark = dark,
            trackHex = gaugeTrackHex,
            activeHex = rpmActiveHex,
            textHex = gaugeTextHex
        )
        setGaugeThemeSafe(
            gauge = binding.gaugeSpeed,
            dark = dark,
            trackHex = gaugeTrackHex,
            activeHex = speedActiveHex,
            textHex = gaugeTextHex
        )

        if (::fuelTripGroupToggleBtn.isInitialized) {
            val fuelFill = Color.parseColor(if (dark) "#1A251E" else "#ECFDF5")
            val fuelStroke = Color.parseColor(if (dark) "#15803D" else "#86EFAC")
            fuelTripGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.FUEL_TRIP)
            styleRoundedCard(fuelTripGroupToggleBtn, fillColor = fuelFill, strokeColor = fuelStroke, radiusDp = 14f)
            fuelTripGroupToggleBtn.backgroundTintList = null
            fuelTripGroupToggleBtn.setTextColor(textPrimary)
        }

        listOf(
            binding.cardInstantFuel,
            binding.cardTripCurrent,
            binding.cardLastTrip,
            binding.cardTripHistory
        ).forEach { card ->
            styleRoundedCard(card, fillColor = bgCard, strokeColor = strokeNeutral)
        }
        styleRoundedCard(binding.layoutTripHistoryContainer, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)

        binding.tvInstantFuelTitle.setTextColor(textSecondary)
        binding.tvInstantFuel100.setTextColor(Color.parseColor(if (dark) "#34D399" else "#059669"))
        binding.tvInstantFuelUnit.setTextColor(textSecondary)
        binding.tvFuelPerHour.setTextColor(textPrimary)
        binding.tvMafInfo.setTextColor(textSecondary)

        binding.tvTripCurrentTitle.setTextColor(textSecondary)
        binding.tvTripElapsedTime.setTextColor(textSecondary)
        binding.tvTripAvgFuel.setTextColor(Color.parseColor(if (dark) "#60A5FA" else "#2563EB"))
        binding.tvTripAvgUnit.setTextColor(textSecondary)
        binding.tvTripDistance.setTextColor(textPrimary)
        binding.tvTripFuelUsed.setTextColor(textPrimary)

        val saveTripBg = Color.parseColor(if (dark) "#1E3A5F" else "#DBEAFE")
        val saveTripStroke = Color.parseColor(if (dark) "#3B82F6" else "#93C5FD")
        val saveTripText = Color.parseColor(if (dark) "#93C5FD" else "#1E40AF")
        styleRoundedCard(binding.btnSaveTrip, fillColor = saveTripBg, strokeColor = saveTripStroke, radiusDp = 10f)
        binding.btnSaveTrip.backgroundTintList = null
        binding.btnSaveTrip.setTextColor(saveTripText)

        val resetTripBg = Color.parseColor(if (dark) "#273043" else "#E5E7EB")
        styleRoundedCard(binding.btnResetTrip, fillColor = resetTripBg, strokeColor = strokeAccent, radiusDp = 10f)
        binding.btnResetTrip.backgroundTintList = null
        binding.btnResetTrip.setTextColor(textPrimary)

        binding.tvLastTripTitle.setTextColor(textSecondary)
        binding.tvLastTripMeta.setTextColor(textSecondary)
        binding.tvLastTripDistance.setTextColor(textPrimary)
        binding.tvLastTripUnit.setTextColor(textSecondary)
        binding.tvLastTripAvg.setTextColor(textPrimary)
        binding.tvLastTripFuel.setTextColor(textPrimary)
        binding.tvLastTripHint.setTextColor(textSecondary)

        binding.tvTripHistoryTitle.setTextColor(textPrimary)
        binding.tvTripHistoryToggleLabel.setTextColor(textSecondary)
        val clearHistBg = Color.parseColor(if (dark) "#3B1D24" else "#FEE2E2")
        val clearHistStroke = Color.parseColor(if (dark) "#991B1B" else "#FCA5A5")
        val clearHistText = Color.parseColor(if (dark) "#FCA5A5" else "#991B1B")
        styleRoundedCard(binding.btnClearTripHistory, fillColor = clearHistBg, strokeColor = clearHistStroke, radiusDp = 10f)
        binding.btnClearTripHistory.backgroundTintList = null
        binding.btnClearTripHistory.setTextColor(clearHistText)

        if (::oilGroupToggleBtn.isInitialized) {
            val oilFill = Color.parseColor(if (dark) "#2A2115" else "#FFFBEB")
            val oilStroke = Color.parseColor(if (dark) "#B45309" else "#FCD34D")
            oilGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.OIL)
            styleRoundedCard(oilGroupToggleBtn, fillColor = oilFill, strokeColor = oilStroke, radiusDp = 14f)
            oilGroupToggleBtn.backgroundTintList = null
            oilGroupToggleBtn.setTextColor(textPrimary)

            styleRoundedCard(oilGroupPanel, fillColor = bgCard, strokeColor = strokeNeutral)
            styleRoundedCard(oilIntervalBox, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)
            styleRoundedCard(oilTempBox, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 12f)
            tvOilMileageTitle.setTextColor(textSecondary)
            tvOilScaleMin.setTextColor(textSecondary)
            tvOilScaleMax.setTextColor(textSecondary)
            tvOilTempCardTitle.setTextColor(textSecondary)
            tvOilTempCardHint.setTextColor(textSecondary)
            setDpfBarThemeSafe(
                barView = oilProgressBar,
                dark = dark,
                trackHex = gaugeTrackHex,
                textHex = gaugeTextHex
            )
        }

        if (::dpfGroupToggleBtn.isInitialized) {
            val dpfFill = Color.parseColor(if (dark) "#152238" else "#EFF6FF")
            val dpfStroke = Color.parseColor(if (dark) "#1D4ED8" else "#93C5FD")
            dpfGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.DPF)
            styleRoundedCard(dpfGroupToggleBtn, fillColor = dpfFill, strokeColor = dpfStroke, radiusDp = 14f)
            dpfGroupToggleBtn.backgroundTintList = null
            dpfGroupToggleBtn.setTextColor(textPrimary)
        }

        listOf(
            binding.cardDpfSoot,
            binding.cardDpfRegen,
            binding.cardDpfDistance,
            binding.cardDpfTemp,
            binding.cardDpfDiff
        ).forEach { card ->
            styleRoundedCard(card, fillColor = bgCard, strokeColor = strokeNeutral)
        }
        bindTextByNames("tvDpfSootTitle")?.setTextColor(textSecondary)
        bindTextByNames("tvRegenTitle")?.setTextColor(textSecondary)
        bindTextByNames("tvDpfDistTitle")?.setTextColor(textSecondary)
        bindTextByNames("tvDpfDistValue")?.setTextColor(textPrimary)
        bindTextByNames("tvDpfDistHint")?.setTextColor(textSecondary)
        binding.tvDpfTempTitle.setTextColor(textSecondary)
        binding.tvDpfTempValue.setTextColor(textPrimary)
        binding.tvDpfTempHint.setTextColor(textSecondary)
        binding.tvDpfDiffTitle.setTextColor(textSecondary)
        binding.tvDpfDiffValue.setTextColor(textPrimary)
        binding.tvDpfDiffHint.setTextColor(textSecondary)

        setDpfBarThemeSafe(
            barView = bindViewByNames("dpfBarView"),
            dark = dark,
            trackHex = gaugeTrackHex,
            textHex = gaugeTextHex
        )

        if (::diagGroupToggleBtn.isInitialized) {
            val diagFill = Color.parseColor(if (dark) "#241936" else "#F5F3FF")
            val diagStroke = Color.parseColor(if (dark) "#6D28D9" else "#C4B5FD")
            diagGroupToggleBtn.text = formatSectionHeaderText(SectionGroupId.DIAG)
            styleRoundedCard(diagGroupToggleBtn, fillColor = diagFill, strokeColor = diagStroke, radiusDp = 14f)
            diagGroupToggleBtn.backgroundTintList = null
            diagGroupToggleBtn.setTextColor(textPrimary)

            styleRoundedCard(diagGroupPanel, fillColor = bgCard, strokeColor = strokeNeutral)
            listOf(diagRailBox, diagEgrIatBox, diagCrankBox, diagElmBox, diagDtcBox).forEach { box ->
                styleRoundedCard(box, fillColor = bgSubCard, strokeColor = strokeNeutral, radiusDp = 11f)
            }
            listOf(tvDiagRailTitle, tvDiagEgrIatTitle, tvDiagCrankTitle, tvDiagElmTitle, tvDiagDtcTitle).forEach {
                it.setTextColor(textSecondary)
            }
            listOf(tvDiagRailValue, tvDiagEgrIatValue, tvDiagCrankVoltValue, tvDiagElmQualityValue, tvDiagDtcValue).forEach {
                it.setTextColor(textPrimary)
            }
            styleRoundedCard(btnScanDtc, fillColor = connectBtnBg, strokeColor = connectBtnBg, radiusDp = 10f)
            btnScanDtc.backgroundTintList = null
            btnScanDtc.setTextColor(Color.WHITE)

            styleRoundedCard(btnClearDtc, fillColor = clearHistBg, strokeColor = clearHistStroke, radiusDp = 10f)
            btnClearDtc.backgroundTintList = null
            btnClearDtc.setTextColor(clearHistText)
        }

        if (::tvFuelFactorLabel.isInitialized) {
            tvFuelFactorLabel.setTextColor(textPrimary)
            styleModernSeekBar(seekBarFuelFactor, accentColor = Color.parseColor("#10B981"), dark = dark)
            styleRoundedCard(btnExportCsv, fillColor = quickBtnBg, strokeColor = quickBtnStroke, radiusDp = 10f)
            btnExportCsv.backgroundTintList = null
            btnExportCsv.setTextColor(quickBtnText)
            tvThresholdsSummary.setTextColor(textSecondary)
            styleRoundedCard(btnEditThresholds, fillColor = muteBg, strokeColor = muteStroke, radiusDp = 10f)
            btnEditThresholds.backgroundTintList = null
            btnEditThresholds.setTextColor(muteText)
        }

        applyCustomLabelsToSectionTiles()
        updateSoundUi()
        updateTripUi()
        renderTripHistory()
        updateOilGroupUi(animated = false)
        updateDiagGroupUi()
        refreshDiagSubTabs()
        rebuildModulesTilesGrid()
        updateLiveChartsUi(animated = false)
        updateBottomLogUi(animated = false)
        updateInterfaceHealthUi()
        updateConnectionUi()
        updateMainExtraCardsUi()
        refreshThermalIndicatorsUi()
        updateDpfStatsUi()
        val currentSoot = lastSootPercent
        if (currentSoot != null) {
            updateDpfUi(
                sootPercent = currentSoot,
                statusByte = if (wasRegenActive) 1 else 0,
                regenDistanceKm = lastRegenDistanceKm,
                egtTempC = null
            )
        } else {
            val sootCol = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
            setDpfSootPercentSafe("—%", sootCol)
            setRegenStatusSafe("Nieaktywna", sootCol)
        }

        val logBg = Color.parseColor(if (dark) "#101726" else "#F3F4F6")
        val logShape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(logBg)
            setStroke((1 * density).toInt().coerceAtLeast(1), strokeNeutral)
        }
        binding.tvLog.background = logShape
    }

    private fun loadSavedDevice() {
        lastSavedDeviceAddress = prefs.getString("last_bt_address", null)
        lastSavedDeviceName = prefs.getString("last_bt_name", null)
        if (!lastSavedDeviceAddress.isNullOrBlank()) {
            val labelName = lastSavedDeviceName?.takeIf { it.isNotBlank() } ?: "ELM327"
            binding.tvSelectedDevice.text = "Urządzenie: $labelName ($lastSavedDeviceAddress)"
            binding.tvLastDeviceHint.text = "Ostatnie: $labelName · ${lastSavedDeviceAddress}"
            binding.btnQuickLastDevice.visibility = View.VISIBLE
            binding.btnQuickLastDevice.text = "⚡ Szybkie połączenie: $labelName"
        } else {
            binding.tvLastDeviceHint.text = "Brak zapisanego urządzenia"
            binding.btnQuickLastDevice.visibility = View.GONE
        }
    }

    private fun saveLastDevice(device: BluetoothDevice) {
        val addr = device.address ?: return
        val name = safeDeviceName(device) ?: "ELM327"
        lastSavedDeviceAddress = addr
        lastSavedDeviceName = name
        prefs.edit()
            .putString("last_bt_address", addr)
            .putString("last_bt_name", name)
            .apply()
        binding.tvLastDeviceHint.text = "Ostatnie: $name · $addr"
        binding.btnQuickLastDevice.visibility = View.VISIBLE
        binding.btnQuickLastDevice.text = "⚡ Szybkie połączenie: $name"
    }

    @SuppressLint("MissingPermission")
    private fun connectToLastSavedDevice() {
        if (!hasBluetoothPermissions()) {
            requestBluetoothPermissions()
            return
        }
        val addr = lastSavedDeviceAddress
        if (addr.isNullOrBlank()) {
            appendLog("Brak zapisanego urządzenia do szybkiego połączenia.")
            return
        }
        val adapter = elmManager.adapter ?: getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            appendLog("Brak adaptera Bluetooth na urządzeniu.")
            return
        }
        val bondedMatch = runCatching {
            adapter.bondedDevices?.firstOrNull { it.address.equals(addr, ignoreCase = true) }
        }.getOrNull()
        val remoteDevice = bondedMatch ?: runCatching { adapter.getRemoteDevice(addr) }.getOrNull()
        if (remoteDevice == null) {
            appendLog("Nie udało się znaleźć urządzenia $addr.")
            return
        }
        selectedDevice = remoteDevice
        val name = safeDeviceName(remoteDevice) ?: lastSavedDeviceName ?: "ELM327"
        binding.tvSelectedDevice.text = "Urządzenie: $name ($addr)"
        connectToDevice(remoteDevice)
    }

    private fun ensurePermissionsAndPickDevice() {
        if (hasBluetoothPermissions()) {
            showBluetoothDevicePicker()
        } else {
            requestBluetoothPermissions()
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connectOk = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            val scanOk = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
            return connectOk && scanOk
        }
        return true
    }

    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        } else {
            showBluetoothDevicePicker()
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val adapter = elmManager.adapter ?: getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            appendLog("Brak adaptera Bluetooth.")
            return
        }
        if (!adapter.isEnabled) {
            appendLog("Włącz Bluetooth w telefonie.")
            return
        }

        val bonded = adapter.bondedDevices?.toList().orEmpty()
        if (bonded.isEmpty()) {
            appendLog("Brak sparowanych urządzeń Bluetooth. Sparuj ELM327 w ustawieniach Androida.")
            return
        }

        val labels = bonded.map { dev ->
            val name = safeDeviceName(dev) ?: "Nieznane urządzenie"
            "$name (${dev.address})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Wybierz ELM327")
            .setItems(labels) { _, which ->
                val dev = bonded[which]
                selectedDevice = dev
                saveLastDevice(dev)
                val name = safeDeviceName(dev) ?: "ELM327"
                binding.tvSelectedDevice.text = "Urządzenie: $name (${dev.address})"
                connectToDevice(dev)
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String? {
        return try {
            device.name
        } catch (_: SecurityException) {
            null
        }
    }

    private fun connectToDevice(device: BluetoothDevice) {
        stopAutoRefresh()
        lifecycleScope.launch {
            val devName = safeDeviceName(device) ?: device.address
            appendLog("Łączenie z $devName...")
            binding.tvConnectionStatus.text = "Status: łączenie..."

            val connectResult = elmManager.connect(device)
            if (connectResult.isFailure) {
                isConnectedNow = false
                updateConnectionUi()
                updateLiveConnectionNotification()
                updateHomeWidgets()
                playSound(SoundEvent.BT_DISCONNECTED)
                appendLog("Błąd połączenia: ${connectResult.exceptionOrNull()?.message}")
                return@launch
            }

            appendLog("Połączono z $devName. Inicjalizacja ELM327...")
            val initResult = initializeElmSafe()
            if (initResult.isFailure) {
                isConnectedNow = false
                updateConnectionUi()
                updateLiveConnectionNotification()
                updateHomeWidgets()
                playSound(SoundEvent.BT_DISCONNECTED)
                appendLog("Błąd inicjalizacji ELM327: ${initResult.exceptionOrNull()?.message}")
                return@launch
            }

            isConnectedNow = true
            saveLastDevice(device)
            updateConnectionUi()
            updateLiveConnectionNotification()
            updateHomeWidgets()
            playSound(SoundEvent.BT_CONNECTED)
            appendLog("ELM327 gotowy. Start automatycznego odczytu (co 1,2 s).")
            startAutoRefresh()
        }
    }

    private fun startAutoRefresh() {
        stopAutoRefresh()
        autoRefreshJob = lifecycleScope.launch {
            var tick = 0
            while (isActive) {
                if (elmManager.isConnected() && !isDpfCheckRunning && !isModuleScanRunning) {
                    tick++
                    pollLiveTelemetryTick(tick)
                }
                delay(1_200L)
            }
        }
    }

    private fun stopAutoRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private suspend fun sendTimedObdCommand(cmd: String): Result<String> {
        val t0 = SystemClock.elapsedRealtime()
        val res = elmManager.sendCommand(cmd)
        val dt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        if (res.isSuccess) {
            val txt = res.getOrDefault("")
            val upper = txt.uppercase()
            val isError = upper.contains("NO DATA") ||
                upper.contains("ERROR") ||
                upper.contains("UNABLE TO CONNECT") ||
                upper.contains("BUS INIT") ||
                upper.contains("?")
            if (isError) {
                obdErrCount++
            } else {
                lastRttMs = dt
                obdOkCount++
                recordInterfaceHealthSample()
            }
        } else {
            obdErrCount++
        }
        return res
    }

    private suspend fun pollLiveTelemetryTick(tick: Int) {
        sendTimedObdCommand("010C").onSuccess { raw ->
            val rpm = parseRpm(raw)
            if (rpm != null) {
                lastRpm = rpm
                updateRpmUi(rpm)
                val nowElapsed = SystemClock.elapsedRealtime()
                if (rpm >= 400.0) {
                    if (!isEngineRunning) {
                        isEngineRunning = true
                        tripStartElapsedMs = nowElapsed
                        lastSampleElapsedMs = nowElapsed
                        appendLog("Wykryto uruchomienie silnika — start licznika trasy.")
                    }
                } else if (isEngineRunning && rpm < 150.0) {
                    finalizeCurrentTripIfNeeded("zgaszenie silnika")
                }
            }
        }

        sendTimedObdCommand("010D").onSuccess { raw ->
            val speed = parseSpeed(raw)
            if (speed != null) {
                lastSpeed = speed
                updateSpeedUi(speed)
                pushChartSample(ChartMetric.SPEED, speed.toFloat())
            }
        }

        sendTimedObdCommand("0110").onSuccess { raw ->
            val maf = parseMafGramsPerSec(raw)
            if (maf != null) {
                lastMafGs = maf
                pushChartSample(ChartMetric.MAF, maf.toFloat())
                updateFuelAndTripFromSample(maf = maf, speedKmh = lastSpeed ?: 0, rpm = lastRpm ?: 0.0)
            }
        }

        if (tick % 2 == 1) {
            sendTimedObdCommand("0105").onSuccess { raw ->
                val coolant = parseCoolantTempC(raw)
                if (coolant != null) {
                    lastCoolantC = coolant
                    updateCoolantUi(coolant)
                }
            }

            sendTimedObdCommand("010B").onSuccess { raw ->
                val mapKpa = parseMapKpa(raw)
                if (mapKpa != null) {
                    if (lastBaroKpa == null && (lastRpm ?: 0.0) < 950.0 && mapKpa in 85..106) {
                        lastBaroKpa = mapKpa
                    }
                    val baro = lastBaroKpa ?: 101
                    val boostBar = ((mapKpa - baro) / 100.0).coerceAtLeast(-0.5)
                    updateBoostUi(boostBar = boostBar, mapKpa = mapKpa, baroKpa = baro)
                    pushChartSample(ChartMetric.BOOST, boostBar.toFloat())
                }
            }

            sendTimedObdCommand("0142").onSuccess { raw ->
                val v = parseControlModuleVoltage(raw)
                if (v != null) {
                    updateVoltageUi(v)
                    pushChartSample(ChartMetric.VOLTAGE, v.toFloat())
                }
            }
        }

        if (tick % 3 == 0) {
            fetchOilTempSilent()
            fetchFuelTankLevelSilent()
        }

        if (tick % 4 == 0) {
            fetchDiagSensorsSilent()
        }

        if (tick % 5 == 0) {
            checkDpfSilent()
        }

        if (tick % 3 == 0) {
            updateLiveConnectionNotification()
            updateHomeWidgets()
        }
    }

    private suspend fun fetchFuelTankLevelNow() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        fetchFuelTankLevelSilent()
        appendLog("Paliwo w baku: ${lastFuelLevelPercent?.let { "$it%" } ?: "brak danych PID 012F"}")
    }

    private suspend fun fetchFuelTankLevelSilent() {
        sendTimedObdCommand("012F").onSuccess { raw ->
            val pct = parseFuelLevelPercent(raw)
            if (pct != null) {
                lastFuelLevelPercent = pct
                updateMainExtraCardsUi()
            }
        }
    }

    private suspend fun fetchDiagSensorsNow() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        fetchDiagSensorsSilent()
        appendLog("Odświeżono Rail / EGR / IAT.")
    }

    private suspend fun fetchDiagSensorsSilent() {
        sendTimedObdCommand("0123").onSuccess { raw ->
            val railBar = parseRailPressureBar(raw)
            if (railBar != null) {
                lastRailPressureBar = railBar
                pushChartSample(ChartMetric.RAIL, railBar.toFloat())
            }
        }

        sendTimedObdCommand("012C").onSuccess { raw ->
            val egr = parsePercentagePid(raw, "412C")
            if (egr != null) {
                lastEgrPercent = egr
            }
        }

        sendTimedObdCommand("010F").onSuccess { raw ->
            val iat = parseSignedTempPid(raw, "410F")
            if (iat != null) {
                lastIatTempC = iat
            }
        }

        updateDiagGroupUi()
        updateMainExtraCardsUi()
    }

    private suspend fun fetchMafAndUpdateTripNow() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        sendTimedObdCommand("0110").onSuccess { raw ->
            val maf = parseMafGramsPerSec(raw)
            if (maf != null) {
                lastMafGs = maf
                pushChartSample(ChartMetric.MAF, maf.toFloat())
                updateFuelAndTripFromSample(maf = maf, speedKmh = lastSpeed ?: 0, rpm = lastRpm ?: 0.0)
                appendLog("MAF: ${"%.1f".format(maf).replace('.', ',')} g/s")
            }
        }
    }

    private fun parseFuelLevelPercent(raw: String): Int? {
        val bytes = extractPidPayloadBytes(raw, "412F") ?: return null
        if (bytes.isEmpty()) return null
        return ((bytes[0] * 100.0) / 255.0).toInt().coerceIn(0, 100)
    }

    private fun parseRailPressureBar(raw: String): Int? {
        val bytes = extractPidPayloadBytes(raw, "4123") ?: return null
        if (bytes.size < 2) return null
        val kpa = ((bytes[0] * 256) + bytes[1]) * 10
        return (kpa / 100.0).toInt().coerceIn(0, 2500)
    }

    private fun parsePercentagePid(raw: String, header: String): Int? {
        val bytes = extractPidPayloadBytes(raw, header) ?: return null
        if (bytes.isEmpty()) return null
        return ((bytes[0] * 100.0) / 255.0).toInt().coerceIn(0, 100)
    }

    private fun parseSignedTempPid(raw: String, header: String): Int? {
        val bytes = extractPidPayloadBytes(raw, header) ?: return null
        if (bytes.isEmpty()) return null
        return (bytes[0] - 40).coerceIn(-40, 215)
    }

    private fun extractPidPayloadBytes(raw: String, responseHeader: String): List<Int>? {
        val tokens = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }
        val idx = tokens.indexOf(responseHeader.uppercase())
        if (idx == -1 || idx + 1 >= tokens.size) return null
        return tokens.subList(idx + 1, tokens.size).mapNotNull { it.toIntOrNull(16) }
    }

    private fun fetchRpmOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            sendTimedObdCommand("010C").onSuccess { raw ->
                val rpm = parseRpm(raw)
                if (rpm != null) {
                    lastRpm = rpm
                    updateRpmUi(rpm)
                    appendLog("RPM: ${rpm.toInt()} obr./min")
                } else {
                    appendLog("Brak poprawnych danych RPM: ${cleanLine(raw)}")
                }
            }.onFailure { err ->
                appendLog("Błąd RPM: ${err.message}")
            }
        }
    }

    private fun fetchSpeedOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            sendTimedObdCommand("010D").onSuccess { raw ->
                val speed = parseSpeed(raw)
                if (speed != null) {
                    lastSpeed = speed
                    updateSpeedUi(speed)
                    pushChartSample(ChartMetric.SPEED, speed.toFloat())
                    appendLog("Prędkość: $speed km/h")
                } else {
                    appendLog("Brak poprawnych danych prędkości: ${cleanLine(raw)}")
                }
            }.onFailure { err ->
                appendLog("Błąd prędkości: ${err.message}")
            }
        }
    }

    private fun fetchCoolantTempOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            sendTimedObdCommand("0105").onSuccess { raw ->
                val c = parseCoolantTempC(raw)
                if (c != null) {
                    lastCoolantC = c
                    updateCoolantUi(c)
                    appendLog("Płyn chłodniczy: $c °C")
                } else {
                    appendLog("Brak danych temp. płynu: ${cleanLine(raw)}")
                }
            }.onFailure { err ->
                appendLog("Błąd temp. płynu: ${err.message}")
            }
        }
    }

    private fun fetchBoostPressureOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            sendTimedObdCommand("010B").onSuccess { raw ->
                val mapKpa = parseMapKpa(raw)
                if (mapKpa != null) {
                    if (lastBaroKpa == null && (lastRpm ?: 0.0) < 950.0 && mapKpa in 85..106) {
                        lastBaroKpa = mapKpa
                    }
                    val baro = lastBaroKpa ?: 101
                    val boostBar = ((mapKpa - baro) / 100.0).coerceAtLeast(-0.5)
                    updateBoostUi(boostBar = boostBar, mapKpa = mapKpa, baroKpa = baro)
                    pushChartSample(ChartMetric.BOOST, boostBar.toFloat())
                    appendLog("Doładowanie: ${"%.2f".format(boostBar).replace('.', ',')} bar (MAP $mapKpa kPa)")
                } else {
                    appendLog("Brak danych MAP: ${cleanLine(raw)}")
                }
            }.onFailure { err ->
                appendLog("Błąd MAP: ${err.message}")
            }
        }
    }

    private fun fetchVoltageOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            sendTimedObdCommand("0142").onSuccess { raw ->
                val v = parseControlModuleVoltage(raw)
                if (v != null) {
                    updateVoltageUi(v)
                    pushChartSample(ChartMetric.VOLTAGE, v.toFloat())
                    appendLog("Napięcie: ${"%.2f".format(v).replace('.', ',')} V")
                } else {
                    appendLog("Brak danych napięcia: ${cleanLine(raw)}")
                }
            }.onFailure { err ->
                appendLog("Błąd napięcia: ${err.message}")
            }
        }
    }

    private fun fetchOilTempOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        lifecycleScope.launch {
            fetchOilTempSilent()
            appendLog("Temperatura oleju: ${lastOilTempC?.let { "$it °C ($lastOilSourceLabel)" } ?: "brak odczytu"}")
        }
    }

    private suspend fun fetchOilTempSilent() {
        sendTimedObdCommand("015C").onSuccess { raw ->
            val temp = parseSignedTempPid(raw, "415C")
            if (temp != null && temp in -30..175) {
                lastOilTempC = temp
                lastOilSourceLabel = "PID 015C"
                refreshThermalIndicatorsUi()
                updateOilGroupUi(animated = false)
                return
            }
        }

        val udsOilCommands = listOf(
            "ATSH 7E0",
            "ATCRA 7E8"
        )
        var setHeaderOk = false
        for (cmd in udsOilCommands) {
            if (sendTimedObdCommand(cmd).isSuccess) {
                setHeaderOk = true
            }
        }
        if (setHeaderOk) {
            for (did in listOf("22115C", "22114F", "22000B")) {
                val res = sendTimedObdCommand(did)
                res.onSuccess { raw ->
                    val parsed = parseUdsOilTemp(raw)
                    if (parsed != null) {
                        lastOilTempC = parsed
                        lastOilSourceLabel = "UDS $did"
                        refreshThermalIndicatorsUi()
                        updateOilGroupUi(animated = false)
                        resetBroadcastHeadersSafe()
                        return
                    }
                }
            }
            resetBroadcastHeadersSafe()
        }
    }

    private fun parseUdsOilTemp(raw: String): Int? {
        val hexBytes = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16) }
        val idx = hexBytes.indexOf(0x62)
        if (idx == -1 || idx + 3 >= hexBytes.size) return null
        val valByte = hexBytes[idx + 3] - 40
        return if (valByte in -30..175) valByte else null
    }

    private fun checkDpfOnce() {
        if (!elmManager.isConnected()) {
            appendLog("Najpierw połącz się z ELM327.")
            return
        }
        if (isDpfCheckRunning) return
        lifecycleScope.launch {
            isDpfCheckRunning = true
            try {
                checkDpfSilent()
                appendLog("Odświeżono dane filtra DPF.")
            } finally {
                isDpfCheckRunning = false
            }
        }
    }

    private suspend fun checkDpfSilent() {
        sendTimedObdCommand("0146").onSuccess { raw ->
            val ambient = parseSignedTempPid(raw, "4146")
            if (ambient != null) {
                binding.tvDpfDiffValue.text = "Ambient/ΔP: $ambient"
            }
        }

        sendTimedObdCommand("0178").onSuccess { raw ->
            val bytes = extractPidPayloadBytes(raw, "4178")
            if (bytes != null && bytes.size >= 2) {
                val egtC = (((bytes[0] * 256) + bytes[1]) / 10.0) - 40.0
                val egtInt = egtC.toInt().coerceIn(-40, 1200)
                binding.tvDpfTempValue.text = "$egtInt °C"
                pushChartSample(ChartMetric.EGT, egtInt.toFloat())
                if (wasRegenActive) {
                    activeRegenMaxEgtC = maxOf(activeRegenMaxEgtC ?: egtInt, egtInt)
                }
                checkHighThresholdAlerts(egtC = egtInt)
            }
        }

        sendTimedObdCommand("ATSH 7E0")
        sendTimedObdCommand("ATCRA 7E8")
        delay(20L)

        var sootParsed: Int? = null
        var regenActiveParsed: Boolean? = null
        var distKmParsed: Int? = null

        for (did in listOf("2211C4", "221149", "22114A")) {
            val res = sendTimedObdCommand(did)
            res.onSuccess { raw ->
                val bytes = extractUdsPayloadBytes(raw)
                if (bytes != null && bytes.isNotEmpty()) {
                    when (did) {
                        "2211C4" -> {
                            sootParsed = bytes.firstOrNull()?.coerceIn(0, 100)
                            if (bytes.size >= 2) {
                                regenActiveParsed = (bytes[1] and 0x01) != 0
                            }
                        }
                        "221149", "22114A" -> {
                            if (bytes.size >= 2) {
                                distKmParsed = ((bytes[0] shl 8) or bytes[1]).coerceIn(0, 5000)
                            }
                        }
                    }
                }
            }
        }

        for (oilDid in listOf("22114D", "22114E", "220190")) {
            val res = sendTimedObdCommand(oilDid)
            res.onSuccess { raw ->
                val bytes = extractUdsPayloadBytes(raw)
                val pct = bytes?.firstOrNull()?.coerceIn(0, 100)
                if (pct != null) {
                    if (pendingOilRemainingSample == pct) {
                        ecuOilRemainingPercent = pct
                        ecuOilUsedPercent = 100 - pct
                        ecuOilDidSource = oilDid
                        updateOilGroupUi(animated = false)
                    } else {
                        pendingOilRemainingSample = pct
                    }
                }
            }
        }

        resetBroadcastHeadersSafe()

        val sootVal = sootParsed ?: lastSootPercent
        if (sootVal != null) {
            lastSootPercent = sootVal
            pushChartSample(ChartMetric.DPF, sootVal.toFloat())
            checkHighThresholdAlerts(sootPct = sootVal)
        }

        if (distKmParsed != null) {
            lastRegenDistanceKm = distKmParsed
            bindTextByNames("tvDpfDistValue")?.text = "$distKmParsed km"
        }

        val nowMs = System.currentTimeMillis()
        val isRegenNow = regenActiveParsed ?: wasRegenActive

        if (isRegenNow && !wasRegenActive) {
            wasRegenActive = true
            regenStartSootPercent = sootVal
            regenStartTimeMs = nowMs
            activeRegenStartTimestamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(nowMs))
            activeRegenMaxEgtC = null
            activeRegenDistanceKm = distKmParsed ?: lastRegenDistanceKm
            lastNotifiedRegenProgress = -1
            playSound(SoundEvent.DPF_REGEN_START)
            appendLog("Rozpoczęto regenerację filtra DPF (sadza: ${sootVal?.let { "$it%" } ?: "—"}). Nie gaś silnika.")
        } else if (!isRegenNow && wasRegenActive) {
            wasRegenActive = false
            recordCompletedDpfRegen(
                endSootPercent = sootVal,
                egtTempC = activeRegenMaxEgtC,
                nowMs = nowMs,
                statusNote = "Zakończono"
            )
            sendDpfRegenFinishedNotification(sootVal)
            regenStartSootPercent = null
            regenStartTimeMs = null
            activeRegenStartTimestamp = null
            activeRegenMaxEgtC = null
            activeRegenDistanceKm = null
            lastNotifiedRegenProgress = -1
            lastRegenProgress = null
            appendLog("Zakończono regenerację filtra DPF.")
        }

        if (wasRegenActive) {
            val startSoot = (regenStartSootPercent ?: sootVal ?: 80).coerceAtLeast(15)
            val curSoot = sootVal ?: startSoot
            val progress = (((startSoot - curSoot).coerceAtLeast(0).toDouble() / (startSoot - 10).coerceAtLeast(1)) * 100.0)
                .toInt()
                .coerceIn(0, 99)
            lastRegenProgress = progress
            if (progress - lastNotifiedRegenProgress >= 5 || lastNotifiedRegenProgress < 0) {
                lastNotifiedRegenProgress = progress
                updateDpfRegenNotification(
                    sootPercent = sootVal,
                    regenProgressPercent = progress,
                    egtTempC = activeRegenMaxEgtC
                )
            }
        }

        updateDpfUi(
            sootPercent = sootVal,
            statusByte = if (wasRegenActive) 1 else 0,
            regenDistanceKm = distKmParsed ?: lastRegenDistanceKm,
            egtTempC = activeRegenMaxEgtC
        )
    }

    private fun extractUdsPayloadBytes(raw: String): List<Int>? {
        val hexBytes = raw.uppercase()
            .replace(Regex("[^0-9A-F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length == 2 }
            .mapNotNull { it.toIntOrNull(16) }
        val idx = hexBytes.indexOf(0x62)
        if (idx == -1 || idx + 3 >= hexBytes.size) return null
        return hexBytes.subList(idx + 3, hexBytes.size)
    }

    private fun checkHighThresholdAlerts(
        sootPct: Int? = null,
        coolantC: Int? = null,
        oilC: Int? = null,
        egtC: Int? = null
    ) {
        val exceeded = (sootPct != null && sootPct >= alertSootThreshold) ||
            (coolantC != null && coolantC >= alertCoolantThreshold) ||
            (oilC != null && oilC >= alertOilThreshold) ||
            (egtC != null && egtC >= alertEgtThreshold)

        if (exceeded && !highThresholdAlerted) {
            highThresholdAlerted = true
            playSound(SoundEvent.HIGH_THRESHOLD)
            appendLog("UWAGA: Przekroczono ustawiony próg ostrzegawczy!")
        } else if (!exceeded) {
            highThresholdAlerted = false
        }
    }

    private fun updateRpmUi(rpm: Double) {
        val clamped = rpm.coerceIn(0.0, 5000.0)
        setGaugeValueIfSupported(binding.gaugeRpm, clamped.toFloat())
        binding.tvRpmValue.text = "${rpm.toInt()}"
        val x1000 = "%.1f".format(rpm / 1000.0).replace('.', ',')
        binding.tvRpmSub.text = customMainTileHints[MainTileId.RPM] ?: "OBR./MIN ×1000: $x1000"
    }

    private fun updateSpeedUi(speed: Int) {
        val clamped = speed.coerceIn(0, 240)
        setGaugeValueIfSupported(binding.gaugeSpeed, clamped.toFloat())
        binding.tvSpeedValue.text = "$speed"
        binding.tvSpeedUnit.text = customMainTileHints[MainTileId.SPEED] ?: "KM/H"
    }

    private fun updateCoolantUi(tempC: Int) {
        binding.tvCoolantValue.text = "$tempC °C"
        refreshThermalIndicatorsUi()
        checkHighThresholdAlerts(coolantC = tempC)
    }

    private fun updateBoostUi(boostBar: Double, mapKpa: Int, baroKpa: Int) {
        val formatted = "%.2f".format(boostBar).replace('.', ',')
        binding.tvBoostValue.text = "$formatted bar"
        binding.tvMapInfo.text = customMainTileHints[MainTileId.BOOST] ?: "MAP: $mapKpa kPa · baro: $baroKpa kPa"
    }

    private fun updateVoltageUi(volts: Double) {
        val formatted = "%.2f".format(volts).replace('.', ',')
        binding.tvVoltageValue.text = "$formatted V"
        val prevMin = minCrankVoltage
        if ((lastRpm ?: 0.0) < 600.0 || prevMin == null || volts < prevMin) {
            minCrankVoltage = if (prevMin == null) volts else minOf(prevMin, volts)
            updateDiagGroupUi()
        }
    }

    private fun updateDpfUi(
        sootPercent: Int?,
        statusByte: Int?,
        regenDistanceKm: Int?,
        egtTempC: Int?
    ) {
        val dark = resolveDarkTheme()
        val sootText = sootPercent?.let { "$it%" } ?: "—%"
        val sootColor = when {
            sootPercent == null -> Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
            sootPercent >= alertSootThreshold -> Color.parseColor("#DC2626")
            sootPercent >= 65 -> Color.parseColor("#EA580C")
            else -> Color.parseColor("#16A34A")
        }
        setDpfSootPercentSafe(sootText, sootColor)
        setDpfBarPercentSafe(sootPercent ?: 0, threshold = alertSootThreshold)

        val regenActive = (statusByte ?: 0) != 0 || wasRegenActive
        if (regenActive) {
            val progText = lastRegenProgress?.let { " ($it%)" } ?: ""
            setRegenStatusSafe("WYPALANIE AKTYWNE$progText", Color.parseColor("#EA580C"))
        } else {
            setRegenStatusSafe("Nieaktywna", Color.parseColor(if (dark) "#4ADE80" else "#15803D"))
        }

        if (regenDistanceKm != null) {
            bindTextByNames("tvDpfDistValue")?.text = "$regenDistanceKm km"
        }
        if (egtTempC != null) {
            binding.tvDpfTempValue.text = "$egtTempC °C"
        }
        updateDpfStatsUi()
    }

    private fun updateFuelAndTripFromSample(maf: Double, speedKmh: Int, rpm: Double) {
        val fuelPerHour = if (rpm >= 400.0) {
            (((maf / 16.5) * 3600.0) / 835.0) * dieselMafFuelFactor
        } else {
            0.0
        }
        val fuelPer100 = if (speedKmh >= 4 && rpm >= 400.0) {
            (fuelPerHour * 100.0) / speedKmh
        } else {
            0.0
        }

        binding.tvInstantFuel100.text = "%.1f".format(fuelPer100).replace('.', ',')
        binding.tvFuelPerHour.text = "Spalanie/h: %.2f l/h".format(fuelPerHour).replace('.', ',')
        binding.tvMafInfo.text = "MAF: %.1f g/s · k: %.2f".format(maf, dieselMafFuelFactor).replace('.', ',')

        pushChartSample(ChartMetric.FUEL_100, fuelPer100.toFloat())
        pushChartSample(ChartMetric.FUEL_H, fuelPerHour.toFloat())

        if (isEngineRunning) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val prevElapsed = lastSampleElapsedMs ?: nowElapsed
            val dtSec = ((nowElapsed - prevElapsed) / 1000.0).coerceIn(0.0, 30.0)
            lastSampleElapsedMs = nowElapsed

            if (dtSec > 0.0) {
                tripElapsedSec += dtSec.toLong()
                val distStepKm = (speedKmh.toDouble() / 3600.0) * dtSec
                val fuelStepL = (fuelPerHour / 3600.0) * dtSec
                tripDistanceKm += distStepKm
                tripFuelLiters += fuelStepL
            }
        }
        updateTripUi()
    }

    private fun finalizeCurrentTripIfNeeded(reason: String) {
        if (!isEngineRunning) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val prevElapsed = lastSampleElapsedMs ?: nowElapsed
        val dtSec = ((nowElapsed - prevElapsed) / 1000.0).coerceIn(0.0, 30.0)
        if (dtSec > 0.0 && lastMafGs != null && (lastRpm ?: 0.0) >= 400.0) {
            val fuelPerHour = (((lastMafGs!! / 16.5) * 3600.0) / 835.0) * dieselMafFuelFactor
            val speedKmh = (lastSpeed ?: 0).toDouble()
            tripElapsedSec += dtSec.toLong()
            tripDistanceKm += (speedKmh / 3600.0) * dtSec
            tripFuelLiters += (fuelPerHour / 3600.0) * dtSec
        }

        isEngineRunning = false
        tripStartElapsedMs = null
        lastSampleElapsedMs = null

        if (tripDistanceKm >= 0.05 || tripElapsedSec >= 15L) {
            val avgL100 = if (tripDistanceKm >= 0.05) {
                ((tripFuelLiters * 100.0) / tripDistanceKm).coerceIn(0.0, 99.9)
            } else {
                0.0
            }
            val stamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
            val saved = SavedTrip(
                timestamp = "$stamp · $reason",
                distanceKm = tripDistanceKm,
                fuelLiters = tripFuelLiters,
                avgL100 = avgL100,
                durationSec = tripElapsedSec
            )
            addTripToHistory(saved)
            sendTripCompletedNotification(saved)
            playSound(SoundEvent.TRIP_SAVED)
            appendLog("Zapisano trasę (${"%.1f".format(saved.distanceKm).replace('.', ',')} km, ${"%.1f".format(saved.avgL100).replace('.', ',')} l/100).")
        }

        resetCurrentTrip()
    }

    private fun saveCurrentTripManual() {
        if (tripDistanceKm < 0.01 && tripFuelLiters < 0.001 && tripElapsedSec < 5L) {
            appendLog("Brak danych trasy do zapisania.")
            return
        }
        val avgL100 = if (tripDistanceKm >= 0.05) {
            ((tripFuelLiters * 100.0) / tripDistanceKm).coerceIn(0.0, 99.9)
        } else {
            0.0
        }
        val stamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
        val saved = SavedTrip(
            timestamp = "$stamp · ręczny",
            distanceKm = tripDistanceKm,
            fuelLiters = tripFuelLiters,
            avgL100 = avgL100,
            durationSec = tripElapsedSec
        )
        addTripToHistory(saved)
        sendTripCompletedNotification(saved)
        playSound(SoundEvent.TRIP_SAVED)
        appendLog("Zapisano bieżącą trasę do historii.")
    }

    private fun resetCurrentTrip() {
        tripDistanceKm = 0.0
        tripFuelLiters = 0.0
        tripElapsedSec = 0L
        if (isEngineRunning) {
            lastSampleElapsedMs = SystemClock.elapsedRealtime()
        }
        updateTripUi()
    }

    private fun addTripToHistory(trip: SavedTrip) {
        tripHistory.add(0, trip)
        while (tripHistory.size > 30) {
            tripHistory.removeAt(tripHistory.lastIndex)
        }
        persistTripHistory()
        renderTripHistory()
        updateTripUi()
    }

    private fun loadTripHistory() {
        tripHistory.clear()
        val raw = prefs.getString("trip_history_json", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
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

    private fun persistTripHistory() {
        val arr = JSONArray()
        for (t in tripHistory.toList()) {
            val obj = JSONObject().apply {
                put("ts", t.timestamp)
                put("dist", t.distanceKm)
                put("fuel", t.fuelLiters)
                put("avg", t.avgL100)
                put("dur", t.durationSec)
            }
            arr.put(obj)
        }
        prefs.edit().putString("trip_history_json", arr.toString()).apply()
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
            text = "🗑️ Wyczyścić historię tras?"
            textSize = 17.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val msgTv = TextView(this).apply {
            text = "Zostanie usuniętych ${tripHistory.size} zapisanych tras."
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

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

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

        val okBtn = Button(this).apply {
            text = "🗑️ Wyczyść"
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
                persistTripHistory()
                renderTripHistory()
                updateTripUi()
                appendLog("Wyczyszczono historię tras.")
                dialogRef?.dismiss()
            }
        }
        styleRoundedCard(
            okBtn,
            fillColor = Color.parseColor("#DC2626"),
            strokeColor = Color.parseColor("#B91C1C"),
            radiusDp = 12f
        )

        btnRow.addView(cancelBtn)
        btnRow.addView(okBtn)
        box.addView(titleTv)
        box.addView(msgTv)
        box.addView(btnRow)

        dialogRef = showStyledCardDialog(box)
    }

    private fun renderTripHistory() {
        val listContainer = resolveTripHistoryListContainer()
        val dark = resolveDarkTheme()
        val density = resources.displayMetrics.density
        val pad = (10 * density).toInt()
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#FFFFFF")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        listContainer.removeAllViews()
        val snapshot = tripHistory.toList()
        if (snapshot.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Brak zapisanych tras."
                textSize = 13f
                setTextColor(textSecondary)
                setPadding(pad, pad, pad, pad)
            }
            listContainer.addView(emptyTv)
            return
        }

        snapshot.forEachIndexed { idx, trip ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * density).toInt() }
            }
            styleRoundedCard(card, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 11f)

            val infoTv = TextView(this).apply {
                val distTxt = "%.1f km".format(trip.distanceKm).replace('.', ',')
                val avgTxt = "%.1f l/100".format(trip.avgL100).replace('.', ',')
                val fuelTxt = "%.2f l".format(trip.fuelLiters).replace('.', ',')
                val durTxt = formatTripDuration(trip.durationSec)
                text = "#${idx + 1} · ${trip.timestamp}\n$distTxt · $avgTxt · $fuelTxt · $durTxt"
                textSize = 12.5f
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val saveBtn = Button(this).apply {
                text = "💾"
                setAllCaps(false)
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
                setOnClickListener { saveTripToPhoneFile(idx, trip) }
            }

            card.addView(infoTv)
            card.addView(saveBtn)
            listContainer.addView(card)
        }
    }

    private fun updateTripUi() {
        val avgL100 = if (tripDistanceKm >= 0.05) {
            ((tripFuelLiters * 100.0) / tripDistanceKm).coerceIn(0.0, 99.9)
        } else {
            0.0
        }
        binding.tvTripElapsedTime.text = "Czas: ${formatTripDuration(tripElapsedSec)}"
        binding.tvTripAvgFuel.text = "%.1f".format(avgL100).replace('.', ',')
        binding.tvTripAvgUnit.text = "L/100 KM"
        binding.tvTripDistance.text = "Dystans: %.1f km".format(tripDistanceKm).replace('.', ',')
        binding.tvTripFuelUsed.text = "Paliwo: %.2f l".format(tripFuelLiters).replace('.', ',')

        val lastTrip = tripHistory.firstOrNull()
        if (lastTrip != null) {
            binding.tvLastTripMeta.text = lastTrip.timestamp
            binding.tvLastTripDistance.text = "%.1f".format(lastTrip.distanceKm).replace('.', ',')
            binding.tvLastTripUnit.text = "KM"
            binding.tvLastTripAvg.text = "Średnie: %.1f l/100".format(lastTrip.avgL100).replace('.', ',')
            binding.tvLastTripFuel.text = "Paliwo: %.2f l · ${formatTripDuration(lastTrip.durationSec)}".format(lastTrip.fuelLiters).replace('.', ',')
        } else {
            binding.tvLastTripMeta.text = "Brak"
            binding.tvLastTripDistance.text = "0,0"
            binding.tvLastTripUnit.text = "KM"
            binding.tvLastTripAvg.text = "Średnie: 0,0 l/100"
            binding.tvLastTripFuel.text = "Paliwo: 0,00 l"
        }
    }

    private fun updateConnectionUi() {
        val dark = resolveDarkTheme()
        val connected = isConnectedNow || runCatching { elmManager.isConnected() }.getOrDefault(false)
        if (connected) {
            val name = selectedDevice?.let { safeDeviceName(it) ?: it.address } ?: lastSavedDeviceName ?: "ELM327"
            binding.tvConnectionStatus.text = "Status: ● Połączono ($name)"
            binding.tvConnectionStatus.setTextColor(Color.parseColor(if (dark) "#4ADE80" else "#15803D"))
            binding.btnDisconnect.isEnabled = true
        } else {
            binding.tvConnectionStatus.text = "Status: ○ Niepołączono"
            binding.tvConnectionStatus.setTextColor(Color.parseColor(if (dark) "#9CA3AF" else "#6B7280"))
            binding.btnDisconnect.isEnabled = false
        }
    }

    private fun parseRpm(raw: String): Double? {
        val bytes = extractPidPayloadBytes(raw, "410C") ?: return null
        if (bytes.size < 2) return null
        return (((bytes[0] * 256) + bytes[1]) / 4.0).coerceIn(0.0, 9000.0)
    }

    private fun parseSpeed(raw: String): Int? {
        val bytes = extractPidPayloadBytes(raw, "410D") ?: return null
        if (bytes.isEmpty()) return null
        return bytes[0].coerceIn(0, 300)
    }

    private fun parseCoolantTempC(raw: String): Int? {
        val bytes = extractPidPayloadBytes(raw, "4105") ?: return null
        if (bytes.isEmpty()) return null
        return (bytes[0] - 40).coerceIn(-40, 215)
    }

    private fun parseMapKpa(raw: String): Int? {
        val bytes = extractPidPayloadBytes(raw, "410B") ?: return null
        if (bytes.isEmpty()) return null
        return bytes[0].coerceIn(0, 255)
    }

    private fun parseMafGramsPerSec(raw: String): Double? {
        val bytes = extractPidPayloadBytes(raw, "4110") ?: return null
        if (bytes.size < 2) return null
        return (((bytes[0] * 256) + bytes[1]) / 100.0).coerceIn(0.0, 655.35)
    }

    private fun parseControlModuleVoltage(raw: String): Double? {
        val bytes = extractPidPayloadBytes(raw, "4142") ?: return null
        if (bytes.size < 2) return null
        return (((bytes[0] * 256) + bytes[1]) / 1000.0).coerceIn(0.0, 30.0)
    }

    private fun cleanLine(raw: String): String {
        return raw.replace("\r", " ")
            .replace("\n", " ")
            .replace(">", "")
            .trim()
    }

    private fun appendLog(msg: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val current = binding.tvLog.text?.toString().orEmpty()
        val lines = if (current.isBlank()) mutableListOf() else current.lines().toMutableList()
        lines.add("[$stamp] $msg")
        while (lines.size > 40) {
            lines.removeAt(0)
        }
        binding.tvLog.text = lines.joinToString("\n")
    }

    override fun onDestroy() {
        stopAutoRefresh()
        themeWatcherJob?.cancel()
        reconnectWatchdogJob?.cancel()
        clockJob?.cancel()
        synchronized(toneLock) {
            runCatching { toneGenerator?.release() }
            toneGenerator = null
        }
        lifecycleScope.launch {
            runCatching { elmManager.disconnect() }
        }
        super.onDestroy()
    }
}
