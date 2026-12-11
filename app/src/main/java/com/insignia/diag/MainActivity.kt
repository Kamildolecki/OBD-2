package com.insignia.diag

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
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
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "InsigniaDiag"
        private const val PREFS_NAME = "insignia_diag_prefs"
        private const val CRASH_PREFS_NAME = "insignia_crash_debug"
        private const val KEY_LAST_CRASH = "last_crash_trace"

        private const val PREF_DEVICE_ADDR = "bt_device_addr"
        private const val PREF_DEVICE_NAME = "bt_device_name"
        private const val PREF_POLL_MS = "poll_interval_ms"
        private const val PREF_AUTO_RECONNECT = "auto_reconnect"
        private const val PREF_THEME_MODE = "theme_mode"
        private const val PREF_MAF_FACTOR = "diesel_maf_fuel_factor"
        private const val PREF_SOOT_MAX = "soot_max_g"
        private const val PREF_ALERT_COOLANT = "alert_coolant_c"
        private const val PREF_ALERT_OIL = "alert_oil_c"
        private const val PREF_ALERT_EGT = "alert_egt_c"
        private const val PREF_ALERT_VOLTAGE = "alert_voltage_v"
        private const val PREF_VOLTAGE_OFFSET_V = "voltage_offset_v"
        private const val PREF_CHART_STYLE = "chart_style_mode"
        private const val PREF_SOUND_VOLUME = "sound_volume_pct"
        private const val PREF_OIL_DISTANCE_KM = "oil_distance_km"
        private const val PREF_OIL_INTERVAL_KM = "oil_interval_km"
        private const val PREF_SCREEN_BRIGHTNESS = "screen_brightness_pct"
        private const val PREF_NIGHT_DIM_ENABLED = "screen_night_dim_enabled"
        private const val PREF_PREV_BRIGHTNESS = "screen_prev_brightness_pct"

        private const val PREF_FONT_FAMILY = "custom_font_family"
        private const val PREF_FONT_SCALE = "custom_font_scale"
        private const val PREF_BOLD_VALUES = "custom_bold_values"

        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private val EXTENDED_A20DTH_DIDS = listOf(
            "221121", "221130", "221152", "221154", "221155",
            "223201", "223202", "223203", "223204", "223205", "223210", "223220",
            "221110", "221111", "221112", "221113", "221114", "221115", "221120",
            "221140", "221141", "221142", "221143", "221144", "221145", "221146", "221147",
            "221148", "221149", "22114A", "22114B", "22114C", "22114D", "22114E", "22114F",
            "221150", "221151", "221153", "221156", "221157", "221158", "221159", "22115A",
            "221160", "221161", "221162", "221163", "221164", "221165", "221170", "221171",
            "221180", "221181", "221182", "221183", "221184", "221185", "221190", "221191",
            "221200", "221201", "221210", "221220", "221230", "221240", "221250",
            "221801", "221802", "221803", "221804", "221805", "221806", "221807", "221808",
            "221301", "221302", "221303", "221401", "221402"
        )

        private val INSIGNIA_MODULE_TARGETS = listOf(
            ModuleTarget("ECM (Silnik)", "7E0", "7E8", "6"),
            ModuleTarget("TCM (Skrzynia)", "7E1", "7E9", "6"),
            ModuleTarget("EBCM / ABS", "760", "768", "6"),
            ModuleTarget("BCM (Nadwozie)", "241", "641", "6"),
            ModuleTarget("IPC (Zegary)", "242", "642", "6"),
            ModuleTarget("SDM (Poduszki)", "244", "644", "6"),
            ModuleTarget("HVAC (Klimatyzacja)", "243", "643", "6"),
            ModuleTarget("EPS (Wspomaganie)", "246", "646", "6"),
            ModuleTarget("AWD / Haldex", "248", "648", "6"),
            ModuleTarget("SAS (Kąt skrętu)", "24C", "64C", "6")
        )
    }

    private data class ModuleTarget(
        val name: String,
        val txHeader: String,
        val rxFilter: String,
        val protocol: String
    )

    private enum class ChartMetric(val label: String, val unit: String, val decimals: Int) {
        SPEED("Prędkość", "km/h", 0),
        FUEL_100("Spalanie", "l/100km", 1),
        FUEL_HOUR("Spalanie/h", "l/h", 2),
        EGT("EGT", "°C", 0),
        DPF("DPF", "%", 0),
        BOOST("Doładowanie", "bar", 2),
        RAIL("Rail", "bar", 0),
        VOLTAGE("Napięcie", "V", 1),
        MAF("MAF", "g/s", 1)
    }

    private enum class ColorTargetSlot(
        val prefKey: String,
        val title: String,
        val shortLabel: String
    ) {
        SCREEN_BG("custom_color_screen_bg", "Tło całej aplikacji", "Tło app"),
        SETTINGS_PANEL("custom_color_settings_panel", "Panel ustawień", "Panel ust."),
        GROUP_HEADER("custom_color_group_header", "Nagłówki grup i podgrup", "Grupy"),
        SUBGROUP_BOX("custom_color_subgroup_box", "Wnętrze podgrup", "Podgrupy"),
        TILE_CARD("custom_color_tile_card", "Kafelki i karty", "Kafelki"),
        TEXT_PRIMARY("custom_color_text_primary", "Tekst główny i wartości", "Tekst gł."),
        TEXT_SECONDARY("custom_color_text_secondary", "Tekst pomocniczy i opisy", "Tekst pom."),
        SLIDER("custom_color_slider", "Suwaki (SeekBar)", "Suwaki"),
        PROGRESS_BAR("custom_color_progress_bar", "Paski postępu (DPF/Olej/ELM)", "Paski"),
        GAUGE_ACCENT("custom_color_gauge_accent", "Wskaźniki i akcenty", "Wskaźniki")
    }

    private enum class FontChoice(val label: String, val typeface: Typeface) {
        DEFAULT("Domyślny", Typeface.DEFAULT),
        SANS("Sans Serif", Typeface.SANS_SERIF),
        SERIF("Serif", Typeface.SERIF),
        MONO("Monospace", Typeface.MONOSPACE)
    }

    private data class PaletteSwatch(val name: String, val hex: String)

    private val richColorPalette = listOf(
        PaletteSwatch("Domyślny", ""),
        PaletteSwatch("Niebieski", "#2563EB"),
        PaletteSwatch("Błękit", "#38BDF8"),
        PaletteSwatch("Cyjan", "#06B6D4"),
        PaletteSwatch("Turkus", "#14B8A6"),
        PaletteSwatch("Szmaragd", "#10B981"),
        PaletteSwatch("Zieleń", "#22C55E"),
        PaletteSwatch("Limonka", "#84CC16"),
        PaletteSwatch("Żółty", "#EAB308"),
        PaletteSwatch("Bursztyn", "#F59E0B"),
        PaletteSwatch("Pomarańcz", "#F97316"),
        PaletteSwatch("Koral", "#FB7185"),
        PaletteSwatch("Czerwień", "#EF4444"),
        PaletteSwatch("Róż", "#EC4899"),
        PaletteSwatch("Fuksja", "#D946EF"),
        PaletteSwatch("Fiolet", "#8B5CF6"),
        PaletteSwatch("Indygo", "#6366F1"),
        PaletteSwatch("Grafit", "#334155"),
        PaletteSwatch("Łupek", "#1E293B"),
        PaletteSwatch("Ciemny granat", "#111827"),
        PaletteSwatch("Głęboka noc", "#0B0F17"),
        PaletteSwatch("Czerń", "#000000"),
        PaletteSwatch("Jasny szary", "#F1F5F9"),
        PaletteSwatch("Biel", "#FFFFFF")
    )

    private val customColors = mutableMapOf<ColorTargetSlot, String?>()
    private var selectedColorSlot: ColorTargetSlot = ColorTargetSlot.TILE_CARD
    private var isColorTabExpanded: Boolean = false

    private var selectedFontChoice: FontChoice = FontChoice.DEFAULT
    private var fontScaleMultiplier: Float = 1.0f
    private var forceBoldValues: Boolean = true
    private val baseTextSizesPx = mutableMapOf<Int, Float>()

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var notifierAndExport: DiagNotificationsAndExport
    private lateinit var soundController: DiagSoundController
    private lateinit var tripController: DiagTripController
    private lateinit var dpfController: DiagDpfController
    private lateinit var modulesScanner: DiagModulesScanner
    private var tileEditor: DiagTileEditor? = null
    private lateinit var obdQueue: DiagObdQueue
    private lateinit var logHelper: DiagObdLogHelper
    private lateinit var sessionSummaryHelper: DiagSessionSummaryHelper
    private lateinit var dpfSummaryHelper: DiagDpfSummaryHelper
    private lateinit var modulesSummaryHelper: DiagModulesSummaryHelper
    private lateinit var engineHealthHelper: DiagEngineHealthHelper

    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled coroutine error", throwable)
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::logHelper.isInitialized) {
                logHelper.append("Błąd wątku: ${throwable.message ?: throwable.javaClass.simpleName}")
            }
        }
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + coroutineExceptionHandler)
    private val clockHandler = Handler(Looper.getMainLooper())
    private val busMutex = Mutex()
    private val reconnectTriggeredForDisconnect = AtomicBoolean(false)

    private var connectionBlinkAnimator: ValueAnimator? = null
    private var splashAnimator: ValueAnimator? = null
    private var splashProgressBar: ProgressBar? = null

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var btSocket: BluetoothSocket? = null
    private var btInput: InputStream? = null
    private var btOutput: OutputStream? = null
    private val btIoLock = Any()

    @Volatile private var isConnected = false
    @Volatile private var manualDisconnect = false
    @Volatile private var isScanningMultiModules = false
    @Volatile private var isFullDidTestLoggingEnabled = false
    @Volatile private var autoSavedCurrentSession = false

    private var pollJob: Job? = null
    private var fastGaugeJob: Job? = null
    private var reconnectJob: Job? = null

    private var selectedDeviceAddress: String? = null
    private var selectedDeviceName: String? = null
    private var pollIntervalMs: Long = 220L
    private var autoReconnect: Boolean = true
    private var themeMode: ThemeMode = ThemeMode.AUTO
    private var dieselMafFuelFactor: Double = 0.31
    private var sootMaxGrams: Double = 28.0
    private var alertCoolantC: Int = 102
    private var alertOilC: Int = 128
    private var alertEgtC: Int = 680
    private var alertVoltageMin: Double = 13.5
    private var voltageOffsetV: Double = 0.0
    private var chartStyleMode: Int = 0
    private var soundVolumePct: Int = 85

    private var screenBrightnessPct: Int = 80
    private var nightDimEnabled: Boolean = false
    private var previousBrightnessBeforeNight: Int = 80
    private var isBrightnessGroupExpanded: Boolean = false
    private var isElmInterfaceGroupExpanded: Boolean = false

    private var oilDistanceKm: Double = 0.0
    private var oilIntervalKm: Int = 30000
    private var lastAccumulatedTripKmForOil: Double? = null

    private var isSettingsExpanded = false
    private var isThemeGroupExpanded = false
    private var isSoundGroupExpanded = false
    private var isObdAlertsGroupExpanded = false

    private var isTripSectionExpanded = false
    private var isOilSectionExpanded = false
    private var isDpfSectionExpanded = false
    private var isChartsSectionExpanded = false
    private var isModulesSectionExpanded = false
    private var isLogsSectionExpanded = false
    private var isAllModulesTabSelected = false

    private var selectedChartMetric: ChartMetric = ChartMetric.SPEED
    private val metricHistoryMap = mutableMapOf<ChartMetric, ArrayDeque<Float>>().apply {
        ChartMetric.entries.forEach { put(it, ArrayDeque()) }
    }

    @Volatile private var lastCoolantC: Int? = null
    @Volatile private var lastOilTempC: Int? = null
    @Volatile private var lastOilLifePct: Int? = null
    @Volatile private var lastEgtC: Int? = null
    @Volatile private var lastRawVoltageV: Double? = null
    @Volatile private var lastVoltageV: Double? = null
    @Volatile private var minCrankVoltageV: Double? = null
    @Volatile private var lastRpm: Double = 0.0
    @Volatile private var smoothRpm: Double = 0.0
    @Volatile private var lastSpeedKmh: Int = 0
    @Volatile private var smoothSpeedKmh: Double = 0.0
    @Volatile private var lastMafGs: Double? = null
    @Volatile private var lastMapKpa: Int? = null
    @Volatile private var lastBaroKpa: Int? = null
    @Volatile private var lastSootPercent: Int? = null
    @Volatile private var lastDpfDistanceKm: Int? = null
    @Volatile private var lastDpfSinceReplaceKm: Int? = null
    @Volatile private var lastDpfDiffKpa: Int? = null
    @Volatile private var lastDpfDiffPressureKpaDouble: Double? = null
    @Volatile private var smoothDiffPressureKpa: Double? = null
    @Volatile private var smoothEgtC: Double? = null
    @Volatile private var lastDpfInterruptCount: Int? = null
    @Volatile private var lastRailBar: Double? = null
    @Volatile private var lastEgrPct: Double? = null
    @Volatile private var lastIntakeTempC: Int? = null

    private val lastActiveDidRaw = mutableMapOf<String, String>()
    private val extraPolledDidKeys = listOf(
        "did_1110", "did_1111", "did_1112", "did_1113", "did_1120",
        "did_114E", "did_114F", "did_1150", "did_1151", "did_1153",
        "did_1180", "did_1181", "did_1182", "did_1183", "did_1184", "did_1185",
        "did_1200", "did_1201", "did_1210", "did_1220", "did_1230",
        "did_1801", "did_1802", "did_1803", "did_1804", "did_1805",
        "did_3203", "did_3204", "did_3205"
    )

    @Volatile private var lastElmRttMs: Long? = null
    @Volatile private var maxElmRttMs: Long? = null
    @Volatile private var lastElmUpdateMs: Long? = null
    @Volatile private var elmSessionStartMs: Long? = null
    @Volatile private var elmOkCount: Int = 0
    @Volatile private var elmErrCount: Int = 0
    @Volatile private var elmTimeoutCount: Int = 0
    @Volatile private var elmReconnectCount: Int = 0
    @Volatile private var elmFirmwareInfo: String? = null
    @Volatile private var elmProtocolInfo: String? = null
    private val elmRttHistory = ArrayDeque<Long>(60)

    @Volatile private var detectedDtcCodes: List<String> = emptyList()
    @Volatile private var activeModulesCount: Int = 0
    @Volatile private var multiModuleScanReport: List<String> = emptyList()

    @Volatile private var isDpfRegenActive = false
    @Volatile private var dpfRegenCandidateCount = 0
    @Volatile private var dpfRegenStartMs: Long? = null
    @Volatile private var dpfRegenStartTimestamp: String? = null
    @Volatile private var dpfRegenStartSoot: Int? = null
    @Volatile private var dpfRegenMaxEgt: Int? = null
    @Volatile private var dpfRegenDistanceKm: Int? = null

    private var lastAlertCoolantMs: Long = 0L
    private var lastAlertOilMs: Long = 0L
    private var lastAlertEgtMs: Long = 0L
    private var lastAlertVoltMs: Long = 0L

    private fun canShowDialog(): Boolean = !isFinishing && !isDestroyed

    private fun playSoundSafe(vararg candidateNames: String) {
        if (!::soundController.isInitialized) return
        runCatching {
            val entries = SoundEvent.entries
            val matched = candidateNames.firstNotNullOfOrNull { name ->
                entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            } ?: entries.firstOrNull()
            if (matched != null) {
                soundController.play(matched)
            }
        }
    }

    private fun notifyThresholdSafe(alertId: Int, title: String, message: String) {
        if (!::notifierAndExport.isInitialized) return
        runCatching {
            val target: Any = notifierAndExport
            val method = target.javaClass.methods.firstOrNull { m ->
                m.name in listOf(
                    "sendThresholdAlertNotification",
                    "showThresholdAlertNotification",
                    "sendAlertNotification",
                    "showAlertNotification",
                    "notifyAlert",
                    "sendNotification"
                ) && m.parameterTypes.size in 2..4
            }
            if (method != null) {
                when (method.parameterTypes.size) {
                    2 -> method.invoke(target, title, message)
                    3 -> {
                        val p0 = method.parameterTypes[0]
                        if (p0 == Int::class.javaPrimitiveType || p0 == Int::class.javaObjectType) {
                            method.invoke(target, alertId, title, message)
                        } else {
                            method.invoke(target, title, message, alertId)
                        }
                    }
                    4 -> method.invoke(target, alertId, title, message, false)
                }
            }
        }
    }

    private fun setModulesScannerConnectedSafe(connected: Boolean) {
        if (!::modulesScanner.isInitialized) return
        runCatching {
            val target: Any = modulesScanner
            val method = target.javaClass.methods.firstOrNull { m ->
                m.name in listOf(
                    "setConnectedState",
                    "setConnected",
                    "updateConnectedState",
                    "onConnectionChanged"
                ) && m.parameterTypes.size == 1 &&
                    (m.parameterTypes[0] == Boolean::class.javaPrimitiveType ||
                        m.parameterTypes[0] == Boolean::class.javaObjectType)
            }
            if (method != null) {
                method.invoke(target, connected)
            } else {
                target.javaClass.declaredFields.firstOrNull { f ->
                    f.name in listOf("isConnected", "connected") &&
                        (f.type == Boolean::class.javaPrimitiveType || f.type == Boolean::class.javaObjectType)
                }?.let { f ->
                    f.isAccessible = true
                    f.setBoolean(target, connected)
                }
            }
            target.javaClass.methods.firstOrNull { m ->
                m.name == "refreshModuleCardsTheme" && m.parameterCount == 0
            }?.invoke(target)
        }
    }

    private fun loadCustomColorsAndFontsFromPrefs() {
        if (!::prefs.isInitialized) return
        ColorTargetSlot.entries.forEach { slot ->
            val raw = prefs.getString(slot.prefKey, null)?.trim().orEmpty()
            customColors[slot] = normalizeHexColorOrNull(raw)
        }
        val rawFont = prefs.getString(PREF_FONT_FAMILY, FontChoice.DEFAULT.name) ?: FontChoice.DEFAULT.name
        selectedFontChoice = runCatching { FontChoice.valueOf(rawFont) }.getOrDefault(FontChoice.DEFAULT)
        fontScaleMultiplier = prefs.getFloat(PREF_FONT_SCALE, 1.0f).coerceIn(0.85f, 1.35f)
        forceBoldValues = prefs.getBoolean(PREF_BOLD_VALUES, true)
    }

    private fun saveCustomColor(slot: ColorTargetSlot, hexOrNull: String?) {
        val normalized = hexOrNull?.let { normalizeHexColorOrNull(it) }
        customColors[slot] = normalized
        if (::prefs.isInitialized) {
            if (normalized == null) {
                prefs.edit().remove(slot.prefKey).apply()
            } else {
                prefs.edit().putString(slot.prefKey, normalized).apply()
            }
        }
    }

    private fun saveFontSettingsToPrefs() {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putString(PREF_FONT_FAMILY, selectedFontChoice.name)
            .putFloat(PREF_FONT_SCALE, fontScaleMultiplier.coerceIn(0.85f, 1.35f))
            .putBoolean(PREF_BOLD_VALUES, forceBoldValues)
            .apply()
    }

    private fun resetAllCustomColorsAndFonts() {
        ColorTargetSlot.entries.forEach { slot ->
            customColors[slot] = null
            if (::prefs.isInitialized) {
                prefs.edit().remove(slot.prefKey).apply()
            }
        }
        selectedFontChoice = FontChoice.DEFAULT
        fontScaleMultiplier = 1.0f
        forceBoldValues = true
        saveFontSettingsToPrefs()
    }

    private fun normalizeHexColorOrNull(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val withHash = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
        val clean = withHash.uppercase(Locale.US)
        if (!Regex("^#([0-9A-F]{6}|[0-9A-F]{8})$").matches(clean)) return null
        return runCatching {
            Color.parseColor(clean)
            clean
        }.getOrNull()
    }

    private fun customHex(slot: ColorTargetSlot, fallbackHex: String): String {
        return customColors[slot] ?: fallbackHex
    }

    private fun isHexLightColor(hex: String): Boolean {
        val colorInt = runCatching { Color.parseColor(hex) }.getOrElse { Color.parseColor("#111827") }
        val r = Color.red(colorInt) / 255.0
        val g = Color.green(colorInt) / 255.0
        val b = Color.blue(colorInt) / 255.0
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luminance > 0.52
    }

    private fun showCustomHexColorDialog(slot: ColorTargetSlot) {
        if (!canShowDialog()) return
        val currentHex = customColors[slot] ?: ""
        val input = EditText(this).apply {
            hint = "#FF5500 lub #2563EB"
            setText(currentHex)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Własny kolor HEX — ${slot.title}")
            .setView(input)
            .setPositiveButton("Zastosuj") { _, _ ->
                val parsed = normalizeHexColorOrNull(input.text?.toString().orEmpty())
                if (parsed == null) {
                    appendLog("Niepoprawny kod HEX. Użyj formatu #RRGGBB (np. #10B981).")
                } else {
                    saveCustomColor(slot, parsed)
                    applyThemeNow()
                    appendLog("Ustawiono kolor (${slot.shortLabel}): $parsed")
                }
            }
            .setNeutralButton("Domyślny") { _, _ ->
                saveCustomColor(slot, null)
                applyThemeNow()
                appendLog("Przywrócono domyślny kolor (${slot.shortLabel}).")
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun applyTypographyRecursively(root: View) {
        if (root is TextView) {
            if (root.tag == "color_studio_block" || root.findParentWithTag("color_studio_block") != null) {
                return
            }
            val viewId = root.id
            if (viewId != View.NO_ID) {
                val basePx = baseTextSizesPx.getOrPut(viewId) { root.textSize }
                root.setTextSize(TypedValue.COMPLEX_UNIT_PX, basePx * fontScaleMultiplier)
            }
            val currentStyle = root.typeface?.style ?: Typeface.NORMAL
            val isBold = forceBoldValues || ((currentStyle and Typeface.BOLD) != 0)
            val targetStyle = if (isBold) Typeface.BOLD else Typeface.NORMAL
            val chosenTypeface = if (selectedFontChoice == FontChoice.DEFAULT) {
                root.typeface ?: Typeface.DEFAULT
            } else {
                selectedFontChoice.typeface
            }
            root.setTypeface(chosenTypeface, targetStyle)
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyTypographyRecursively(root.getChildAt(i))
            }
        }
    }

    private fun View.findParentWithTag(targetTag: String): View? {
        var p = parent as? View
        while (p != null) {
            if (p.tag == targetTag) return p
            p = p.parent as? View
        }
        return null
    }

    private fun ensureColorAndFontTabInSettings() {
        loadCustomColorsAndFontsFromPrefs()
        val settingsPanel = v<ViewGroup>("layoutSettingsPanel") ?: return
        if (settingsPanel.findViewWithTag<View>("color_studio_block") != null) {
            syncColorAndFontTabUi()
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

        val block = LinearLayout(this).apply {
            tag = "color_studio_block"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        val headerBar = LinearLayout(this).apply {
            tag = "color_studio_header"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val headerTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvHeaderTitle = TextView(this).apply {
            tag = "color_studio_title"
            text = "🎨 KOLORY I CZCIONKI"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }

        val tvHeaderSub = TextView(this).apply {
            tag = "color_studio_summary"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        val tvHeaderArrow = TextView(this).apply {
            tag = "color_studio_arrow"
            text = if (isColorTabExpanded) "▲" else "▼"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }

        headerTextCol.addView(tvHeaderTitle)
        headerTextCol.addView(tvHeaderSub)
        headerBar.addView(headerTextCol)
        headerBar.addView(tvHeaderArrow)

        val contentBox = LinearLayout(this).apply {
            tag = "color_studio_content"
            orientation = LinearLayout.VERTICAL
            visibility = if (isColorTabExpanded) View.VISIBLE else View.GONE
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        val tvSlotLabel = TextView(this).apply {
            tag = "color_slot_label"
            text = "1. Wybierz element koloru:"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }
        contentBox.addView(tvSlotLabel)

        val slotsGrid = LinearLayout(this).apply {
            tag = "color_slots_grid"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        ColorTargetSlot.entries.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(38f)
                ).apply {
                    bottomMargin = dp(6f)
                }
            }
            pair.forEachIndexed { idx, slot ->
                val btn = Button(this).apply {
                    tag = "slot_btn_${slot.name}"
                    text = slot.shortLabel
                    textSize = 11f
                    isAllCaps = false
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(6f), 0, dp(6f), 0)
                    layoutParams = LinearLayout.LayoutParams(0, dp(38f), 1f).apply {
                        if (idx == 0) marginEnd = dp(3f) else marginStart = dp(3f)
                    }
                    setOnClickListener {
                        selectedColorSlot = slot
                        syncColorAndFontTabUi()
                    }
                }
                row.addView(btn)
            }
            slotsGrid.addView(row)
        }
        contentBox.addView(slotsGrid)

        val tvPaletteLabel = TextView(this).apply {
            tag = "color_palette_label"
            text = "2. Paleta kolorów (24 kolory):"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
                bottomMargin = dp(6f)
            }
        }
        contentBox.addView(tvPaletteLabel)

        val paletteContainer = LinearLayout(this).apply {
            tag = "color_palette_grid"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        richColorPalette.chunked(4).forEach { rowSwatches ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 4f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(36f)
                ).apply {
                    bottomMargin = dp(5f)
                }
            }
            rowSwatches.forEachIndexed { idx, swatch ->
                val btnSwatch = Button(this).apply {
                    tag = "swatch_${swatch.name}"
                    text = if (swatch.hex.isEmpty()) "Auto" else swatch.name
                    textSize = 10f
                    isAllCaps = false
                    setPadding(dp(2f), 0, dp(2f), 0)
                    layoutParams = LinearLayout.LayoutParams(0, dp(36f), 1f).apply {
                        if (idx > 0) marginStart = dp(4f)
                    }
                    setOnClickListener {
                        saveCustomColor(selectedColorSlot, swatch.hex.ifEmpty { null })
                        applyThemeNow()
                        appendLog(
                            "Kolor [${selectedColorSlot.shortLabel}]: ${if (swatch.hex.isEmpty()) "domyślny" else "${swatch.name} (${swatch.hex})"}"
                        )
                    }
                }
                row.addView(btnSwatch)
            }
            paletteContainer.addView(row)
        }
        contentBox.addView(paletteContainer)

        val btnCustomHex = Button(this).apply {
            tag = "btn_custom_hex_color"
            text = "✍️ WPISZ WŁASNY KOD KOLORU (#RRGGBB)"
            textSize = 11f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40f)
            ).apply {
                topMargin = dp(4f)
            }
            setOnClickListener { showCustomHexColorDialog(selectedColorSlot) }
        }
        contentBox.addView(btnCustomHex)

        val tvFontLabel = TextView(this).apply {
            tag = "font_section_label"
            text = "3. Krój czcionki:"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12f)
                bottomMargin = dp(6f)
            }
        }
        contentBox.addView(tvFontLabel)

        val fontRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 4f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(38f)
            )
        }
        FontChoice.entries.forEachIndexed { idx, fc ->
            val btnFont = Button(this).apply {
                tag = "font_btn_${fc.name}"
                text = when (fc) {
                    FontChoice.DEFAULT -> "Auto"
                    FontChoice.SANS -> "Sans"
                    FontChoice.SERIF -> "Serif"
                    FontChoice.MONO -> "Mono"
                }
                textSize = 11f
                isAllCaps = false
                typeface = fc.typeface
                setPadding(dp(2f), 0, dp(2f), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(38f), 1f).apply {
                    if (idx > 0) marginStart = dp(4f)
                }
                setOnClickListener {
                    selectedFontChoice = fc
                    saveFontSettingsToPrefs()
                    applyThemeNow()
                    appendLog("Krój czcionki: ${fc.label}")
                }
            }
            fontRow.addView(btnFont)
        }
        contentBox.addView(fontRow)

        val tvScaleLabel = TextView(this).apply {
            tag = "font_scale_label"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10f)
                bottomMargin = dp(4f)
            }
        }
        contentBox.addView(tvScaleLabel)

        val seekScale = SeekBar(this).apply {
            tag = "seek_font_scale"
            max = 50
            progress = ((fontScaleMultiplier - 0.85f) * 100f).toInt().coerceIn(0, 50)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(26f)
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    fontScaleMultiplier = (0.85f + (progress / 100f)).coerceIn(0.85f, 1.35f)
                    syncColorAndFontTabUi(updateSlider = false)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    saveFontSettingsToPrefs()
                    applyThemeNow()
                }
            })
        }
        contentBox.addView(seekScale)

        val fontActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40f)
            ).apply {
                topMargin = dp(8f)
            }
        }

        val btnToggleBold = Button(this).apply {
            tag = "btn_toggle_bold_text"
            textSize = 11f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f).apply {
                marginEnd = dp(4f)
            }
            setOnClickListener {
                forceBoldValues = !forceBoldValues
                saveFontSettingsToPrefs()
                applyThemeNow()
                appendLog("Pogrubienie tekstu: ${if (forceBoldValues) "WŁ" else "WYŁ"}")
            }
        }

        val btnResetAll = Button(this).apply {
            tag = "btn_reset_all_colors_fonts"
            text = "♻️ RESET WSZYSTKIEGO"
            textSize = 11f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f).apply {
                marginStart = dp(4f)
            }
            setOnClickListener {
                resetAllCustomColorsAndFonts()
                applyThemeNow()
                appendLog("Przywrócono domyślne kolory i czcionki.")
            }
        }

        fontActionsRow.addView(btnToggleBold)
        fontActionsRow.addView(btnResetAll)
        contentBox.addView(fontActionsRow)

        headerBar.setOnClickListener {
            isColorTabExpanded = !isColorTabExpanded
            tvHeaderArrow.text = if (isColorTabExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(contentBox, isColorTabExpanded)
            if (isColorTabExpanded) {
                syncColorAndFontTabUi()
            }
        }

        block.addView(headerBar)
        block.addView(contentBox)
        settingsPanel.addView(block, 0)

        syncColorAndFontTabUi()
    }

    private fun syncColorAndFontTabUi(updateSlider: Boolean = true) {
        val block = v<ViewGroup>("layoutSettingsPanel")
            ?.findViewWithTag<LinearLayout>("color_studio_block") ?: return
        val dark = isDarkThemeActive()
        val configuredCount = customColors.values.count { !it.isNullOrBlank() }
        val activeSlotHex = customColors[selectedColorSlot] ?: "Domyślny"
        val scalePct = (fontScaleMultiplier * 100f).roundToInt()

        styleBlueSettingsTab(block.findViewWithTag<LinearLayout>("color_studio_header"), dark)
        applyTintedRoundedSurface(
            target = block.findViewWithTag<LinearLayout>("color_studio_content"),
            fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#111827" else "#FFFFFF"),
            strokeHex = if (dark) "#293548" else "#E2E8F0",
            radiusDp = 14f,
            strokeWidthDp = 1f
        )

        block.findViewWithTag<TextView>("color_studio_summary")?.text =
            "Kolory: $configuredCount/${ColorTargetSlot.entries.size} · Czcionka: ${selectedFontChoice.label} ($scalePct%)"
        block.findViewWithTag<TextView>("color_studio_arrow")?.text =
            if (isColorTabExpanded) "▲" else "▼"

        val primaryText = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        block.findViewWithTag<TextView>("color_slot_label")?.setTextColor(primaryText)
        block.findViewWithTag<TextView>("color_palette_label")?.apply {
            text = "2. Kolor dla „${selectedColorSlot.title}” ($activeSlotHex):"
            setTextColor(primaryText)
        }
        block.findViewWithTag<TextView>("font_section_label")?.setTextColor(primaryText)
        block.findViewWithTag<TextView>("font_scale_label")?.apply {
            text = "4. Rozmiar czcionki: $scalePct%"
            setTextColor(primaryText)
        }

        val activeAccent = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        ColorTargetSlot.entries.forEach { slot ->
            block.findViewWithTag<Button>("slot_btn_${slot.name}")?.apply {
                val isSel = slot == selectedColorSlot
                val slotCustom = customColors[slot]
                text = if (slotCustom != null) "${slot.shortLabel} •" else slot.shortLabel
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (isSel) activeAccent else inactiveBg,
                    strokeHex = if (isSel) activeAccent else inactiveBorder,
                    radiusDp = 10f,
                    strokeWidthDp = 1f
                )
                setTextColor(if (isSel) Color.WHITE else inactiveText)
            }
        }

        val currentSlotVal = customColors[selectedColorSlot].orEmpty()
        richColorPalette.forEach { swatch ->
            block.findViewWithTag<Button>("swatch_${swatch.name}")?.apply {
                val isSelectedSwatch = currentSlotVal.equals(swatch.hex, ignoreCase = true)
                if (swatch.hex.isEmpty()) {
                    applyTintedRoundedSurface(
                        target = this,
                        fillHex = inactiveBg,
                        strokeHex = if (isSelectedSwatch) activeAccent else inactiveBorder,
                        radiusDp = 8f,
                        strokeWidthDp = if (isSelectedSwatch) 2f else 1f
                    )
                    setTextColor(inactiveText)
                } else {
                    val light = isHexLightColor(swatch.hex)
                    applyTintedRoundedSurface(
                        target = this,
                        fillHex = swatch.hex,
                        strokeHex = if (isSelectedSwatch) "#FFFFFF" else "#475569",
                        radiusDp = 8f,
                        strokeWidthDp = if (isSelectedSwatch) 2.5f else 1f
                    )
                    setTextColor(if (light) Color.parseColor("#0F172A") else Color.WHITE)
                }
            }
        }

        FontChoice.entries.forEach { fc ->
            block.findViewWithTag<Button>("font_btn_${fc.name}")?.apply {
                val isSel = fc == selectedFontChoice
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (isSel) activeAccent else inactiveBg,
                    strokeHex = if (isSel) activeAccent else inactiveBorder,
                    radiusDp = 10f,
                    strokeWidthDp = 1f
                )
                setTextColor(if (isSel) Color.WHITE else inactiveText)
            }
        }

        block.findViewWithTag<SeekBar>("seek_font_scale")?.apply {
            if (updateSlider) {
                progress = ((fontScaleMultiplier - 0.85f) * 100f).toInt().coerceIn(0, 50)
            }
            styleBrightGreenSeekBar(this, dark)
        }

        block.findViewWithTag<Button>("btn_toggle_bold_text")?.apply {
            text = if (forceBoldValues) "🅱️ POGRUBIENIE: WŁ" else "🅱️ POGRUBIENIE: WYŁ"
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (forceBoldValues) activeAccent else inactiveBg,
                strokeHex = if (forceBoldValues) activeAccent else inactiveBorder,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(if (forceBoldValues) Color.WHITE else inactiveText)
        }

        listOf("btn_custom_hex_color", "btn_reset_all_colors_fonts").forEach { tag ->
            block.findViewWithTag<Button>(tag)?.apply {
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = inactiveBg,
                    strokeHex = inactiveBorder,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                setTextColor(inactiveText)
            }
        }
    }

    private fun installCrashHandlerAndCheckPrevious() {
        val crashPrefs = getSharedPreferences(CRASH_PREFS_NAME, Context.MODE_PRIVATE)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = Log.getStackTraceString(throwable)
                crashPrefs.edit().putString(KEY_LAST_CRASH, trace).commit()
            }
            if (previousHandler != null) {
                runCatching { previousHandler.uncaughtException(thread, throwable) }
            }
            Process.killProcess(Process.myPid())
        }
    }

    private fun renderSavedCrashIfPresent(): Boolean {
        val crashPrefs = getSharedPreferences(CRASH_PREFS_NAME, Context.MODE_PRIVATE)
        val savedTrace = crashPrefs.getString(KEY_LAST_CRASH, null)?.takeIf { it.isNotBlank() }
            ?: return false
        crashPrefs.edit().remove(KEY_LAST_CRASH).commit()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(36, 64, 36, 48)
        }
        val title = TextView(this).apply {
            text = "Wykryto wyjątek przy starcie aplikacji:"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#F87171"))
        }
        val body = TextView(this).apply {
            text = savedTrace
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextIsSelectable(true)
            setPadding(0, 24, 0, 0)
        }
        root.addView(title)
        root.addView(body)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F17"))
            addView(root)
        })
        return true
    }

    private fun recordElmRttSample(rttMs: Long) {
        val safeRtt = rttMs.coerceAtLeast(1L)
        lastElmRttMs = safeRtt
        maxElmRttMs = maxOf(maxElmRttMs ?: safeRtt, safeRtt)
        synchronized(elmRttHistory) {
            if (elmRttHistory.size >= 60) {
                elmRttHistory.removeFirst()
            }
            elmRttHistory.addLast(safeRtt)
        }
    }

    private fun getAverageElmRttMs(): Long? {
        synchronized(elmRttHistory) {
            if (elmRttHistory.isEmpty()) return null
            return elmRttHistory.average().toLong()
        }
    }

    private fun getElmStabilityPercent(): Double? {
        val total = elmOkCount + elmErrCount
        if (total <= 0) return null
        return (elmOkCount.toDouble() / total.toDouble()) * 100.0
    }

    private fun roundTenths(value: Double): Double = (value * 10.0).roundToInt() / 10.0

    private fun getVoltageOffsetV(): Double = roundTenths(voltageOffsetV).coerceIn(-3.0, 3.0)

    private fun setVoltageOffsetV(offsetV: Double) {
        val clamped = roundTenths(offsetV).coerceIn(-3.0, 3.0)
        voltageOffsetV = clamped
        prefs.edit().putFloat(PREF_VOLTAGE_OFFSET_V, clamped.toFloat()).apply()
        lastRawVoltageV?.let { raw ->
            val calibrated = applyVoltageCalibration(raw)
            lastVoltageV = calibrated
            if (calibrated != null && calibrated > 4.0) {
                minCrankVoltageV = minOf(minCrankVoltageV ?: calibrated, calibrated)
            }
        }
    }

    private fun applyVoltageCalibration(rawVoltageV: Double?): Double? {
        val raw = rawVoltageV ?: return null
        return roundTenths(raw + getVoltageOffsetV())
    }

    private fun formatVoltageOffsetLabel(offset: Double): String {
        val sign = if (offset > 0.0) "+" else ""
        return "$sign${"%.1f".format(Locale.US, offset).replace('.', ',')} V"
    }

    private fun refreshLiveVoltageViewsAfterCalibration() {
        val volt = lastVoltageV
        v<TextView>("tvVoltageValue")?.text =
            volt?.let { "%.1f".format(Locale.US, it).replace('.', ',') } ?: "—"
        v<TextView>("tvMinCrankVoltage")?.text =
            "🔋 Min. napięcie rozruchu: ${minCrankVoltageV?.let { "${"%.1f".format(Locale.US, it).replace('.', ',')} V" } ?: "— V"}"
        if (volt != null) {
            pushChartSample(ChartMetric.VOLTAGE, volt.toFloat())
        }
        syncElmInterfaceSectionUi()
        notifierAndExport.updateLiveConnectionNotification(
            connected = isConnected,
            deviceLabel = selectedDeviceName ?: selectedDeviceAddress ?: "ELM327",
            speedKmh = smoothSpeedKmh.toInt(),
            tripDistanceKm = tripController.tripDistanceKm,
            sootPercent = lastSootPercent,
            regenProgress = if (isDpfRegenActive) computeRegenProgress(lastSootPercent) else null
        )
    }

    private fun ensureVoltageCalibrationInSettings() {
        val alertsContainer = v<ViewGroup>("layoutObdAlertsGroupContent")
            ?: v<ViewGroup>("layoutSettingsPanel")
            ?: return
        if (alertsContainer.findViewWithTag<View>("voltage_calibration_block") != null) {
            syncVoltageCalibrationUi()
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt().coerceAtLeast(1)

        val block = LinearLayout(this).apply {
            tag = "voltage_calibration_block"
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        val tvTitle = TextView(this).apply {
            tag = "voltage_calibration_title"
            text = "🔋 Korekta napięcia (AT RV)"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }

        val tvInfo = TextView(this).apply {
            tag = "voltage_calibration_info"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3f)
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42f)
            ).apply {
                topMargin = dp(8f)
            }
        }

        fun applyStep(deltaV: Double) {
            setVoltageOffsetV(getVoltageOffsetV() + deltaV)
            syncVoltageCalibrationUi()
            refreshLiveVoltageViewsAfterCalibration()
            appendLog("Korekta napięcia: ${formatVoltageOffsetLabel(getVoltageOffsetV())}")
        }

        val btnMinus = Button(this).apply {
            tag = "btn_volt_offset_minus"
            text = "-0,1 V"
            textSize = 12f
            isAllCaps = false
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(6f), 0, dp(6f), 0)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                marginEnd = dp(4f)
            }
            setOnClickListener { applyStep(-0.1) }
        }

        val btnReset = Button(this).apply {
            tag = "btn_volt_offset_reset"
            text = "0,0 V"
            textSize = 12f
            isAllCaps = false
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(6f), 0, dp(6f), 0)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            }
            setOnClickListener {
                setVoltageOffsetV(0.0)
                syncVoltageCalibrationUi()
                refreshLiveVoltageViewsAfterCalibration()
                appendLog("Zresetowano korektę napięcia (0,0 V).")
            }
        }

        val btnPlus = Button(this).apply {
            tag = "btn_volt_offset_plus"
            text = "+0,1 V"
            textSize = 12f
            isAllCaps = false
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(6f), 0, dp(6f), 0)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                marginStart = dp(4f)
            }
            setOnClickListener { applyStep(0.1) }
        }

        btnRow.addView(btnMinus)
        btnRow.addView(btnReset)
        btnRow.addView(btnPlus)

        block.addView(tvTitle)
        block.addView(tvInfo)
        block.addView(btnRow)
        alertsContainer.addView(block)

        syncVoltageCalibrationUi()
    }

    private fun syncVoltageCalibrationUi() {
        val root = v<ViewGroup>("layoutObdAlertsGroupContent") ?: v<ViewGroup>("layoutSettingsPanel")
        val block = root?.findViewWithTag<LinearLayout>("voltage_calibration_block") ?: return
        val dark = isDarkThemeActive()
        val offset = getVoltageOffsetV()
        val offsetLabel = formatVoltageOffsetLabel(offset)

        applyTintedRoundedSurface(
            target = block,
            fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#111827" else "#FFFFFF"),
            strokeHex = if (dark) "#293548" else "#E2E8F0",
            radiusDp = 14f,
            strokeWidthDp = 1f
        )

        val titleColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val subColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))
        val activeBlue = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        block.findViewWithTag<TextView>("voltage_calibration_title")?.setTextColor(titleColor)

        val previewPart = lastRawVoltageV?.let { raw ->
            val cal = applyVoltageCalibration(raw) ?: raw
            " · Surowe: ${"%.1f".format(Locale.US, raw).replace('.', ',')} V → Po korekcie: ${"%.1f".format(Locale.US, cal).replace('.', ',')} V"
        }.orEmpty()

        block.findViewWithTag<TextView>("voltage_calibration_info")?.apply {
            text = "Korekta: $offsetLabel$previewPart"
            setTextColor(subColor)
        }

        val isZero = abs(offset) < 0.05
        listOf(
            "btn_volt_offset_minus" to false,
            "btn_volt_offset_reset" to isZero,
            "btn_volt_offset_plus" to false
        ).forEach { (tagName, highlight) ->
            block.findViewWithTag<Button>(tagName)?.apply {
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (highlight) activeBlue else inactiveBg,
                    strokeHex = if (highlight) activeBlue else inactiveBorder,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                setTextColor(if (highlight) Color.WHITE else inactiveText)
            }
        }
    }

    private fun setKeepScreenOn(keepOn: Boolean) {
        runCatching {
            val applyFlag = {
                if (!isFinishing && !isDestroyed) {
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                applyFlag()
            } else {
                runOnUiThread(applyFlag)
            }
        }
    }

    private fun getSystemBrightnessPct(): Int {
        val sysVal = runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull() ?: 180
        return ((sysVal / 255f) * 100f).toInt().coerceIn(25, 100)
    }

    private fun applyWindowBrightness(pct: Int) {
        runCatching {
            if (isFinishing || isDestroyed) return
            val clamped = pct.coerceIn(5, 100)
            screenBrightnessPct = clamped
            val attrs = window.attributes
            attrs.screenBrightness = (clamped / 100f).coerceIn(0.05f, 1.0f)
            window.attributes = attrs
        }
    }

    private fun toggleNightBrightnessMode() {
        if (!nightDimEnabled) {
            if (screenBrightnessPct > 20) {
                previousBrightnessBeforeNight = screenBrightnessPct
            }
            nightDimEnabled = true
            applyWindowBrightness(12)
        } else {
            nightDimEnabled = false
            applyWindowBrightness(previousBrightnessBeforeNight.coerceIn(25, 100))
        }
        savePreferences()
        syncBrightnessSectionUi()
    }

    private fun ensureBrightnessSectionInSettings() {
        val settingsPanel = v<ViewGroup>("layoutSettingsPanel") ?: return
        if (settingsPanel.findViewWithTag<View>("brightness_settings_block") != null) {
            syncBrightnessSectionUi()
            ensureVoltageCalibrationInSettings()
            ensureElmInterfaceSectionInSettings()
            ensureColorAndFontTabInSettings()
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()

        val block = LinearLayout(this).apply {
            tag = "brightness_settings_block"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        val headerBar = LinearLayout(this).apply {
            tag = "brightness_header_bar"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvTitle = TextView(this).apply {
            tag = "brightness_header_title"
            text = "☀️ JASNOŚĆ EKRANU"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }

        val tvSummary = TextView(this).apply {
            tag = "brightness_header_summary"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        val tvArrow = TextView(this).apply {
            tag = "brightness_header_arrow"
            text = if (isBrightnessGroupExpanded) "▲" else "▼"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }

        titleCol.addView(tvTitle)
        titleCol.addView(tvSummary)
        headerBar.addView(titleCol)
        headerBar.addView(tvArrow)

        val contentBox = LinearLayout(this).apply {
            tag = "brightness_content_box"
            orientation = LinearLayout.VERTICAL
            visibility = if (isBrightnessGroupExpanded) View.VISIBLE else View.GONE
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42f)
            )
        }

        val btnNight = Button(this).apply {
            tag = "btn_brightness_night"
            text = "🌙 TRYB NOCNY"
            textSize = 11.5f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(8f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                rightMargin = dp(4f)
            }
            setOnClickListener { toggleNightBrightnessMode() }
        }

        val btnDay85 = Button(this).apply {
            tag = "btn_brightness_day_reset"
            text = "☀️ DZIENNY 85%"
            textSize = 11.5f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(8f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                leftMargin = dp(4f)
            }
            setOnClickListener {
                nightDimEnabled = false
                previousBrightnessBeforeNight = 85
                applyWindowBrightness(85)
                savePreferences()
                syncBrightnessSectionUi()
            }
        }

        btnRow.addView(btnNight)
        btnRow.addView(btnDay85)

        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10f)
                bottomMargin = dp(4f)
            }
        }

        val tvSliderLabel = TextView(this).apply {
            tag = "brightness_slider_label"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvSliderHint = TextView(this).apply {
            tag = "brightness_slider_hint"
            text = "Nocny: 12%"
            textSize = 11.5f
        }

        labelRow.addView(tvSliderLabel)
        labelRow.addView(tvSliderHint)

        val seekBrightness = SeekBar(this).apply {
            tag = "seek_brightness_custom"
            max = 95
            progress = (screenBrightnessPct - 5).coerceIn(0, 95)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(26f)
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val target = (5 + progress).coerceIn(5, 100)
                    if (fromUser && nightDimEnabled && target > 20) {
                        nightDimEnabled = false
                    }
                    applyWindowBrightness(target)
                    syncBrightnessSectionUi(updateSliderProgress = false)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (!nightDimEnabled && screenBrightnessPct > 20) {
                        previousBrightnessBeforeNight = screenBrightnessPct
                    }
                    savePreferences()
                    syncBrightnessSectionUi()
                }
            })
        }

        headerBar.setOnClickListener {
            isBrightnessGroupExpanded = !isBrightnessGroupExpanded
            tvArrow.text = if (isBrightnessGroupExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(contentBox, isBrightnessGroupExpanded)
        }

        contentBox.addView(btnRow)
        contentBox.addView(labelRow)
        contentBox.addView(seekBrightness)

        block.addView(headerBar)
        block.addView(contentBox)

        val obdGroupBtn = v<View>("btnToggleObdAlertsGroup")
        val insertIdx = if (obdGroupBtn != null && obdGroupBtn.parent === settingsPanel) {
            settingsPanel.indexOfChild(obdGroupBtn).coerceAtLeast(0)
        } else {
            settingsPanel.childCount
        }
        settingsPanel.addView(block, insertIdx)

        applyWindowBrightness(screenBrightnessPct)
        syncBrightnessSectionUi()
        ensureVoltageCalibrationInSettings()
        ensureElmInterfaceSectionInSettings()
        ensureColorAndFontTabInSettings()
    }

    private fun syncBrightnessSectionUi(updateSliderProgress: Boolean = true) {
        val block = v<ViewGroup>("layoutSettingsPanel")
            ?.findViewWithTag<LinearLayout>("brightness_settings_block") ?: return

        val dark = isDarkThemeActive()
        val activeBlue = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")
        val primaryText = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val secondaryText = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))

        val headerBar = block.findViewWithTag<LinearLayout>("brightness_header_bar")
        styleBlueSettingsTab(headerBar, dark)

        val contentBox = block.findViewWithTag<LinearLayout>("brightness_content_box")
        applyTintedRoundedSurface(
            target = contentBox,
            fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#111827" else "#FFFFFF"),
            strokeHex = if (dark) "#293548" else "#E2E8F0",
            radiusDp = 14f,
            strokeWidthDp = 1f
        )

        block.findViewWithTag<TextView>("brightness_header_summary")?.apply {
            text = "Jasność: $screenBrightnessPct% · Tryb nocny: ${if (nightDimEnabled) "WŁ" else "WYŁ"}"
        }
        block.findViewWithTag<TextView>("brightness_header_arrow")?.text =
            if (isBrightnessGroupExpanded) "▲" else "▼"

        block.findViewWithTag<TextView>("brightness_slider_label")?.apply {
            text = "Jasność ekranu: $screenBrightnessPct%"
            setTextColor(primaryText)
        }
        block.findViewWithTag<TextView>("brightness_slider_hint")?.setTextColor(secondaryText)

        block.findViewWithTag<Button>("btn_brightness_night")?.apply {
            text = if (nightDimEnabled) "🌙 NOCNY: WŁ" else "🌙 TRYB NOCNY"
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (nightDimEnabled) activeBlue else inactiveBg,
                strokeHex = if (nightDimEnabled) activeBlue else inactiveBorder,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(if (nightDimEnabled) Color.WHITE else inactiveText)
        }

        block.findViewWithTag<Button>("btn_brightness_day_reset")?.apply {
            val is85 = !nightDimEnabled && screenBrightnessPct == 85
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (is85) activeBlue else inactiveBg,
                strokeHex = if (is85) activeBlue else inactiveBorder,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(if (is85) Color.WHITE else inactiveText)
        }

        block.findViewWithTag<SeekBar>("seek_brightness_custom")?.apply {
            if (updateSliderProgress) {
                progress = (screenBrightnessPct - 5).coerceIn(0, 95)
            }
            styleBrightGreenSeekBar(this, dark)
        }
    }

    private fun styleElmMetricBar(
        bar: ProgressBar,
        percent: Int,
        fillHex: String,
        dark: Boolean
    ) {
        val density = resources.displayMetrics.density
        val clamped = percent.coerceIn(0, 100)
        val heightPx = (12f * density).toInt().coerceAtLeast(10)
        val lp = bar.layoutParams
        if (lp != null && lp.height != heightPx) {
            lp.height = heightPx
            bar.layoutParams = lp
        }

        val radiusPx = heightPx / 2f
        val trackHex = if (dark) "#1E293B" else "#F1F5F9"
        val borderHex = if (dark) "#334155" else "#E2E8F0"
        val finalFillHex = customColors[ColorTargetSlot.PROGRESS_BAR] ?: fillHex

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(trackHex))
            setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(borderHex))
        }
        val fg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(finalFillHex))
        }
        val clip = ClipDrawable(fg, Gravity.START, ClipDrawable.HORIZONTAL)
        val layer = LayerDrawable(arrayOf(bg, clip)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        bar.progressTintList = null
        bar.progressBackgroundTintList = null
        bar.background = null
        bar.progressDrawable = layer
        applyProgressBarLevel(bar, clamped)
    }

    private fun ensureElmInterfaceSectionInSettings() {
        val settingsPanel = v<ViewGroup>("layoutSettingsPanel") ?: return
        if (settingsPanel.findViewWithTag<View>("elm_interface_block") != null) {
            syncElmInterfaceSectionUi()
            return
        }

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()

        val block = LinearLayout(this).apply {
            tag = "elm_interface_block"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }

        val headerBar = LinearLayout(this).apply {
            tag = "elm_header_bar"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvTitle = TextView(this).apply {
            tag = "elm_header_title"
            text = "🔌 INTERFEJS ELM327"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }

        val tvSummary = TextView(this).apply {
            tag = "elm_header_summary"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2f)
            }
        }

        val tvArrow = TextView(this).apply {
            tag = "elm_header_arrow"
            text = if (isElmInterfaceGroupExpanded) "▲" else "▼"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }

        titleCol.addView(tvTitle)
        titleCol.addView(tvSummary)
        headerBar.addView(titleCol)
        headerBar.addView(tvArrow)

        val contentBox = LinearLayout(this).apply {
            tag = "elm_content_box"
            orientation = LinearLayout.VERTICAL
            visibility = if (isElmInterfaceGroupExpanded) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
            }
        }

        val metricsCard = LinearLayout(this).apply {
            tag = "elm_metrics_card"
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun addMetricRow(labelTag: String, barTag: String, topGapDp: Float) {
            val tv = TextView(this).apply {
                tag = labelTag
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(topGapDp)
                }
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                tag = barTag
                max = 100
                progress = 0
                isIndeterminate = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(12f)
                ).apply {
                    topMargin = dp(4f)
                }
            }
            metricsCard.addView(tv)
            metricsCard.addView(bar)
        }

        addMetricRow("elm_bar_signal_label", "elm_bar_signal", 0f)
        addMetricRow("elm_bar_rtt_label", "elm_bar_rtt", 8f)
        addMetricRow("elm_bar_volt_label", "elm_bar_volt", 8f)

        val tvCountersAndAdapter = TextView(this).apply {
            tag = "elm_metric_adapter"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
            }
        }
        metricsCard.addView(tvCountersAndAdapter)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42f)
            ).apply {
                topMargin = dp(8f)
            }
        }

        val btnTestLatency = Button(this).apply {
            tag = "btn_elm_test_rtt"
            text = "⚡ TEST RTT (010C)"
            textSize = 11.5f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(8f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                rightMargin = dp(4f)
            }
            setOnClickListener {
                if (!isConnected) {
                    appendLog("Brak połączenia ELM327 do testu RTT.")
                    return@setOnClickListener
                }
                uiScope.launch {
                    busMutex.withLock {
                        val t0 = SystemClock.elapsedRealtime()
                        val resp = withContext(Dispatchers.IO) {
                            ensureEngineHeaderActive()
                            sendCommandAndRead("010C", 250L, flushBefore = true)
                        }
                        val rtt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                        recordElmRttSample(rtt)
                        syncElmInterfaceSectionUi()
                        appendLog("Test RTT (010C): ${rtt} ms | Odpowiedź: $resp")
                    }
                }
            }
        }

        val btnReinit = Button(this).apply {
            tag = "btn_elm_reinit"
            text = "🔄 REINICJALIZACJA"
            textSize = 11.5f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(8f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).apply {
                leftMargin = dp(4f)
            }
            setOnClickListener {
                if (!isConnected) {
                    appendLog("Brak połączenia ELM327 do reinicjalizacji.")
                    return@setOnClickListener
                }
                uiScope.launch {
                    busMutex.withLock {
                        withContext(Dispatchers.IO) {
                            initElm327Sequence()
                        }
                        syncElmInterfaceSectionUi()
                        appendLog("Wykonano ponowną inicjalizację ELM327.")
                    }
                }
            }
        }

        val btnResetCounters = Button(this).apply {
            tag = "btn_elm_reset_stats"
            text = "🧹 ZERUJ STATYSTYKI ŁĄCZA"
            textSize = 11.5f
            isAllCaps = true
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            setPadding(dp(8f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42f)
            ).apply {
                topMargin = dp(6f)
            }
            setOnClickListener {
                elmOkCount = 0
                elmErrCount = 0
                elmTimeoutCount = 0
                elmReconnectCount = 0
                lastElmRttMs = null
                maxElmRttMs = null
                synchronized(elmRttHistory) { elmRttHistory.clear() }
                elmSessionStartMs = if (isConnected) SystemClock.elapsedRealtime() else null
                syncElmInterfaceSectionUi()
                appendLog("Wyzerowano liczniki diagnostyczne interfejsu ELM327.")
            }
        }

        headerBar.setOnClickListener {
            isElmInterfaceGroupExpanded = !isElmInterfaceGroupExpanded
            tvArrow.text = if (isElmInterfaceGroupExpanded) "▲" else "▼"
            DiagUiHelpers.setPanelVisibilityAnimated(contentBox, isElmInterfaceGroupExpanded)
            if (isElmInterfaceGroupExpanded) {
                syncElmInterfaceSectionUi()
            }
        }

        btnRow.addView(btnTestLatency)
        btnRow.addView(btnReinit)
        contentBox.addView(metricsCard)
        contentBox.addView(btnRow)
        contentBox.addView(btnResetCounters)

        block.addView(headerBar)
        block.addView(contentBox)
        settingsPanel.addView(block)

        syncElmInterfaceSectionUi()
    }

    private fun syncElmInterfaceSectionUi() {
        val block = v<ViewGroup>("layoutSettingsPanel")
            ?.findViewWithTag<LinearLayout>("elm_interface_block") ?: return

        val dark = isDarkThemeActive()
        val headerBar = block.findViewWithTag<LinearLayout>("elm_header_bar")
        styleBlueSettingsTab(headerBar, dark)

        val totalSamples = elmOkCount + elmErrCount
        val stabilityPct = getElmStabilityPercent()
        val avgRtt = getAverageElmRttMs()

        val rttPart = lastElmRttMs?.let { "$it ms" } ?: "— ms"
        val stabilityPart = if (stabilityPct != null && totalSamples > 0) {
            "${"%.1f".format(Locale.getDefault(), stabilityPct).replace('.', ',')}% ($elmOkCount/$totalSamples)"
        } else {
            "— (0/0)"
        }

        block.findViewWithTag<TextView>("elm_header_summary")?.apply {
            text = "RTT: $rttPart · Stabilność: $stabilityPart"
        }
        block.findViewWithTag<TextView>("elm_header_arrow")?.text =
            if (isElmInterfaceGroupExpanded) "▲" else "▼"

        val metricsCard = block.findViewWithTag<LinearLayout>("elm_metrics_card")
        applyTintedRoundedSurface(
            target = metricsCard,
            fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#111827" else "#FFFFFF"),
            strokeHex = if (dark) "#293548" else "#E2E8F0",
            radiusDp = 14f,
            strokeWidthDp = 1f
        )

        val primaryText = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val secondaryText = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))
        val inactiveBg = if (dark) "#111827" else "#FFFFFF"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        val signalBarPct = when {
            !isConnected -> 0
            stabilityPct == null -> 35
            else -> stabilityPct.toInt().coerceIn(0, 100)
        }
        val signalColorHex = when {
            !isConnected -> if (dark) "#64748B" else "#94A3B8"
            stabilityPct == null -> if (dark) "#38BDF8" else "#2563EB"
            stabilityPct >= 95.0 -> if (dark) "#4ADE80" else "#16A34A"
            stabilityPct >= 80.0 -> if (dark) "#FBBF24" else "#D97706"
            else -> if (dark) "#F87171" else "#DC2626"
        }
        val signalStateText = when {
            !isConnected -> "Rozłączono"
            stabilityPct == null -> "Brak próbek"
            stabilityPct >= 95.0 -> "Stabilne"
            stabilityPct >= 80.0 -> "Średnie"
            else -> "Słabe"
        }
        block.findViewWithTag<TextView>("elm_bar_signal_label")?.apply {
            text = "📶 Jakość łącza: $signalStateText · $stabilityPart"
            setTextColor(primaryText)
        }
        block.findViewWithTag<ProgressBar>("elm_bar_signal")?.let { bar ->
            styleElmMetricBar(bar, signalBarPct, signalColorHex, dark)
        }

        val rttForBar = (lastElmRttMs ?: avgRtt)
        val rttBarPct = if (isConnected && rttForBar != null) {
            (((600L - rttForBar.coerceIn(20L, 600L)) / 580.0) * 100.0).toInt().coerceIn(5, 100)
        } else {
            0
        }
        val rttColorHex = when {
            !isConnected || rttForBar == null -> if (dark) "#64748B" else "#94A3B8"
            rttForBar <= 160L -> if (dark) "#4ADE80" else "#16A34A"
            rttForBar <= 320L -> if (dark) "#FBBF24" else "#D97706"
            else -> if (dark) "#F87171" else "#DC2626"
        }
        val avgStr = avgRtt?.let { "$it ms" } ?: "— ms"
        val maxStr = maxElmRttMs?.let { "$it ms" } ?: "— ms"
        block.findViewWithTag<TextView>("elm_bar_rtt_label")?.apply {
            text = "⏱️ RTT: teraz $rttPart · śr. $avgStr · max $maxStr"
            setTextColor(primaryText)
        }
        block.findViewWithTag<ProgressBar>("elm_bar_rtt")?.let { bar ->
            styleElmMetricBar(bar, rttBarPct, rttColorHex, dark)
        }

        val voltVal = lastVoltageV
        val voltBarPct = if (voltVal != null) {
            (((voltVal - 11.0) / 4.0) * 100.0).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val voltColorHex = when {
            voltVal == null -> if (dark) "#64748B" else "#94A3B8"
            voltVal >= 13.5 -> if (dark) "#4ADE80" else "#16A34A"
            voltVal >= 12.2 -> if (dark) "#38BDF8" else "#2563EB"
            else -> if (dark) "#F87171" else "#DC2626"
        }
        val voltText = voltVal?.let {
            "${"%.1f".format(Locale.US, it).replace('.', ',')} V"
        } ?: "— V"
        block.findViewWithTag<TextView>("elm_bar_volt_label")?.apply {
            text = "🔋 Zasilanie (AT RV): $voltText"
            setTextColor(primaryText)
        }
        block.findViewWithTag<ProgressBar>("elm_bar_volt")?.let { bar ->
            styleElmMetricBar(bar, voltBarPct, voltColorHex, dark)
        }

        val sessionSec = if (isConnected && elmSessionStartMs != null) {
            ((SystemClock.elapsedRealtime() - elmSessionStartMs!!) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        val sessionText = if (isConnected && elmSessionStartMs != null) {
            notifierAndExport.formatTripDuration(sessionSec)
        } else {
            "—"
        }
        val dev = selectedDeviceName ?: selectedDeviceAddress ?: "brak"
        val fw = elmFirmwareInfo ?: "—"
        val proto = elmProtocolInfo ?: "ISO 15765-4 CAN (500 kbps)"

        block.findViewWithTag<TextView>("elm_metric_adapter")?.apply {
            text = "OK: $elmOkCount · Błędy: $elmErrCount · Timeouty: $elmTimeoutCount · Reconnecty: $elmReconnectCount · Sesja: $sessionText\n" +
                "Adapter: $dev · FW: $fw · $proto · Poll: ${pollIntervalMs} ms"
            setTextColor(secondaryText)
        }

        listOf("btn_elm_test_rtt", "btn_elm_reinit", "btn_elm_reset_stats").forEach { tagName ->
            block.findViewWithTag<Button>(tagName)?.apply {
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = inactiveBg,
                    strokeHex = inactiveBorder,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                setTextColor(inactiveText)
            }
        }
    }

    private inline fun <reified T : View> v(resName: String): T? {
        val id = resources.getIdentifier(resName, "id", packageName)
        if (id == 0) return null
        return findViewById(id) as? T
    }

    private fun isBusyScanner(): Boolean =
        isScanningMultiModules || (::modulesScanner.isInitialized && modulesScanner.isScanningModules) || busMutex.isLocked

    private fun invokeViewMethod(target: View?, methodName: String, vararg args: Any) {
        if (target == null) return
        runCatching {
            val method = target.javaClass.methods.firstOrNull { m ->
                m.name == methodName && m.parameterTypes.size == args.size
            }
            method?.invoke(target, *args)
        }
    }

    private fun updateGaugeVisual(
        gaugeView: View?,
        value: Float,
        minValue: Float,
        maxValue: Float,
        dark: Boolean
    ) {
        if (gaugeView == null) return
        val clamped = value.coerceIn(minValue, maxValue)
        val customAccent = customColors[ColorTargetSlot.GAUGE_ACCENT]

        if (gaugeView is ArcGaugeView) {
            runCatching {
                gaugeView.setDarkMode(dark)
                val isRpm = gaugeView.id == resources.getIdentifier("gaugeRpm", "id", packageName)
                val activeHex = customAccent ?: if (isRpm) {
                    if (dark) "#FBBF24" else "#F59E0B"
                } else {
                    if (dark) "#38BDF8" else "#2563EB"
                }
                gaugeView.configure(
                    min = minValue,
                    max = maxValue,
                    activeHex = activeHex,
                    dangerZone = isRpm && customAccent == null
                )
                gaugeView.setValue(clamped)
                gaugeView.invalidate()
            }
            return
        }

        val pct = if (maxValue > minValue) {
            ((clamped - minValue) / (maxValue - minValue)) * 100f
        } else {
            0f
        }.coerceIn(0f, 100f)

        val needleColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val textColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val trackColor = Color.parseColor(if (dark) "#334155" else "#E2E8F0")

        invokeViewMethod(gaugeView, "setDarkMode", dark)
        invokeViewMethod(gaugeView, "setDarkTheme", dark)
        invokeViewMethod(gaugeView, "setNightMode", dark)
        invokeViewMethod(gaugeView, "setNeedleColor", needleColor)
        invokeViewMethod(gaugeView, "setPointerColor", needleColor)
        invokeViewMethod(gaugeView, "setHandColor", needleColor)
        invokeViewMethod(gaugeView, "setTextColor", textColor)
        invokeViewMethod(gaugeView, "setValueColor", textColor)
        invokeViewMethod(gaugeView, "setTrackColor", trackColor)
        invokeViewMethod(gaugeView, "setRange", minValue, maxValue)
        invokeViewMethod(gaugeView, "setMaxValue", maxValue)
        invokeViewMethod(gaugeView, "setProgress", pct)
        invokeViewMethod(gaugeView, "setValue", clamped, maxValue)
        invokeViewMethod(gaugeView, "setValue", clamped)
        gaugeView.invalidate()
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

    private val requestNotificationsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            appendLog("Uprawnienie powiadomień (POST_NOTIFICATIONS) przyznane.")
            notifierAndExport.updateLiveConnectionNotification(
                connected = isConnected,
                deviceLabel = selectedDeviceName ?: selectedDeviceAddress ?: "ELM327",
                speedKmh = smoothSpeedKmh.toInt(),
                tripDistanceKm = tripController.tripDistanceKm,
                sootPercent = lastSootPercent,
                regenProgress = if (isDpfRegenActive) computeRegenProgress(lastSootPercent) else null
            )
        } else {
            appendLog("Uprawnienie powiadomień (POST_NOTIFICATIONS) odrzucone.")
        }
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                runCatching {
                    requestNotificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (isDpfRegenActive && dpfRegenStartMs != null) {
                val elapsedSec = ((SystemClock.elapsedRealtime() - dpfRegenStartMs!!) / 1000L).coerceAtLeast(0L)
                v<TextView>("tvRegenStatus")?.text =
                    "🔥 Aktywna (${notifierAndExport.formatTripDuration(elapsedSec)})"
            }
            if (isSettingsExpanded && isElmInterfaceGroupExpanded) {
                syncElmInterfaceSectionUi()
            }
            clockHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashHandlerAndCheckPrevious()
        super.onCreate(savedInstanceState)

        if (renderSavedCrashIfPresent()) {
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        logHelper = DiagObdLogHelper(v<TextView>("tvRawLog"))

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        loadPreferences()
        val safeLaunchBrightness = if (nightDimEnabled) {
            12
        } else {
            screenBrightnessPct.coerceIn(35, 100)
        }
        applyWindowBrightness(safeLaunchBrightness)

        notifierAndExport = DiagNotificationsAndExport(
            context = this,
            onLog = { appendLog(it) }
        )
        runCatching { notifierAndExport.createNotificationChannels() }

        sessionSummaryHelper = DiagSessionSummaryHelper(
            context = this,
            isDarkTheme = { isDarkThemeActive() }
        )
        dpfSummaryHelper = DiagDpfSummaryHelper(
            context = this,
            isDarkTheme = { isDarkThemeActive() }
        )
        modulesSummaryHelper = DiagModulesSummaryHelper(
            context = this,
            isDarkTheme = { isDarkThemeActive() }
        )
        engineHealthHelper = DiagEngineHealthHelper(
            context = this,
            isDarkTheme = { isDarkThemeActive() }
        )

        soundController = DiagSoundController(
            context = this,
            prefs = prefs,
            scope = uiScope
        ).apply {
            runCatching {
                loadSettings()
                setVolumePercent(soundVolumePct, updateEnabledFromVolume = false)
                soundVolumePct = soundController.soundVolumePercent
                rebuildToneGenerator()
            }
        }

        tripController = DiagTripController(
            context = this,
            prefs = prefs,
            binding = binding,
            notifierAndExport = notifierAndExport,
            onSoundEvent = { soundController.play(it) },
            onFuel100Sample = { sample -> pushChartSample(ChartMetric.FUEL_100, sample) },
            onFuelHourSample = { sample -> pushChartSample(ChartMetric.FUEL_HOUR, sample) },
            isDarkTheme = { isDarkThemeActive() },
            currentCoolantProvider = { lastCoolantC },
            onLog = { appendLog(it) }
        ).apply {
            dieselMafFuelFactor = this@MainActivity.dieselMafFuelFactor
            runCatching { loadTripHistory() }
        }
        lastAccumulatedTripKmForOil = tripController.tripDistanceKm

        dpfController = DiagDpfController(
            context = this,
            prefs = prefs,
            notifierAndExport = notifierAndExport,
            isDarkTheme = { isDarkThemeActive() }
        ).apply {
            runCatching {
                loadHistory()
                v<LinearLayout>("layoutDpfSectionContent")?.let { attachToGroup(it) }
            }
        }

        modulesScanner = DiagModulesScanner(
            activity = this,
            isConnected = { isConnected },
            sendRawCommand = { cmd, wait -> sendCommandAndRead(cmd, wait, flushBefore = false) },
            isDarkTheme = { isDarkThemeActive() },
            onLog = { appendLog(it) }
        ).apply {
            runCatching { buildModuleCards() }
        }

        val anchorView = v<View>("btnToggleTripSection")
        if (anchorView != null) {
            tileEditor = DiagTileEditor(
                context = this,
                prefs = prefs,
                mainContainer = binding.mainContentContainer,
                anchorBeforeView = anchorView,
                isDarkTheme = { isDarkThemeActive() },
                onLayoutChanged = {
                    normalizeMainTilesGrid()
                    applyThemeAdaptiveTextAndFrames(isDarkThemeActive())
                },
                onLog = { appendLog(it) }
            ).apply {
                runCatching { initAndAttach() }
            }
        }

        val queueTasks = mutableListOf(
            DiagObdQueue.ObdTask("rpm", "010C", 120L, DiagObdQueue.Priority.HIGH, 1),
            DiagObdQueue.ObdTask("speed", "010D", 120L, DiagObdQueue.Priority.HIGH, 1),
            DiagObdQueue.ObdTask("voltage", "AT RV", 140L, DiagObdQueue.Priority.HIGH, 1),
            DiagObdQueue.ObdTask("coolant", "0105", 160L, DiagObdQueue.Priority.HIGH, 2),
            DiagObdQueue.ObdTask("map", "010B", 160L, DiagObdQueue.Priority.HIGH, 2),
            DiagObdQueue.ObdTask("maf", "0110", 160L, DiagObdQueue.Priority.HIGH, 2),

            DiagObdQueue.ObdTask("intake", "010F", 180L, DiagObdQueue.Priority.MEDIUM, 3),
            DiagObdQueue.ObdTask("rail", "0123", 180L, DiagObdQueue.Priority.MEDIUM, 3),
            DiagObdQueue.ObdTask("egr", "012C", 180L, DiagObdQueue.Priority.MEDIUM, 4),
            DiagObdQueue.ObdTask("oil", "015C", 180L, DiagObdQueue.Priority.MEDIUM, 3),

            DiagObdQueue.ObdTask("dpf_soot", "223275", 200L, DiagObdQueue.Priority.MEDIUM, 2),
            DiagObdQueue.ObdTask("dpf_dist_regen", "223277", 200L, DiagObdQueue.Priority.MEDIUM, 2),
            DiagObdQueue.ObdTask("dpf_egt", "22303B", 180L, DiagObdQueue.Priority.MEDIUM, 1),
            DiagObdQueue.ObdTask("dpf_diff_017a", "017A", 220L, DiagObdQueue.Priority.MEDIUM, 1),

            DiagObdQueue.ObdTask("did_1154", "221154", 200L, DiagObdQueue.Priority.MEDIUM, 4),
            DiagObdQueue.ObdTask("did_1155", "221155", 200L, DiagObdQueue.Priority.MEDIUM, 4),
            DiagObdQueue.ObdTask("did_1130", "221130", 200L, DiagObdQueue.Priority.MEDIUM, 5),

            DiagObdQueue.ObdTask("fuel", "012F", 220L, DiagObdQueue.Priority.LOW, 10),
            DiagObdQueue.ObdTask("baro", "0133", 220L, DiagObdQueue.Priority.LOW, 10),
            DiagObdQueue.ObdTask("did_1152", "221152", 200L, DiagObdQueue.Priority.LOW, 10),
            DiagObdQueue.ObdTask("did_1121", "221121", 200L, DiagObdQueue.Priority.LOW, 10),
            DiagObdQueue.ObdTask("did_3201", "223201", 200L, DiagObdQueue.Priority.LOW, 12),
            DiagObdQueue.ObdTask("did_3202", "223202", 200L, DiagObdQueue.Priority.LOW, 12),
            DiagObdQueue.ObdTask("did_3210", "223210", 200L, DiagObdQueue.Priority.LOW, 12),
            DiagObdQueue.ObdTask("did_3220", "223220", 200L, DiagObdQueue.Priority.LOW, 12),
            DiagObdQueue.ObdTask("dpf_since_replace", "223276", 220L, DiagObdQueue.Priority.LOW, 14),
            DiagObdQueue.ObdTask("dpf_interrupted", "223047", 220L, DiagObdQueue.Priority.LOW, 14)
        )
        val existingTaskIds = queueTasks.map { it.id }.toSet()
        extraPolledDidKeys
            .filter { it !in existingTaskIds }
            .forEach { key ->
                val cmd = "22" + key.removePrefix("did_")
                queueTasks.add(
                    DiagObdQueue.ObdTask(key, cmd, 200L, DiagObdQueue.Priority.LOW, 14)
                )
            }

        obdQueue = DiagObdQueue { cmd, wait, flushBefore ->
            sendCommandAndRead(cmd, wait, flushBefore)
        }
        uiScope.launch {
            obdQueue.registerTasks(queueTasks)
        }

        runCatching {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothAdapter = btManager?.adapter
        }

        setupUiInteractions()
        attachDpfScanButton()
        attachObdLogCsvButton()
        normalizeMainTilesGrid()
        applyThemeNow()
        updateSelectedDeviceLabel()
        updateConnectionUi(connected = false, statusLabel = "Nie połączono")
        tripController.updateTripUi()
        tripController.renderTripHistory()
        updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
        updateDpfUi()
        refreshSelectedChartView()

        clockHandler.post(clockRunnable)
        ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant = false)
        applyCustomAppIconToSplash()
        runSplashLoadingAndShowMain()
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized) return
        val safeResumeBrightness = if (nightDimEnabled) {
            12
        } else {
            screenBrightnessPct.coerceIn(35, 100)
        }
        applyWindowBrightness(safeResumeBrightness)
        syncBrightnessSectionUi()
        syncVoltageCalibrationUi()
        syncElmInterfaceSectionUi()
        syncColorAndFontTabUi()
        if (themeMode == ThemeMode.AUTO) {
            applyThemeNow()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!::prefs.isInitialized) return
        updateOilMileageFromTrip()
        saveOilMileagePrefs()
    }

    private fun saveOilMileagePrefs() {
        prefs.edit()
            .putFloat(PREF_OIL_DISTANCE_KM, oilDistanceKm.coerceAtLeast(0.0).toFloat())
            .putInt(PREF_OIL_INTERVAL_KM, oilIntervalKm.coerceIn(5000, 50000))
            .apply()
    }

    private fun updateOilMileageFromTrip() {
        if (!::tripController.isInitialized) return
        val currentTripKm = tripController.tripDistanceKm.coerceAtLeast(0.0)
        val prevTripKm = lastAccumulatedTripKmForOil
        if (prevTripKm == null) {
            lastAccumulatedTripKmForOil = currentTripKm
        } else {
            val deltaKm = if (currentTripKm >= prevTripKm) {
                currentTripKm - prevTripKm
            } else {
                currentTripKm
            }
            lastAccumulatedTripKmForOil = currentTripKm
            if (deltaKm > 0.0) {
                oilDistanceKm = (oilDistanceKm + deltaKm).coerceAtLeast(0.0)
                saveOilMileagePrefs()
            }
        }
        val interval = oilIntervalKm.coerceIn(5000, 50000)
        lastOilLifePct = ((oilDistanceKm / interval.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    private fun showOilMileageDialog() {
        if (!canShowDialog()) return
        val dark = isDarkThemeActive()
        val density = resources.displayMetrics.density
        val pad = (18f * density).toInt()

        val dialogBgColor = Color.parseColor(if (dark) "#111827" else "#FFFFFF")
        val buttonPanelBgColor = Color.parseColor(if (dark) "#0F172A" else "#F8FAFC")
        val fieldBgColor = Color.parseColor(if (dark) "#162032" else "#F8FAFC")
        val borderColor = Color.parseColor(if (dark) "#293548" else "#E2E8F0")
        val titleColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val labelColor = Color.parseColor(if (dark) "#CBD5E1" else "#334155")
        val hintColor = Color.parseColor("#64748B")
        val accentColor = Color.parseColor(customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB"))
        val resetColor = Color.parseColor(if (dark) "#F87171" else "#DC2626")
        val cancelColor = Color.parseColor(if (dark) "#CBD5E1" else "#334155")

        val outerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(dialogBgColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
            }
            clipToOutline = true
        }

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }

        val contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (14f * density).toInt())
        }

        val tvTitle = TextView(this).apply {
            text = "🛢️ Licznik przebiegu oleju"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(titleColor)
        }

        val lblKm = TextView(this).apply {
            text = "Przejechane na oleju (km):"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(labelColor)
            setPadding(0, (14f * density).toInt(), 0, (6f * density).toInt())
        }

        val etKm = EditText(this).apply {
            setText("%.1f".format(Locale.US, oilDistanceKm))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(titleColor)
            setHintTextColor(hintColor)
            textSize = 15f
            setPadding(
                (12f * density).toInt(),
                (10f * density).toInt(),
                (12f * density).toInt(),
                (10f * density).toInt()
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(fieldBgColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
            }
            setSelection(text.length)
        }

        val lblInterval = TextView(this).apply {
            text = "Interwał wymiany oleju (km, np. 15000 lub 30000):"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(labelColor)
            setPadding(0, (14f * density).toInt(), 0, (6f * density).toInt())
        }

        val etInterval = EditText(this).apply {
            setText(oilIntervalKm.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(titleColor)
            setHintTextColor(hintColor)
            textSize = 15f
            setPadding(
                (12f * density).toInt(),
                (10f * density).toInt(),
                (12f * density).toInt(),
                (10f * density).toInt()
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(fieldBgColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
            }
            setSelection(text.length)
        }

        contentContainer.addView(tvTitle)
        contentContainer.addView(lblKm)
        contentContainer.addView(etKm)
        contentContainer.addView(lblInterval)
        contentContainer.addView(etInterval)
        scrollView.addView(contentContainer)
        outerContainer.addView(
            scrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val dialog = AlertDialog.Builder(this)
            .setView(outerContainer)
            .setPositiveButton("Zapisz") { _, _ ->
                val parsedKm = etKm.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()
                val parsedInterval = etInterval.text?.toString()?.trim()?.toIntOrNull()
                if (parsedKm != null && parsedKm >= 0.0) {
                    oilDistanceKm = parsedKm
                    lastAccumulatedTripKmForOil = tripController.tripDistanceKm.coerceAtLeast(0.0)
                }
                if (parsedInterval != null && parsedInterval in 5000..50000) {
                    oilIntervalKm = parsedInterval
                }
                val interval = oilIntervalKm.coerceIn(5000, 50000)
                lastOilLifePct = ((oilDistanceKm / interval.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                saveOilMileagePrefs()
                updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
                appendLog(
                    "Zaktualizowano przebieg oleju: ${"%.1f".format(Locale.US, oilDistanceKm)} / $oilIntervalKm km."
                )
            }
            .setNeutralButton("Reset (0 km)") { _, _ ->
                oilDistanceKm = 0.0
                lastAccumulatedTripKmForOil = tripController.tripDistanceKm.coerceAtLeast(0.0)
                lastOilLifePct = 0
                saveOilMileagePrefs()
                updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
                appendLog("Wyzerowano licznik przebiegu oleju (0 km).")
            }
            .setNegativeButton("Anuluj", null)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.findViewById<View>(androidx.appcompat.R.id.parentPanel)?.setBackgroundColor(Color.TRANSPARENT)
            dialog.findViewById<View>(androidx.appcompat.R.id.buttonPanel)?.setBackgroundColor(buttonPanelBgColor)

            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(accentColor)
                isAllCaps = false
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                setTextColor(resetColor)
                isAllCaps = false
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                setTextColor(cancelColor)
                isAllCaps = false
                maxLines = 1
            }
        }
        dialog.show()
    }

    private fun autoSaveLogsIfNeeded(reason: String) {
        if (autoSavedCurrentSession) return
        val rawText = v<TextView>("tvRawLog")?.text?.toString()?.trim().orEmpty()
        if (rawText.isEmpty() || rawText == "Wyczyszczono logi.") return
        runCatching {
            val file = DiagObdLogCsvExporter.exportToCsvFile(this, rawText)
            autoSavedCurrentSession = true
            appendLog("Auto-zapis CSV ($reason): ${file.name}")
        }
    }

    private fun applyCustomAppIconToSplash() {
        val iconResId = resources.getIdentifier("ic_insignia_app_icon", "drawable", packageName)
        if (iconResId == 0) return

        val dark = isDarkThemeActive()
        val density = resources.displayMetrics.density
        val radiusPx = 18f * density
        val borderColor = Color.parseColor(if (dark) "#293548" else "#E2E8F0")
        val badgeBg = Color.parseColor(customHex(ColorTargetSlot.TILE_CARD, if (dark) "#111827" else "#FFFFFF"))
        val padPx = (4f * density).toInt()

        listOf("ivSplashIcon", "imgSplashLogo", "ivAppIcon").forEach { viewName ->
            v<ImageView>(viewName)?.apply {
                setImageResource(iconResId)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(padPx, padPx, padPx, padPx)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = radiusPx
                    setColor(badgeBg)
                    setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
                }
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
            }
        }
    }

    private fun normalizeMainTilesGrid() {
        val density = resources.displayMetrics.density
        val gapPx = (10f * density).toInt()
        val minTileHeightPx = (122f * density).toInt()

        val tileIds = listOf(
            "cardTurbo", "cardVoltage",
            "cardFuelTank", "cardIntakeTemp",
            "cardCoolant", "cardOilTemp"
        )

        tileIds.forEach { resName ->
            val card = v<View>(resName) ?: return@forEach
            val lp = card.layoutParams
            if (lp is LinearLayout.LayoutParams) {
                lp.width = 0
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 1f
                card.layoutParams = lp
            } else if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                card.layoutParams = lp
            }

            (card as? ViewGroup)?.let { vg ->
                vg.minimumHeight = minTileHeightPx
                val padH = (14f * density).toInt()
                val padV = (12f * density).toInt()
                vg.setPadding(padH, padV, padH, padV)
            }

            (card.parent as? LinearLayout)?.let { row ->
                row.orientation = LinearLayout.HORIZONTAL
                row.weightSum = 2f
                row.gravity = Gravity.FILL
                val rowLp = row.layoutParams
                if (rowLp is ViewGroup.MarginLayoutParams) {
                    rowLp.topMargin = gapPx / 2
                    rowLp.bottomMargin = gapPx / 2
                    row.layoutParams = rowLp
                }
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    val clp = child.layoutParams
                    if (clp is LinearLayout.LayoutParams) {
                        clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                        clp.leftMargin = if (i == 0) 0 else gapPx / 2
                        clp.rightMargin = if (i == row.childCount - 1) 0 else gapPx / 2
                        child.layoutParams = clp
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::soundController.isInitialized &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val delta = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 5 else -5
            soundController.adjustVolumeBy(delta, allowUnmute = true)
            soundVolumePct = soundController.soundVolumePercent
            v<SeekBar>("seekSoundVolume")?.progress = soundVolumePct
            updateSoundControlsUi()
            updateThemeButtonsUi()
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun ensureSplashProgressBar(splashOverlay: ViewGroup, dark: Boolean): ProgressBar {
        splashProgressBar?.let { existing ->
            styleSplashProgressBar(existing, dark, existing.progress)
            return existing
        }

        val density = resources.displayMetrics.density
        val legacyBar = v<View>("splashGreenBar")
        val targetContainer: ViewGroup?
        var insertIndex = -1

        if (legacyBar != null) {
            val parent = legacyBar.parent as? ViewGroup
            if (parent != null) {
                insertIndex = parent.indexOfChild(legacyBar)
                targetContainer = parent
                legacyBar.visibility = View.GONE
            } else {
                targetContainer = splashOverlay
            }
        } else {
            targetContainer = splashOverlay
        }

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            id = View.generateViewId()
            max = 100
            progress = 0
            isIndeterminate = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (14f * density).toInt().coerceAtLeast(12)
            ).apply {
                topMargin = (10f * density).toInt()
            }
        }

        if (targetContainer != null) {
            if (insertIndex >= 0 && insertIndex <= targetContainer.childCount) {
                targetContainer.addView(bar, insertIndex)
            } else {
                targetContainer.addView(bar)
            }
        }

        styleSplashProgressBar(bar, dark, 0)
        splashProgressBar = bar
        return bar
    }

    private fun styleSplashProgressBar(bar: ProgressBar, dark: Boolean, percent: Int) {
        val density = resources.displayMetrics.density
        val clamped = percent.coerceIn(0, 100)
        val heightPx = (14f * density).toInt().coerceAtLeast(12)
        val radiusPx = heightPx / 2f

        val trackHex = if (dark) "#1E293B" else "#F1F5F9"
        val borderHex = if (dark) "#293548" else "#E2E8F0"
        val fillHex = customHex(
            ColorTargetSlot.PROGRESS_BAR,
            customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB")
        )

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(trackHex))
            setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(borderHex))
        }
        val fg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(fillHex))
        }
        val clip = ClipDrawable(fg, Gravity.START, ClipDrawable.HORIZONTAL)
        val layer = LayerDrawable(arrayOf(bg, clip)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        bar.progressTintList = null
        bar.progressBackgroundTintList = null
        bar.background = null
        bar.progressDrawable = layer
        bar.max = 100
        bar.progress = clamped
        clip.level = clamped * 100
        layer.level = clamped * 100
        bar.invalidate()
    }

    private fun styleSplashOverlayTileLook(splashOverlay: ViewGroup, dark: Boolean) {
        val overlayBgColor = Color.parseColor(customHex(ColorTargetSlot.SCREEN_BG, if (dark) "#0B0F17" else "#F4F6F8"))
        val cardHex = customHex(ColorTargetSlot.TILE_CARD, if (dark) "#111827" else "#FFFFFF")
        val borderHex = if (dark) "#293548" else "#E2E8F0"
        val textPrimary = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val textSecondary = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))
        val statusColor = Color.parseColor(if (dark) "#CBD5E1" else "#334155")
        val accentColor = Color.parseColor(customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB"))

        splashOverlay.setBackgroundColor(overlayBgColor)
        applyCustomAppIconToSplash()

        v<View>("cardSplashBox")?.let { box ->
            styleCardCleanReference(box, cardHex, borderHex, radiusDp = 16f)
        }
        v<TextView>("tvSplashTitle")?.setTextColor(textPrimary)
        v<TextView>("tvSplashSubtitle")?.setTextColor(textSecondary)
        v<TextView>("tvSplashStatus")?.setTextColor(statusColor)
        v<TextView>("tvSplashPercent")?.setTextColor(accentColor)

        v<View>("splashGreenBar")?.let { greenBar ->
            invokeViewMethod(greenBar, "setDarkMode", dark)
            greenBar.invalidate()
        }

        splashProgressBar?.let { bar ->
            styleSplashProgressBar(bar, dark, bar.progress)
        }
        splashOverlay.invalidate()
    }

    private fun runSplashLoadingAndShowMain() {
        val splashOverlay = v<ViewGroup>("layoutSplashOverlay") ?: return
        val splashStatus = v<TextView>("tvSplashStatus")
        val splashPercent = v<TextView>("tvSplashPercent")
        val dark = isDarkThemeActive()

        val bar = ensureSplashProgressBar(splashOverlay, dark)
        styleSplashOverlayTileLook(splashOverlay, dark)

        splashOverlay.animate().cancel()
        splashOverlay.visibility = View.VISIBLE
        splashOverlay.alpha = 1f
        bar.progress = 0
        splashPercent?.text = "0%"
        splashStatus?.text = "Uruchamianie modułów..."

        splashAnimator?.cancel()
        splashAnimator = ValueAnimator.ofInt(0, 100).apply {
            duration = 950L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val pct = (anim.animatedValue as Int).coerceIn(0, 100)
                val currentDark = isDarkThemeActive()
                styleSplashProgressBar(bar, currentDark, pct)
                v<TextView>("tvSplashPercent")?.setTextColor(
                    Color.parseColor(customHex(ColorTargetSlot.GAUGE_ACCENT, if (currentDark) "#38BDF8" else "#2563EB"))
                )
                splashPercent?.text = "$pct%"
                splashStatus?.text = when {
                    pct < 30 -> "Ładowanie konfiguracji..."
                    pct < 65 -> "Inicjalizacja DPF i podróży..."
                    pct < 95 -> "Ładowanie modułów diagnostycznych..."
                    else -> "Gotowe"
                }
            }
            start()
        }

        uiScope.launch {
            delay(1050L)
            splashAnimator?.cancel()
            splashAnimator = null
            splashOverlay.animate().cancel()
            splashOverlay.visibility = View.GONE
            splashOverlay.alpha = 1f
        }
    }

    override fun onDestroy() {
        if (::prefs.isInitialized) {
            updateOilMileageFromTrip()
            saveOilMileagePrefs()
        }
        setKeepScreenOn(false)
        splashAnimator?.cancel()
        splashAnimator = null
        connectionBlinkAnimator?.cancel()
        connectionBlinkAnimator = null
        clockHandler.removeCallbacks(clockRunnable)
        pollJob?.cancel()
        fastGaugeJob?.cancel()
        reconnectJob?.cancel()
        manualDisconnect = true
        isConnected = false
        elmSessionStartMs = null
        closeSocketQuietly()
        if (::soundController.isInitialized) {
            runCatching { soundController.release() }
        }
        uiScope.cancel()
        super.onDestroy()
    }

    private fun loadPreferences() {
        selectedDeviceAddress = prefs.getString(PREF_DEVICE_ADDR, null)
        selectedDeviceName = prefs.getString(PREF_DEVICE_NAME, null)
        pollIntervalMs = prefs.getLong(PREF_POLL_MS, 220L).coerceIn(120L, 2000L)
        autoReconnect = prefs.getBoolean(PREF_AUTO_RECONNECT, true)
        val rawTheme = prefs.getString(PREF_THEME_MODE, ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name
        themeMode = runCatching { ThemeMode.valueOf(rawTheme) }.getOrDefault(ThemeMode.AUTO)
        dieselMafFuelFactor = prefs.getFloat(PREF_MAF_FACTOR, 0.31f).toDouble().coerceIn(0.15, 0.65)
        sootMaxGrams = prefs.getFloat(PREF_SOOT_MAX, 28.0f).toDouble().coerceIn(15.0, 50.0)
        alertCoolantC = prefs.getInt(PREF_ALERT_COOLANT, 102).coerceIn(90, 120)
        alertOilC = prefs.getInt(PREF_ALERT_OIL, 128).coerceIn(105, 150)
        alertEgtC = prefs.getInt(PREF_ALERT_EGT, 680).coerceIn(500, 900)
        alertVoltageMin = prefs.getFloat(PREF_ALERT_VOLTAGE, 13.5f).toDouble().coerceIn(11.5, 14.5)
        voltageOffsetV = roundTenths(prefs.getFloat(PREF_VOLTAGE_OFFSET_V, 0.0f).toDouble()).coerceIn(-3.0, 3.0)
        chartStyleMode = prefs.getInt(PREF_CHART_STYLE, 0).coerceIn(0, 1)
        soundVolumePct = prefs.getInt(PREF_SOUND_VOLUME, 85).coerceIn(0, 100)
        oilDistanceKm = prefs.getFloat(PREF_OIL_DISTANCE_KM, 0f).toDouble().coerceAtLeast(0.0)
        oilIntervalKm = prefs.getInt(PREF_OIL_INTERVAL_KM, 30000).coerceIn(5000, 50000)
        lastOilLifePct = ((oilDistanceKm / oilIntervalKm.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        val defaultBright = getSystemBrightnessPct()
        screenBrightnessPct = prefs.getInt(PREF_SCREEN_BRIGHTNESS, defaultBright).coerceIn(25, 100)
        nightDimEnabled = prefs.getBoolean(PREF_NIGHT_DIM_ENABLED, false)
        previousBrightnessBeforeNight = prefs.getInt(PREF_PREV_BRIGHTNESS, screenBrightnessPct).coerceIn(25, 100)
        loadCustomColorsAndFontsFromPrefs()
    }

    private fun savePreferences() {
        prefs.edit()
            .putString(PREF_DEVICE_ADDR, selectedDeviceAddress)
            .putString(PREF_DEVICE_NAME, selectedDeviceName)
            .putLong(PREF_POLL_MS, pollIntervalMs)
            .putBoolean(PREF_AUTO_RECONNECT, autoReconnect)
            .putString(PREF_THEME_MODE, themeMode.name)
            .putFloat(PREF_MAF_FACTOR, dieselMafFuelFactor.toFloat())
            .putFloat(PREF_SOOT_MAX, sootMaxGrams.toFloat())
            .putInt(PREF_ALERT_COOLANT, alertCoolantC)
            .putInt(PREF_ALERT_OIL, alertOilC)
            .putInt(PREF_ALERT_EGT, alertEgtC)
            .putFloat(PREF_ALERT_VOLTAGE, alertVoltageMin.toFloat())
            .putFloat(PREF_VOLTAGE_OFFSET_V, getVoltageOffsetV().toFloat())
            .putInt(PREF_CHART_STYLE, chartStyleMode)
            .putInt(PREF_SOUND_VOLUME, soundVolumePct)
            .putFloat(PREF_OIL_DISTANCE_KM, oilDistanceKm.coerceAtLeast(0.0).toFloat())
            .putInt(PREF_OIL_INTERVAL_KM, oilIntervalKm.coerceIn(5000, 50000))
            .putInt(PREF_SCREEN_BRIGHTNESS, screenBrightnessPct.coerceIn(5, 100))
            .putBoolean(PREF_NIGHT_DIM_ENABLED, nightDimEnabled)
            .putInt(PREF_PREV_BRIGHTNESS, previousBrightnessBeforeNight.coerceIn(25, 100))
            .apply()
        saveFontSettingsToPrefs()
    }

    private fun refreshAlertLabels() {
        v<TextView>("tvAlertCoolantValue")?.text = "$alertCoolantC °C"
        v<TextView>("tvAlertOilValue")?.text = "$alertOilC °C"
        v<TextView>("tvAlertEgtValue")?.text = "$alertEgtC °C"
        v<TextView>("tvAlertVoltageValue")?.text =
            "${"%.1f".format(Locale.US, alertVoltageMin).replace('.', ',')} V"
    }

    private fun refreshChartStyleButton() {
        val dark = isDarkThemeActive()
        v<Button>("btnToggleChartStyle")?.apply {
            text = if (chartStyleMode == 0) "Wykresy: Linia" else "Wykresy: Słupek"
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (dark) "#172554" else "#EFF6FF",
                strokeHex = if (dark) "#2563EB" else "#BFDBFE",
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(Color.parseColor(if (dark) "#DBEAFE" else "#1D4ED8"))
        }
    }

    private fun isAutoDaytimeNow(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour in 6..18
    }

    private fun isDarkThemeActive(): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.AUTO -> !isAutoDaytimeNow()
        }
    }

    private fun updateSelectedDeviceLabel() {
        val label = when {
            !selectedDeviceName.isNullOrBlank() && !selectedDeviceAddress.isNullOrBlank() ->
                "Ostatnie: ${selectedDeviceName} ▾"
            !selectedDeviceAddress.isNullOrBlank() ->
                "Ostatnie: $selectedDeviceAddress ▾"
            else ->
                "Ostatnie: brak ▾"
        }
        v<TextView>("tvSelectedBtDevice")?.text = label
    }

    private fun disconnectBluetoothManual() {
        updateOilMileageFromTrip()
        saveOilMileagePrefs()
        manualDisconnect = true
        isConnected = false
        elmSessionStartMs = null
        reconnectJob?.cancel()
        pollJob?.cancel()
        fastGaugeJob?.cancel()
        tripController.finalizeCurrentTripIfNeeded("rozłączenie ręczne")
        lastAccumulatedTripKmForOil = 0.0
        closeSocketQuietly()
        updateConnectionUi(connected = false, statusLabel = "Rozłączono")
        syncElmInterfaceSectionUi()
        playSoundSafe("BT_DISCONNECTED", "DISCONNECTED", "ALERT_WARNING")
        appendLog("Rozłączono z ELM327.")
        autoSaveLogsIfNeeded("rozłączenie ręczne")
    }

    private fun openEngineHealthDialog() {
        if (!canShowDialog()) return
        engineHealthHelper.showHealthDialog(
            snapshot = buildEngineHealthSnapshot(),
            snapshotProvider = { buildEngineHealthSnapshot() }
        )
    }

    private fun openDpfAssistantDialog() {
        if (!canShowDialog()) return
        dpfSummaryHelper.showSummaryDialog(
            snapshot = buildDpfSnapshot(),
            snapshotProvider = { buildDpfSnapshot() }
        )
    }

    private fun openDpfDiscoveryDialog() {
        if (!canShowDialog()) return
        DpfDiscoveryDialog.show(
            context = this,
            scope = uiScope,
            isConnected = { isConnected },
            isDarkTheme = { isDarkThemeActive() },
            sendRawCommand = { cmd, wait ->
                withContext(Dispatchers.IO) {
                    busMutex.withLock {
                        sendCommandAndRead(cmd, wait, flushBefore = false)
                    }
                }
            },
            onLog = { appendLog(it) }
        )
    }

    private fun attachDpfScanButton() {
        val dpfContent = v<LinearLayout>("layoutDpfSectionContent")
        val diagContent = v<LinearLayout>("layoutModulesSectionContent")
        val allModulesTab = v<LinearLayout>("layoutAllModulesTab")
        val dark = isDarkThemeActive()
        val fillHex = if (dark) "#172554" else "#EFF6FF"
        val strokeHex = if (dark) "#2563EB" else "#BFDBFE"
        val textColor = Color.parseColor(if (dark) "#DBEAFE" else "#1D4ED8")
        val density = resources.displayMetrics.density

        fun makeDpfScanBtn(tagName: String): Button = Button(this).apply {
            tag = tagName
            text = "🔍 SKANER DID DPF"
            textSize = 12f
            minHeight = (42f * density).toInt()
            minimumHeight = (42f * density).toInt()
            isEnabled = true
            setTextColor(textColor)
            applyTintedRoundedSurface(
                target = this,
                fillHex = fillHex,
                strokeHex = strokeHex,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setOnClickListener { openDpfDiscoveryDialog() }
        }

        if (diagContent != null && diagContent.findViewWithTag<View>("btn_scan_dpf_diag") == null) {
            val btnDiag = makeDpfScanBtn("btn_scan_dpf_diag").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (42f * density).toInt()
                ).apply {
                    bottomMargin = (8f * density).toInt()
                }
            }
            diagContent.addView(btnDiag, 0)
        }

        if (allModulesTab != null && allModulesTab.findViewWithTag<View>("btn_scan_dpf_modules") == null) {
            val btnMod = makeDpfScanBtn("btn_scan_dpf_modules").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (42f * density).toInt()
                ).apply {
                    topMargin = (6f * density).toInt()
                    bottomMargin = (8f * density).toInt()
                }
            }
            allModulesTab.addView(btnMod, 0)
        }

        if (dpfContent != null && dpfContent.findViewWithTag<View>("btn_scan_dpf_section") == null) {
            val btnTop = makeDpfScanBtn("btn_scan_dpf_section").apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (42f * density).toInt()
                ).apply {
                    bottomMargin = (8f * density).toInt()
                }
            }
            dpfContent.addView(btnTop, 0)
        }
    }

    private fun attachObdLogCsvButton() {
        val logsContent = v<LinearLayout>("layoutLogsSectionContent") ?: return
        val rawLogView = v<TextView>("tvRawLog") ?: return
        val dark = isDarkThemeActive()
        val density = resources.displayMetrics.density

        val existingBar = logsContent.findViewWithTag<LinearLayout>("bar_obd_log_csv")
        val btnCsv: Button
        val btnShare: Button

        if (existingBar == null) {
            val bar = LinearLayout(this).apply {
                tag = "bar_obd_log_csv"
                orientation = LinearLayout.HORIZONTAL
                weightSum = 2f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (42f * density).toInt()
                ).apply {
                    bottomMargin = (8f * density).toInt()
                }
            }

            btnCsv = Button(this).apply {
                tag = "btn_export_obd_csv"
                text = "📊 EKSPORTUJ LOGI CSV"
                textSize = 11.5f
                isAllCaps = true
                minHeight = (42f * density).toInt()
                minimumHeight = (42f * density).toInt()
                setOnClickListener {
                    val currentText = rawLogView.text?.toString().orEmpty()
                    val file = DiagObdLogCsvExporter.exportToCsvFile(this@MainActivity, currentText)
                    appendLog("Wyeksportowano główne logi OBD do CSV (${DiagPublicStorageHelper.OBD_LOGS_FOLDER_NAME}): ${file.name}")
                }
            }

            btnShare = Button(this).apply {
                tag = "btn_share_obd_csv"
                text = "📤 WYŚLIJ CSV"
                textSize = 11.5f
                isAllCaps = true
                minHeight = (42f * density).toInt()
                minimumHeight = (42f * density).toInt()
                setOnClickListener {
                    val currentText = rawLogView.text?.toString().orEmpty()
                    val file = DiagObdLogCsvExporter.exportToCsvFile(this@MainActivity, currentText)
                    DiagObdLogCsvExporter.shareCsvContent(this@MainActivity, file)
                }
            }

            bar.addView(btnCsv, LinearLayout.LayoutParams(0, (42f * density).toInt(), 1f))
            bar.addView(
                btnShare,
                LinearLayout.LayoutParams(0, (42f * density).toInt(), 1f).apply {
                    leftMargin = (6f * density).toInt()
                }
            )

            val logIndex = logsContent.indexOfChild(rawLogView).coerceAtLeast(0)
            logsContent.addView(bar, logIndex)
        } else {
            btnCsv = existingBar.findViewWithTag("btn_export_obd_csv") ?: return
            btnShare = existingBar.findViewWithTag("btn_share_obd_csv") ?: return
        }

        val fillHex = if (dark) "#162032" else "#F8FAFC"
        val strokeHex = if (dark) "#293548" else "#E2E8F0"
        val textColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))

        applyTintedRoundedSurface(btnCsv, fillHex, strokeHex, radiusDp = 12f, strokeWidthDp = 1f)
        btnCsv.setTextColor(textColor)

        applyTintedRoundedSurface(btnShare, fillHex, strokeHex, radiusDp = 12f, strokeWidthDp = 1f)
        btnShare.setTextColor(textColor)
    }

    private fun setupUiInteractions() {
        v<View>("btnToggleSettings")?.setOnClickListener {
            isSettingsExpanded = !isSettingsExpanded
            v<TextView>("btnToggleSettings")?.text =
                if (isSettingsExpanded) "⚙️ Ustawienia ▲" else "⚙️ Ustawienia ▼"
            ensureBrightnessSectionInSettings()
            ensureElmInterfaceSectionInSettings()
            ensureColorAndFontTabInSettings()
            if (isSettingsExpanded) {
                syncElmInterfaceSectionUi()
                syncColorAndFontTabUi()
            }
            v<View>("layoutSettingsPanel")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isSettingsExpanded)
            }
        }

        v<View>("btnToggleThemeGroup")?.setOnClickListener {
            isThemeGroupExpanded = !isThemeGroupExpanded
            v<TextView>("tvThemeGroupArrow")?.text = if (isThemeGroupExpanded) "▲" else "▼"
            v<View>("layoutThemeGroupContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isThemeGroupExpanded)
            }
        }

        v<View>("btnToggleSoundGroup")?.setOnClickListener {
            isSoundGroupExpanded = !isSoundGroupExpanded
            v<TextView>("tvSoundGroupArrow")?.text = if (isSoundGroupExpanded) "▲" else "▼"
            v<View>("layoutSoundGroupContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isSoundGroupExpanded)
            }
        }

        v<View>("btnToggleObdAlertsGroup")?.setOnClickListener {
            isObdAlertsGroupExpanded = !isObdAlertsGroupExpanded
            v<TextView>("tvObdAlertsGroupArrow")?.text = if (isObdAlertsGroupExpanded) "▲" else "▼"
            ensureVoltageCalibrationInSettings()
            v<View>("layoutObdAlertsGroupContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isObdAlertsGroupExpanded)
            }
        }

        v<View>("btnSelectBtDevice")?.setOnClickListener { showBluetoothDevicePicker() }
        v<View>("tvSelectedBtDevice")?.setOnClickListener { showBluetoothDevicePicker() }

        v<Button>("btnConnectBt")?.setOnClickListener {
            if (isConnected) {
                disconnectBluetoothManual()
            } else {
                ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant = true)
            }
        }

        v<Button>("btnDisconnectBtQuick")?.setOnClickListener {
            disconnectBluetoothManual()
        }

        v<View>("cardTurbo")?.setOnClickListener { openEngineHealthDialog() }
        v<View>("cardVoltage")?.setOnClickListener { }
        v<View>("cardFuelTank")?.setOnClickListener { }
        v<View>("cardIntakeTemp")?.setOnClickListener { }
        v<View>("cardCoolant")?.setOnClickListener { }
        v<View>("cardOilTemp")?.setOnClickListener { }

        v<View>("tvRailPressure")?.setOnClickListener { openEngineHealthDialog() }
        v<View>("tvEgrAndIat")?.setOnClickListener { openEngineHealthDialog() }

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

        v<View>("btnSaveTrip")?.setOnClickListener { tripController.saveCurrentTripManual() }
        v<View>("btnResetTrip")?.setOnClickListener {
            tripController.resetCurrentTrip()
            lastAccumulatedTripKmForOil = tripController.tripDistanceKm.coerceAtLeast(0.0)
            appendLog("Zresetowano bieżącą trasę.")
        }
        v<View>("btnClearTripHistory")?.setOnClickListener {
            if (!canShowDialog()) return@setOnClickListener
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
            if (isOilSectionExpanded) {
                updateOilMileageFromTrip()
                updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
                styleOilIntervalBar(isDarkThemeActive())
            }
        }

        v<View>("cardOilInterval")?.setOnClickListener {
            updateOilMileageFromTrip()
            showOilMileageDialog()
        }

        v<View>("cardOilDetail")?.setOnClickListener {
            if (!isConnected) {
                appendLog("Brak połączenia ELM327 do odświeżenia temperatury oleju.")
                return@setOnClickListener
            }
            uiScope.launch {
                busMutex.withLock {
                    withContext(Dispatchers.IO) {
                        ensureEngineHeaderActive()
                        val oilRaw = sendCommandAndRead("015C", 220L, flushBefore = false)
                        val oilTemp = parsePid0105Temp(oilRaw)
                        if (oilTemp != null) lastOilTempC = oilTemp
                    }
                }
                updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
                appendLog("Odświeżono temp. oleju: ${lastOilTempC?.let { "$it °C" } ?: "brak"}")
            }
        }

        v<View>("btnToggleDpfSection")?.setOnClickListener {
            isDpfSectionExpanded = !isDpfSectionExpanded
            v<TextView>("tvDpfToggleArrow")?.text = if (isDpfSectionExpanded) "▲" else "▼"
            v<View>("layoutDpfSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isDpfSectionExpanded)
            }
            if (isDpfSectionExpanded) {
                styleDpfBigBar(isDarkThemeActive())
                dpfController.updateStatsUi()
            }
        }

        v<View>("cardDpfSoot")?.setOnClickListener { openDpfAssistantDialog() }
        v<View>("cardDpfSoot")?.setOnLongClickListener {
            openDpfDiscoveryDialog()
            true
        }

        v<View>("cardDpfRegen")?.setOnClickListener { openDpfAssistantDialog() }
        v<View>("cardDpfRegen")?.setOnLongClickListener {
            openDpfDiscoveryDialog()
            true
        }

        v<View>("btnToggleChartsSection")?.setOnClickListener {
            isChartsSectionExpanded = !isChartsSectionExpanded
            v<TextView>("tvChartsToggleArrow")?.text = if (isChartsSectionExpanded) "▲" else "▼"
            v<View>("layoutChartsSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isChartsSectionExpanded)
            }
            if (isChartsSectionExpanded) {
                refreshSelectedChartView()
            }
        }

        val chartChipMap = mapOf(
            "btnChartSpeed" to ChartMetric.SPEED,
            "btnChartFuel" to ChartMetric.FUEL_100,
            "btnChartFuelHour" to ChartMetric.FUEL_HOUR,
            "btnChartEgt" to ChartMetric.EGT,
            "btnChartDpf" to ChartMetric.DPF,
            "btnChartBoost" to ChartMetric.BOOST,
            "btnChartRail" to ChartMetric.RAIL,
            "btnChartVoltage" to ChartMetric.VOLTAGE,
            "btnChartMaf" to ChartMetric.MAF
        )
        chartChipMap.forEach { (btnId, metric) ->
            v<Button>(btnId)?.setOnClickListener {
                selectedChartMetric = metric
                updateChartChipStyles()
                refreshSelectedChartView()
            }
        }

        v<View>("btnToggleModulesSection")?.setOnClickListener {
            isModulesSectionExpanded = !isModulesSectionExpanded
            v<TextView>("tvModulesToggleArrow")?.text = if (isModulesSectionExpanded) "▲" else "▼"
            v<View>("layoutModulesSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isModulesSectionExpanded)
            }
            attachDpfScanButton()
        }

        v<Button>("btnTabDtcSensors")?.setOnClickListener {
            isAllModulesTabSelected = false
            updateDiagnosticsSubTabUi()
        }

        v<Button>("btnTabAllModules")?.setOnClickListener {
            isAllModulesTabSelected = true
            updateDiagnosticsSubTabUi()
            attachDpfScanButton()
        }

        v<Button>("btnScanDtc")?.setOnClickListener {
            uiScope.launch { scanEngineDtcCodes() }
        }

        v<Button>("btnClearDtc")?.setOnClickListener {
            confirmAndClearDtcCodes()
        }

        v<View>("tvDtcStatusBanner")?.setOnClickListener {
            showDtcDetailsDialog()
        }

        v<View>("tvModulesSummary")?.setOnClickListener {
            if (canShowDialog()) {
                modulesSummaryHelper.showSummaryDialog(buildModulesSnapshot())
            }
        }

        v<View>("tvElmPerfStats")?.setOnClickListener {
            if (canShowDialog()) {
                sessionSummaryHelper.showSummaryDialog(buildSessionSnapshot())
            }
        }

        v<View>("btnScanModules")?.setOnClickListener {
            if (isBusyScanner()) {
                appendLog("Skaner modułów już trwa.")
                return@setOnClickListener
            }
            uiScope.launch {
                scanInsigniaModulesMultiProtocol()
                modulesScanner.scanAllModules()
                scanMode22DidsForA20Dth()
            }
        }
        v<View>("btnScanModules")?.setOnLongClickListener {
            openDpfDiscoveryDialog()
            true
        }

        v<View>("btnToggleLogsSection")?.setOnClickListener {
            isLogsSectionExpanded = !isLogsSectionExpanded
            v<TextView>("tvLogsToggleArrow")?.text = if (isLogsSectionExpanded) "▲" else "▼"
            v<View>("layoutLogsSectionContent")?.let {
                DiagUiHelpers.setPanelVisibilityAnimated(it, isLogsSectionExpanded)
            }
            if (isLogsSectionExpanded) {
                attachObdLogCsvButton()
            }
        }

        v<TextView>("tvRawLog")?.setOnClickListener {
            isFullDidTestLoggingEnabled = !isFullDidTestLoggingEnabled
            lastActiveDidRaw.clear()
            val stateLabel = if (isFullDidTestLoggingEnabled) {
                "WŁĄCZONY (loguje pełne ramki DID co cykl)"
            } else {
                "TYLKO ZMIANY (loguje tylko zmianę ramki DID)"
            }
            appendLog("Tryb logowania DID: $stateLabel")
        }
        v<TextView>("tvRawLog")?.setOnLongClickListener {
            logHelper.clear()
            logHelper.append("Wyczyszczono logi.")
            true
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
            max = 1880
            progress = (pollIntervalMs - 120L).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    pollIntervalMs = (120L + progress).coerceIn(120L, 2000L)
                    v<TextView>("tvPollIntervalValue")?.text = "${pollIntervalMs} ms"
                    syncElmInterfaceSectionUi()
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

        v<SeekBar>("seekSoundVolume")?.apply {
            max = 100
            progress = soundVolumePct
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val coerced = progress.coerceIn(0, 100)
                    soundVolumePct = coerced
                    if (fromUser) {
                        soundController.setVolumePercent(coerced, updateEnabledFromVolume = false)
                    }
                    updateSoundControlsUi()
                    updateThemeButtonsUi()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    soundController.setVolumePercent(soundVolumePct, updateEnabledFromVolume = false)
                    soundVolumePct = soundController.soundVolumePercent
                    savePreferences()
                    updateSoundControlsUi()
                    updateThemeButtonsUi()
                }
            })
        }

        v<View>("tvAlertCoolantValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury płynu (°C)", alertCoolantC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(80, 130)?.let {
                    alertCoolantC = it
                    savePreferences()
                    refreshAlertLabels()
                }
            }
        }

        v<View>("tvAlertOilValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury oleju (°C)", alertOilC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(95, 160)?.let {
                    alertOilC = it
                    savePreferences()
                    refreshAlertLabels()
                }
            }
        }

        v<View>("tvAlertEgtValue")?.setOnClickListener {
            showNumberInputDialog("Próg temperatury spalin EGT (°C)", alertEgtC.toString(), false) { raw ->
                raw.toIntOrNull()?.coerceIn(400, 950)?.let {
                    alertEgtC = it
                    savePreferences()
                    refreshAlertLabels()
                }
            }
        }

        v<View>("tvAlertVoltageValue")?.setOnClickListener {
            showNumberInputDialog("Minimalne napięcie ładowania (V)", "%.1f".format(alertVoltageMin), true) { raw ->
                raw.replace(',', '.').toDoubleOrNull()?.coerceIn(10.0, 15.0)?.let {
                    alertVoltageMin = it
                    savePreferences()
                    refreshAlertLabels()
                }
            }
        }

        v<Button>("btnMuteSound")?.setOnClickListener {
            soundController.setEnabledState(false, ensureVolumeIfEnabling = false)
            soundVolumePct = soundController.soundVolumePercent
            updateSoundControlsUi()
            updateThemeButtonsUi()
        }

        v<Button>("btnToggleSoundAlerts")?.setOnClickListener {
            val nextEnabled = !soundController.soundsEnabled
            soundController.setEnabledState(nextEnabled, ensureVolumeIfEnabling = true)
            soundVolumePct = soundController.soundVolumePercent
            updateSoundControlsUi()
            updateThemeButtonsUi()
            if (soundController.soundsEnabled) {
                playSoundSafe("BT_CONNECTED", "CONNECTED", "ALERT_WARNING")
            }
        }

        v<Button>("btnToggleChartStyle")?.setOnClickListener {
            chartStyleMode = if (chartStyleMode == 0) 1 else 0
            savePreferences()
            refreshChartStyleButton()
            refreshSelectedChartView()
        }

        ensureBrightnessSectionInSettings()
        ensureVoltageCalibrationInSettings()
        ensureElmInterfaceSectionInSettings()
        ensureColorAndFontTabInSettings()
    }

    private fun normalizeSettingsProportions(dark: Boolean) {
        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()

        val settingsPanel = v<ViewGroup>("layoutSettingsPanel") ?: return
        settingsPanel.setPadding(dp(12f), dp(12f), dp(12f), dp(12f))

        listOf(
            "layoutThemeGroupContent",
            "layoutSoundGroupContent",
            "layoutObdAlertsGroupContent"
        ).forEach { groupId ->
            v<ViewGroup>(groupId)?.apply {
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                val lp = layoutParams
                if (lp is ViewGroup.MarginLayoutParams) {
                    lp.topMargin = dp(6f)
                    lp.bottomMargin = dp(2f)
                    layoutParams = lp
                }
            }
        }

        listOf("btnToggleThemeGroup", "btnToggleSoundGroup", "btnToggleObdAlertsGroup").forEach { tabId ->
            v<View>(tabId)?.apply {
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                val lp = layoutParams
                if (lp is ViewGroup.MarginLayoutParams) {
                    lp.topMargin = dp(8f)
                    layoutParams = lp
                }
            }
        }

        val btnFill = if (dark) "#162032" else "#F8FAFC"
        val btnStroke = if (dark) "#293548" else "#E2E8F0"
        val btnText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        listOf("btnThemeLight", "btnThemeDark", "btnThemeAuto").forEach { btnId ->
            v<Button>(btnId)?.apply {
                minHeight = dp(42f)
                minimumHeight = dp(42f)
                textSize = 11.5f
                setPadding(dp(6f), 0, dp(6f), 0)
                val lp = layoutParams
                if (lp is LinearLayout.LayoutParams) {
                    lp.height = dp(42f)
                    layoutParams = lp
                }
            }
        }

        listOf("btnMuteSound", "btnToggleSoundAlerts").forEach { btnId ->
            v<Button>(btnId)?.apply {
                minHeight = dp(42f)
                minimumHeight = dp(42f)
                textSize = 11.5f
                setPadding(dp(8f), 0, dp(8f), 0)
                val lp = layoutParams
                if (lp is LinearLayout.LayoutParams) {
                    lp.height = dp(42f)
                    layoutParams = lp
                }
            }
        }

        v<Button>("btnToggleChartStyle")?.apply {
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            textSize = 12f
            setPadding(dp(10f), 0, dp(10f), 0)
            val lp = layoutParams
            if (lp is ViewGroup.MarginLayoutParams) {
                lp.topMargin = dp(8f)
                layoutParams = lp
            }
        }

        listOf("btnSelectBtDevice", "btnDisconnectBtQuick").forEach { btnId ->
            v<Button>(btnId)?.apply {
                minHeight = dp(42f)
                minimumHeight = dp(42f)
                textSize = 11.5f
                setPadding(dp(8f), 0, dp(8f), 0)
                applyTintedRoundedSurface(this, btnFill, btnStroke, radiusDp = 12f, strokeWidthDp = 1f)
                setTextColor(btnText)
            }
        }

        v<Button>("btnConnectBt")?.apply {
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            textSize = 11.5f
            setPadding(dp(8f), 0, dp(8f), 0)
        }

        val thresholdChipBg = if (dark) "#162032" else "#F8FAFC"
        val thresholdChipBorder = if (dark) "#293548" else "#E2E8F0"
        val thresholdChipText = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        listOf(
            "tvAlertCoolantValue",
            "tvAlertOilValue",
            "tvAlertEgtValue",
            "tvAlertVoltageValue"
        ).forEach { chipId ->
            v<TextView>(chipId)?.apply {
                minHeight = dp(34f)
                gravity = Gravity.CENTER
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = thresholdChipBg,
                    strokeHex = thresholdChipBorder,
                    radiusDp = 10f,
                    strokeWidthDp = 1f
                )
                setTextColor(thresholdChipText)
            }
        }
    }

    private suspend fun scanInsigniaModulesMultiProtocol() {
        if (!isConnected) {
            appendLog("Brak połączenia ELM327 do skanowania modułów.")
            return
        }
        if (isScanningMultiModules) {
            appendLog("Skaner modułów już trwa.")
            return
        }
        busMutex.withLock {
            isScanningMultiModules = true
            v<Button>("btnScanModules")?.isEnabled = false

            val activeList = mutableListOf<String>()
            val dtcsAll = mutableListOf<String>()

            try {
                withContext(Dispatchers.IO) {
                    sendCommandAndRead("AT H1", 140L, flushBefore = true)
                    sendCommandAndRead("AT CRA", 130L, flushBefore = false)
                    sendCommandAndRead("AT AR", 130L, flushBefore = false)

                    for (target in INSIGNIA_MODULE_TARGETS) {
                        if (!isConnected) break
                        sendCommandAndRead("AT SP ${target.protocol}", 170L, flushBefore = false)
                        sendCommandAndRead("AT SH ${target.txHeader}", 140L, flushBefore = false)
                        sendCommandAndRead("AT CRA ${target.rxFilter}", 140L, flushBefore = false)

                        val probe0100 = sendCommandAndRead("0100", 360L, flushBefore = false)
                        val probe2201 = if (!hasValidObdResponse(probe0100)) {
                            sendCommandAndRead("220100", 360L, flushBefore = false)
                        } else {
                            ""
                        }
                        val probe03 = sendCommandAndRead("03", 360L, flushBefore = false)

                        val responded = hasValidObdResponse(probe0100) ||
                            hasValidObdResponse(probe2201) ||
                            hasValidObdResponse(probe03)

                        if (responded) {
                            activeList.add("${target.name} (${target.txHeader}→${target.rxFilter})")
                            dtcsAll.addAll(parseDtcListFromHex(probe03, 0x43))
                        }
                    }
                }

                activeModulesCount = activeList.size
                multiModuleScanReport = activeList
                if (dtcsAll.isNotEmpty()) {
                    detectedDtcCodes = (detectedDtcCodes + dtcsAll).distinct()
                }

                v<TextView>("tvModulesSummary")?.text =
                    "Aktywne moduły: ${activeList.size}/${INSIGNIA_MODULE_TARGETS.size} · Wykryte DTC: ${detectedDtcCodes.size}"

                if (activeList.isNotEmpty()) {
                    appendLog("Moduły aktywne (${activeList.size}): ${activeList.joinToString(", ")}")
                } else {
                    appendLog("Skan wielomodułowy: brak odpowiedzi modułów (sprawdź zapłon i obsługę MS-CAN/SW-CAN).")
                }
            } finally {
                withContext(Dispatchers.IO) {
                    runCatching { restoreDefaultEngineBus() }
                }
                isScanningMultiModules = false
                v<Button>("btnScanModules")?.isEnabled = isConnected && !modulesScanner.isScanningModules
            }
        }
    }

    private fun hasValidObdResponse(raw: String): Boolean {
        if (raw.isBlank() ||
            raw.contains("NO DATA", true) ||
            raw.contains("ERROR", true) ||
            raw.contains("UNABLE", true) ||
            raw.contains("STOPPED", true)
        ) {
            return false
        }
        val parsed = ObdFrameParser.parseReply(raw, expectedHeader = null)
        if (parsed.isNegativeResponse) return false
        val clean = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (clean.length < 4) return false
        return clean.contains("41") || clean.contains("62") || clean.contains("43") || clean.contains("47")
    }

    private fun scanMode22DidsForA20Dth() {
        if (!isConnected) {
            appendLog("Brak połączenia ELM327 do skanowania DID-ów Mode 22.")
            return
        }
        uiScope.launch {
            busMutex.withLock {
                withContext(Dispatchers.IO) {
                    try {
                        restoreDefaultEngineBus()
                        val hits = mutableListOf<String>()
                        for (did in EXTENDED_A20DTH_DIDS) {
                            if (!isConnected) break
                            val resp = sendCommandAndRead(did, 200L, flushBefore = false)
                            val parsed = ObdFrameParser.parseReply(resp, expectedHeader = "7E8")
                            if (parsed.isNegativeResponse) {
                                Thread.sleep(20L)
                                continue
                            }
                            val didCode = did.removePrefix("22")
                            val fromParser = ObdFrameParser.extractDidPayload(parsed.payloadBytes, didCode)
                            val payload = fromParser ?: parseMode22PayloadBytes(resp, didCode)
                            if (payload.isNotEmpty()) {
                                val pHex = payload.joinToString(" ") { String.format(Locale.US, "%02X", it) }
                                val pDec = payload.joinToString(",") { it.toString() }
                                val u16 = if (payload.size >= 2) (payload[0] * 256) + payload[1] else null
                                val u16Part = u16?.let { " u16=$it" } ?: ""
                                hits.add("$did -> ${formatFullRawBytes(resp)} | DATA=[$pHex] (dec=[$pDec]$u16Part)")
                            }
                            Thread.sleep(20L)
                        }

                        withContext(Dispatchers.Main) {
                            if (hits.isEmpty()) {
                                appendLog("Skan Mode 22: brak odpowiedzi 62xx na liście kandydatów (${EXTENDED_A20DTH_DIDS.size} DID).")
                            } else {
                                appendLog("Skan Mode 22 — aktywne DID-y (${hits.size}/${EXTENDED_A20DTH_DIDS.size}):")
                                hits.forEach { appendLog("  $it") }
                            }
                        }
                    } finally {
                        runCatching { restoreDefaultEngineBus() }
                    }
                }
            }
        }
    }

    private fun extractHexBytesList(raw: String): List<Int> {
        val cleanHex = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (cleanHex.length < 2) return emptyList()
        val bytes = ArrayList<Int>(cleanHex.length / 2)
        for (i in 0 until cleanHex.length - 1 step 2) {
            val byteVal = cleanHex.substring(i, i + 2).toIntOrNull(16) ?: break
            bytes.add(byteVal)
        }
        return bytes
    }

    private fun formatFullRawBytes(raw: String): String {
        val compact = raw.replace("\n", " ").replace("\r", " ").trim()
        val bytes = extractHexBytesList(compact)
        if (bytes.isEmpty()) return "RAW=[$compact]"
        val hexSpaced = bytes.joinToString(" ") { String.format(Locale.US, "%02X", it) }
        val decList = bytes.joinToString(",") { it.toString() }
        return "RAW=[$hexSpaced] (${bytes.size}B dec=[$decList])"
    }

    private fun parseMode22PayloadBytes(raw: String, didHex: String): List<Int> {
        val parsed = ObdFrameParser.parseReply(raw, expectedHeader = "7E8")
        if (!parsed.isNegativeResponse && parsed.payloadBytes.isNotEmpty()) {
            ObdFrameParser.extractDidPayload(parsed.payloadBytes, didHex)?.let { return it }
        }
        val cleanHex = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        val needle = ("62" + didHex).uppercase(Locale.US)
        val idx = cleanHex.indexOf(needle)
        if (idx < 0) return emptyList()
        val payloadHex = cleanHex.substring(idx + needle.length)
        val out = ArrayList<Int>()
        for (i in 0 until payloadHex.length - 1 step 2) {
            val v = payloadHex.substring(i, i + 2).toIntOrNull(16) ?: break
            out.add(v)
        }
        return out
    }

    private fun buildDidChangeLines(pairs: List<Pair<String, String>>): List<String> {
        val out = mutableListOf<String>()
        for ((did, raw) in pairs) {
            val compact = raw.replace("\n", " ").replace("\r", " ").trim()
            if (compact.isBlank() ||
                compact == "NO DATA" ||
                compact == "NO_CONN" ||
                compact.startsWith("7F") ||
                compact.contains("7F22", ignoreCase = true)
            ) {
                continue
            }
            val parsed = ObdFrameParser.parseReply(compact, expectedHeader = "7E8")
            if (parsed.isNegativeResponse) {
                continue
            }
            val payload = if (did.startsWith("22")) {
                val didCode = did.removePrefix("22")
                ObdFrameParser.extractDidPayload(parsed.payloadBytes, didCode)
                    ?: parseMode22PayloadBytes(compact, didCode)
            } else {
                parsed.payloadBytes
            }
            if (payload.isEmpty() || (payload.size == 1 && payload[0] == 0xED)) {
                continue
            }
            val prev = lastActiveDidRaw[did]
            if (isFullDidTestLoggingEnabled || prev != compact) {
                lastActiveDidRaw[did] = compact
                val pHex = payload.joinToString(" ") { String.format(Locale.US, "%02X", it) }
                val pDec = payload.joinToString(",") { it.toString() }
                val u16 = if (payload.size >= 2) (payload[0] * 256) + payload[1] else null
                val u32 = if (payload.size >= 4) {
                    ((payload[0].toLong() and 0xFFL) shl 24) or
                        ((payload[1].toLong() and 0xFFL) shl 16) or
                        ((payload[2].toLong() and 0xFFL) shl 8) or
                        (payload[3].toLong() and 0xFFL)
                } else {
                    null
                }
                val u16Part = u16?.let { " u16=$it" } ?: ""
                val u32Part = u32?.let { " u32=$it" } ?: ""
                val payloadInfo = " | DATA=[$pHex] (dec=[$pDec]$u16Part$u32Part)"
                out.add("DID $did -> ${formatFullRawBytes(compact)}$payloadInfo")
            }
        }
        return out
    }

    private fun buildEngineHealthSnapshot(): DiagEngineHealthHelper.EngineHealthSnapshot {
        val mapVal = lastMapKpa
        val baroVal = lastBaroKpa
        val boost = when {
            mapVal != null && baroVal != null -> (mapVal - baroVal) / 100.0
            mapVal != null -> (mapVal - 101) / 100.0
            else -> null
        }
        return DiagEngineHealthHelper.EngineHealthSnapshot(
            connected = isConnected,
            rpm = lastRpm,
            speedKmh = lastSpeedKmh,
            boostBar = boost,
            mapKpa = mapVal,
            baroKpa = baroVal,
            mafGs = lastMafGs,
            intakeTempC = lastIntakeTempC,
            railBar = lastRailBar,
            egrPct = lastEgrPct,
            coolantC = lastCoolantC,
            oilTempC = lastOilTempC,
            voltageV = lastVoltageV,
            minCrankVoltageV = minCrankVoltageV,
            lastElmUpdateMs = lastElmUpdateMs
        )
    }

    private fun buildModulesSnapshot(): DiagModulesSummaryHelper.ModulesSnapshot {
        val modLines = if (multiModuleScanReport.isNotEmpty()) {
            multiModuleScanReport
        } else if (::modulesScanner.isInitialized) {
            val rawItems: Any? = runCatching {
                val field = modulesScanner.javaClass.declaredFields.firstOrNull { f ->
                    List::class.java.isAssignableFrom(f.type)
                }
                if (field != null) {
                    field.isAccessible = true
                    field.get(modulesScanner)
                } else {
                    val getter = modulesScanner.javaClass.methods.firstOrNull { m ->
                        m.parameterCount == 0 && List::class.java.isAssignableFrom(m.returnType)
                    }
                    getter?.invoke(modulesScanner)
                }
            }.getOrNull()

            (rawItems as? List<*>)?.mapNotNull { item ->
                item?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }.orEmpty()
        } else {
            emptyList()
        }

        return DiagModulesSummaryHelper.ModulesSnapshot(
            connected = isConnected,
            deviceLabel = selectedDeviceName ?: selectedDeviceAddress ?: "ELM327",
            dtcCodes = detectedDtcCodes,
            summaryTextUi = v<TextView>("tvModulesSummary")?.text?.toString()?.trim(),
            moduleLines = modLines
        )
    }

    private fun buildDpfSnapshot(): DiagDpfSummaryHelper.DpfSnapshot {
        val startMs = dpfRegenStartMs
        val elapsedLabel = if (isDpfRegenActive && startMs != null) {
            val sec = ((SystemClock.elapsedRealtime() - startMs) / 1000L).coerceAtLeast(0L)
            notifierAndExport.formatTripDuration(sec)
        } else {
            null
        }
        val diffKpaForSnapshot = (smoothDiffPressureKpa ?: lastDpfDiffPressureKpaDouble)?.toInt() ?: lastDpfDiffKpa
        val extraInfo = buildList {
            lastDpfSinceReplaceKm?.let { add("Od wymiany DPF (223276): $it km") }
            (smoothDiffPressureKpa ?: lastDpfDiffPressureKpaDouble)?.let {
                add("Różnica ciśnień (017A): ${"%.2f".format(Locale.US, it)} kPa")
            }
            lastDpfInterruptCount?.let { add("Przerwane wypalania (223047): $it") }
            addAll(extractDpfHistoryLines())
        }
        return DiagDpfSummaryHelper.DpfSnapshot(
            sootPct = lastSootPercent,
            distanceSinceRegenKm = lastDpfDistanceKm,
            diffPressureKpa = diffKpaForSnapshot,
            egtC = (smoothEgtC?.toInt()) ?: lastEgtC,
            regenActive = isDpfRegenActive,
            activeElapsedLabel = elapsedLabel,
            speedKmh = lastSpeedKmh,
            rpm = lastRpm,
            historyEntries = extraInfo
        )
    }

    private fun extractDpfHistoryLines(): List<String> {
        if (!::dpfController.isInitialized) return emptyList()
        val rawItems: Any? = runCatching {
            val field = dpfController.javaClass.declaredFields.firstOrNull { f ->
                List::class.java.isAssignableFrom(f.type)
            }
            if (field != null) {
                field.isAccessible = true
                field.get(dpfController)
            } else {
                val getter = dpfController.javaClass.methods.firstOrNull { m ->
                    m.parameterCount == 0 && List::class.java.isAssignableFrom(m.returnType)
                }
                getter?.invoke(dpfController)
            }
        }.getOrNull()

        val list = rawItems as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            if (item == null) return@mapNotNull null
            val formatted = runCatching {
                item.javaClass.methods.firstOrNull { m ->
                    m.parameterCount == 0 && m.name in listOf("toSummaryString", "formatLine", "toReadableString")
                }?.invoke(item)?.toString()
            }.getOrNull()
            (formatted ?: item.toString()).trim().takeIf { it.isNotEmpty() }
        }
    }

    private fun buildSessionSnapshot(): DiagSessionSummaryHelper.SessionSnapshot {
        val dist = tripController.tripDistanceKm
        val fuel = tripController.tripFuelLiters
        val avg100 = if (dist > 0.05) (fuel / dist) * 100.0 else 0.0
        return DiagSessionSummaryHelper.SessionSnapshot(
            deviceLabel = selectedDeviceName ?: selectedDeviceAddress ?: "ELM327",
            connected = isConnected,
            tripDistanceKm = dist,
            tripFuelLiters = fuel,
            tripAvgFuel100 = avg100,
            lastSpeedKmh = lastSpeedKmh,
            coolantC = lastCoolantC,
            oilTempC = lastOilTempC,
            egtC = lastEgtC,
            voltageV = lastVoltageV,
            sootPct = lastSootPercent,
            dpfDistanceKm = lastDpfDistanceKm,
            regenActive = isDpfRegenActive,
            dtcCodes = detectedDtcCodes,
            elmRttMs = lastElmRttMs,
            elmOkCount = elmOkCount,
            elmErrCount = elmErrCount
        )
    }

    private fun applyProgressBarLevel(bar: ProgressBar, percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        bar.max = 100
        bar.progress = clamped
        val drawable = bar.progressDrawable ?: return
        val mutated = drawable.mutate()
        if (mutated is LayerDrawable) {
            val fg = mutated.findDrawableByLayerId(android.R.id.progress)
            fg?.level = clamped * 100
            mutated.level = clamped * 100
        } else {
            mutated.level = clamped * 100
        }
        bar.invalidate()
    }

    private fun styleDpfBigBar(dark: Boolean) {
        val bar = v<ProgressBar>("dpfBigBar") ?: return
        val density = resources.displayMetrics.density
        val targetHeightPx = (20f * density).toInt().coerceAtLeast(18)
        val lp = bar.layoutParams
        if (lp != null && lp.height != targetHeightPx) {
            lp.height = targetHeightPx
            bar.layoutParams = lp
        }

        val pct = (lastSootPercent ?: bar.progress).coerceIn(0, 100)
        val radiusPx = targetHeightPx / 2f
        val trackColor = Color.parseColor(if (dark) "#1E293B" else "#F1F5F9")
        val fillColor = Color.parseColor(
            customColors[ColorTargetSlot.PROGRESS_BAR] ?: when {
                isDpfRegenActive -> "#F59E0B"
                pct >= 85 -> "#DC2626"
                pct >= 70 -> "#EA580C"
                dark -> "#38BDF8"
                else -> "#2563EB"
            }
        )
        val borderColor = Color.parseColor(if (dark) "#293548" else "#E2E8F0")

        val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(trackColor)
            setStroke((1.0f * density).toInt().coerceAtLeast(1), borderColor)
        }
        val fgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
        }
        val clipFg = ClipDrawable(fgDrawable, Gravity.START, ClipDrawable.HORIZONTAL)
        val layer = LayerDrawable(arrayOf(bgDrawable, clipFg)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        bar.progressTintList = null
        bar.progressBackgroundTintList = null
        bar.background = null
        bar.progressDrawable = layer
        applyProgressBarLevel(bar, pct)
        bar.requestLayout()
    }

    private fun styleOilIntervalBar(dark: Boolean) {
        val bar = v<ProgressBar>("progressOilLife") ?: return
        val density = resources.displayMetrics.density
        val targetHeightPx = (22f * density).toInt().coerceAtLeast(18)
        val lp = bar.layoutParams
        if (lp != null && lp.height != targetHeightPx) {
            lp.height = targetHeightPx
            bar.layoutParams = lp
        }

        val currentProgress = (lastOilLifePct ?: bar.progress).coerceIn(0, 100)
        val pillRadiusPx = targetHeightPx / 2f
        val trackFillColor = Color.parseColor(if (dark) "#1E293B" else "#F1F5F9")
        val progressFillColor = Color.parseColor(
            customColors[ColorTargetSlot.PROGRESS_BAR] ?: when {
                currentProgress >= 90 -> if (dark) "#EF4444" else "#DC2626"
                currentProgress >= 75 -> if (dark) "#F59E0B" else "#D97706"
                else -> if (dark) "#38BDF8" else "#2563EB"
            }
        )
        val borderColor = Color.parseColor(if (dark) "#293548" else "#E2E8F0")

        val bgPill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillRadiusPx
            setColor(trackFillColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
        }
        val fgPill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillRadiusPx
            setColor(progressFillColor)
        }
        val clipProgress = ClipDrawable(fgPill, Gravity.START, ClipDrawable.HORIZONTAL)
        val layerDrawable = LayerDrawable(arrayOf(bgPill, clipProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        bar.progressTintList = null
        bar.progressBackgroundTintList = null
        bar.background = null
        bar.progressDrawable = layerDrawable
        applyProgressBarLevel(bar, currentProgress)
        bar.requestLayout()
    }

    private fun styleBrightGreenSeekBar(seekBar: SeekBar?, dark: Boolean) {
        if (seekBar == null) return
        val accentHex = customHex(
            ColorTargetSlot.SLIDER,
            customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB")
        )
        val tint = ColorStateList.valueOf(Color.parseColor(accentHex))
        val trackBg = ColorStateList.valueOf(Color.parseColor(if (dark) "#293548" else "#E2E8F0"))
        seekBar.progressTintList = tint
        seekBar.thumbTintList = tint
        seekBar.progressBackgroundTintList = trackBg
        runCatching {
            DiagUiHelpers.styleModernSeekBar(seekBar, Color.parseColor(accentHex), dark)
        }
        seekBar.progressTintList = tint
        seekBar.thumbTintList = tint
    }

    private fun styleBlueSettingsTab(tabView: View?, dark: Boolean) {
        if (tabView == null) return
        applyTintedRoundedSurface(
            target = tabView,
            fillHex = customHex(ColorTargetSlot.GROUP_HEADER, if (dark) "#162032" else "#FFFFFF"),
            strokeHex = if (dark) "#293548" else "#E2E8F0",
            radiusDp = 14f,
            strokeWidthDp = 1f
        )
        val titleColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val subtitleColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))

        fun tintChildren(group: ViewGroup, isFirstTitle: Boolean) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                when (child) {
                    is TextView -> {
                        child.setTextColor(if (isFirstTitle) titleColor else subtitleColor)
                    }
                    is ViewGroup -> tintChildren(child, isFirstTitle = false)
                }
            }
        }

        if (tabView is TextView) {
            tabView.setTextColor(titleColor)
        } else if (tabView is ViewGroup) {
            tintChildren(tabView, isFirstTitle = true)
        }
    }

    private fun tintSectionBannerText(bannerView: View?, titleColorHex: String, arrowColorHex: String) {
        if (bannerView == null) return
        val titleColor = Color.parseColor(titleColorHex)
        val arrowColor = Color.parseColor(arrowColorHex)

        fun walk(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                when (child) {
                    is TextView -> {
                        val txt = child.text?.toString()?.trim().orEmpty()
                        val isArrow = txt == "▼" || txt == "▲"
                        child.setTextColor(if (isArrow) arrowColor else titleColor)
                    }
                    is ViewGroup -> walk(child)
                }
            }
        }

        if (bannerView is TextView) {
            bannerView.setTextColor(titleColor)
        } else if (bannerView is ViewGroup) {
            walk(bannerView)
        }
    }

    private fun styleCardCleanReference(target: View?, bgHex: String, borderHex: String, radiusDp: Float = 16f) {
        if (target == null) return
        runCatching {
            DiagUiHelpers.styleRoundedCard(target, Color.parseColor(bgHex), Color.parseColor(borderHex), radiusDp = radiusDp)
        }
        applyTintedRoundedSurface(
            target = target,
            fillHex = bgHex,
            strokeHex = borderHex,
            radiusDp = radiusDp,
            strokeWidthDp = 1f
        )
    }

    private fun applyThemeAdaptiveTextAndFrames(dark: Boolean) {
        val bannerTitleHex = customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A")
        val bannerArrowHex = customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B")
        val valueColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val subColor = Color.parseColor(customHex(ColorTargetSlot.TEXT_SECONDARY, if (dark) "#94A3B8" else "#64748B"))
        val cardBgHex = customHex(ColorTargetSlot.TILE_CARD, if (dark) "#111827" else "#FFFFFF")
        val cardFrameHex = if (dark) "#293548" else "#E2E8F0"
        val accentHex = customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB")

        listOf(
            "btnToggleDpfSection",
            "btnToggleTripSection",
            "btnToggleOilSection",
            "btnToggleModulesSection",
            "btnToggleChartsSection",
            "btnToggleLogsSection"
        ).forEach { id ->
            tintSectionBannerText(
                bannerView = v<View>(id),
                titleColorHex = bannerTitleHex,
                arrowColorHex = bannerArrowHex
            )
        }

        listOf(
            "cardRpm", "cardSpeed",
            "cardTurbo", "cardVoltage", "cardFuelTank", "cardIntakeTemp",
            "cardCoolant", "cardOilTemp",
            "cardInstantFuel", "cardTripCurrent", "cardLastTrip", "cardTripHistory",
            "cardOilInterval", "cardOilDetail", "cardDpfSoot", "cardDpfRegen", "cardDpfDistance",
            "cardDpfTemp", "cardDpfDiff"
        ).forEach { id ->
            styleCardCleanReference(
                target = v<View>(id),
                bgHex = cardBgHex,
                borderHex = cardFrameHex,
                radiusDp = 16f
            )
        }

        listOf(
            "tvRpmValue",
            "tvSpeedValue",
            "tvRpmLabel",
            "tvSpeedLabel",
            "tvTurboValue",
            "tvVoltageValue",
            "tvFuelTankValue",
            "tvIntakeTempValue",
            "tvCoolantValue",
            "tvOilTempValue",
            "tvInstantFuel100",
            "tvTripAvgFuel",
            "tvLastTripFuel",
            "tvDpfSootValue",
            "tvDpfDistanceValue",
            "tvDpfTempValue",
            "tvDpfDiffValue",
            "tvOilLifePercent",
            "tvOilDetailValue",
            "tvRailPressure",
            "tvEgrAndIat",
            "tvMinCrankVoltage",
            "tvElmPerfStats"
        ).forEach { id ->
            v<TextView>(id)?.setTextColor(valueColor)
        }

        listOf(
            "tvRpmSub",
            "tvSpeedUnit",
            "tvMapBaroSub",
            "tvOilLifeStatus",
            "tvDpfStateSubtitle",
            "tvSelectedChartStats",
            "tvSelectedChartMinMax"
        ).forEach { id ->
            v<TextView>(id)?.setTextColor(subColor)
        }

        v<TextView>("tvGearBadge")?.apply {
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (dark) "#172554" else "#EFF6FF",
                strokeHex = accentHex,
                radiusDp = 8f,
                strokeWidthDp = 1f
            )
            setTextColor(Color.parseColor(customColors[ColorTargetSlot.TEXT_PRIMARY] ?: if (dark) "#93C5FD" else "#1D4ED8"))
        }

        v<View>("btnToggleTripHistory")?.let { histBanner ->
            applyTintedRoundedSurface(
                target = histBanner,
                fillHex = customHex(ColorTargetSlot.GROUP_HEADER, if (dark) "#162032" else "#F8FAFC"),
                strokeHex = cardFrameHex,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            if (histBanner is TextView) {
                histBanner.setTextColor(valueColor)
            } else if (histBanner is ViewGroup) {
                for (i in 0 until histBanner.childCount) {
                    val child = histBanner.getChildAt(i)
                    if (child is TextView) {
                        child.setTextColor(valueColor)
                    }
                }
            }
        }

        v<TextView>("tvSelectedBtDevice")?.apply {
            setTextColor(valueColor)
            applyTintedRoundedSurface(
                target = this,
                fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#162032" else "#F8FAFC"),
                strokeHex = cardFrameHex,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
        }
        v<TextView>("tvDayNightBadge")?.apply {
            setTextColor(Color.parseColor(customColors[ColorTargetSlot.TEXT_PRIMARY] ?: if (dark) "#93C5FD" else "#1D4ED8"))
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (dark) "#172554" else "#EFF6FF",
                strokeHex = accentHex,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
        }

        listOf(
            "btnSaveTrip",
            "btnResetTrip",
            "btnScanDtc",
            "btnClearDtc"
        ).forEach { id ->
            v<View>(id)?.let { btnView ->
                applyTintedRoundedSurface(
                    target = btnView,
                    fillHex = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#162032" else "#F8FAFC"),
                    strokeHex = cardFrameHex,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                if (btnView is TextView) {
                    btnView.setTextColor(valueColor)
                }
            }
        }

        updateGaugeVisual(
            gaugeView = v<View>("gaugeRpm"),
            value = smoothRpm.toFloat(),
            minValue = 0f,
            maxValue = 5000f,
            dark = dark
        )
        updateGaugeVisual(
            gaugeView = v<View>("gaugeSpeed"),
            value = smoothSpeedKmh.toFloat(),
            minValue = 0f,
            maxValue = 260f,
            dark = dark
        )

        applyTypographyRecursively(binding.root)
    }

    private fun updateSoundControlsUi() {
        val dark = isDarkThemeActive()
        val enabled = soundController.soundsEnabled
        val activeBlue = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        v<TextView>("tvSoundSummarySub")?.text =
            if (enabled) "Dźwięk · Głośność: $soundVolumePct%" else "Wyciszono · Głośność: $soundVolumePct%"
        v<TextView>("tvSoundVolumeLabel")?.text = "Głośność dźwięków: $soundVolumePct%"

        v<Button>("btnMuteSound")?.apply {
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (!enabled) activeBlue else inactiveBg,
                strokeHex = if (!enabled) activeBlue else inactiveBorder,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(if (!enabled) Color.WHITE else inactiveText)
        }
        v<Button>("btnToggleSoundAlerts")?.apply {
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (enabled) activeBlue else inactiveBg,
                strokeHex = if (enabled) activeBlue else inactiveBorder,
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(if (enabled) Color.WHITE else inactiveText)
        }
    }

    private fun updateThemeButtonsUi() {
        val dark = isDarkThemeActive()
        val activeBlue = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        val dayNightText = if (isAutoDaytimeNow()) "Dzień" else "Noc"
        v<TextView>("tvThemeScheduleHint")?.text =
            "Tryb: ${when (themeMode) {
                ThemeMode.AUTO -> "Auto ($dayNightText)"
                ThemeMode.LIGHT -> "Jasny"
                ThemeMode.DARK -> "Ciemny"
            }} · Auto: dzień 06:00–18:59, noc 19:00–05:59"

        listOf(
            "btnThemeLight" to ThemeMode.LIGHT,
            "btnThemeDark" to ThemeMode.DARK,
            "btnThemeAuto" to ThemeMode.AUTO
        ).forEach { (id, mode) ->
            v<Button>(id)?.apply {
                val sel = themeMode == mode
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (sel) activeBlue else inactiveBg,
                    strokeHex = if (sel) activeBlue else inactiveBorder,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                setTextColor(if (sel) Color.WHITE else inactiveText)
            }
        }
    }

    private fun updateDiagnosticsSubTabUi() {
        val dark = isDarkThemeActive()
        v<View>("layoutDtcSensorsTab")?.visibility = if (isAllModulesTabSelected) View.GONE else View.VISIBLE
        v<View>("layoutAllModulesTab")?.visibility = if (isAllModulesTabSelected) View.VISIBLE else View.GONE

        val activeBg = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        v<Button>("btnTabDtcSensors")?.apply {
            val sel = !isAllModulesTabSelected
            applyTintedRoundedSurface(this, if (sel) activeBg else inactiveBg, if (sel) activeBg else inactiveBorder, 12f)
            setTextColor(if (sel) Color.WHITE else inactiveText)
        }
        v<Button>("btnTabAllModules")?.apply {
            val sel = isAllModulesTabSelected
            applyTintedRoundedSurface(this, if (sel) activeBg else inactiveBg, if (sel) activeBg else inactiveBorder, 12f)
            setTextColor(if (sel) Color.WHITE else inactiveText)
        }
    }

    private fun updateChartChipStyles() {
        val dark = isDarkThemeActive()
        val activeBg = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")

        val chipIds = listOf(
            "btnChartSpeed" to ChartMetric.SPEED,
            "btnChartFuel" to ChartMetric.FUEL_100,
            "btnChartFuelHour" to ChartMetric.FUEL_HOUR,
            "btnChartEgt" to ChartMetric.EGT,
            "btnChartDpf" to ChartMetric.DPF,
            "btnChartBoost" to ChartMetric.BOOST,
            "btnChartRail" to ChartMetric.RAIL,
            "btnChartVoltage" to ChartMetric.VOLTAGE,
            "btnChartMaf" to ChartMetric.MAF
        )
        chipIds.forEach { (id, metric) ->
            v<Button>(id)?.apply {
                val selected = metric == selectedChartMetric
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (selected) activeBg else inactiveBg,
                    strokeHex = if (selected) activeBg else inactiveBorder,
                    radiusDp = 12f
                )
                setTextColor(if (selected) Color.WHITE else inactiveText)
            }
        }
    }

    private fun pushChartSample(metric: ChartMetric, value: Float) {
        if (value.isNaN() || value.isInfinite()) return
        val deque = metricHistoryMap.getOrPut(metric) { ArrayDeque() }
        if (deque.size >= 100) {
            deque.removeFirst()
        }
        deque.addLast(value)
        if (metric == selectedChartMetric) {
            refreshSelectedChartView()
        }
    }

    private fun formatMetricValue(metric: ChartMetric, value: Float): String {
        val formatted = when (metric.decimals) {
            0 -> value.toInt().toString()
            1 -> "%.1f".format(Locale.US, value).replace('.', ',')
            else -> "%.2f".format(Locale.US, value).replace('.', ',')
        }
        return "$formatted ${metric.unit}"
    }

    private fun refreshSelectedChartView() {
        val list = metricHistoryMap[selectedChartMetric]?.toList().orEmpty()
        val chartView = v<View>("liveMetricChart")
        invokeViewMethod(chartView, "setSamples", list)
        invokeViewMethod(chartView, "setData", list)
        invokeViewMethod(chartView, "setValues", list)
        invokeViewMethod(chartView, "setBarStyle", chartStyleMode == 1)
        invokeViewMethod(chartView, "setDarkMode", isDarkThemeActive())

        if (list.isEmpty()) {
            v<TextView>("tvSelectedChartStats")?.text = "${selectedChartMetric.label} · Teraz: — · Śr: —"
            v<TextView>("tvSelectedChartMinMax")?.text = "Min: — · Max: — (0/100)"
        } else {
            val nowVal = list.last()
            val avgVal = list.average().toFloat()
            val minVal = list.minOrNull() ?: nowVal
            val maxVal = list.maxOrNull() ?: nowVal
            v<TextView>("tvSelectedChartStats")?.text =
                "${selectedChartMetric.label} · Teraz: ${formatMetricValue(selectedChartMetric, nowVal)} · " +
                    "Śr: ${formatMetricValue(selectedChartMetric, avgVal)}"
            v<TextView>("tvSelectedChartMinMax")?.text =
                "Min: ${formatMetricValue(selectedChartMetric, minVal)} · " +
                    "Max: ${formatMetricValue(selectedChartMetric, maxVal)} (${list.size}/100)"
        }
    }

    private fun showNumberInputDialog(
        title: String,
        currentValue: String,
        isDecimal: Boolean,
        onConfirm: (String) -> Unit
    ) {
        if (!canShowDialog()) return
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

    private fun applyTintedRoundedSurface(
        target: View?,
        fillHex: String,
        strokeHex: String,
        radiusDp: Float = 16f,
        strokeWidthDp: Float = 1.0f
    ) {
        if (target == null) return
        if (target is Button) {
            target.backgroundTintList = null
        }
        val density = resources.displayMetrics.density
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
        target.background = drawable
    }

    private fun applyThemeNow() {
        val dark = isDarkThemeActive()
        val bgScreen = Color.parseColor(customHex(ColorTargetSlot.SCREEN_BG, if (dark) "#0B0F17" else "#F4F6F8"))
        val bgCard = customHex(ColorTargetSlot.TILE_CARD, if (dark) "#111827" else "#FFFFFF")
        val settingsPanelBg = customHex(ColorTargetSlot.SETTINGS_PANEL, if (dark) "#162032" else "#F8FAFC")
        val settingsInnerCardBg = customHex(ColorTargetSlot.SUBGROUP_BOX, if (dark) "#111827" else "#FFFFFF")
        val stroke = if (dark) "#293548" else "#E2E8F0"
        val textPrimary = Color.parseColor(customHex(ColorTargetSlot.TEXT_PRIMARY, if (dark) "#F8FAFC" else "#0F172A"))
        val accent = Color.parseColor(customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#38BDF8" else "#2563EB"))

        v<View>("rootLayout")?.setBackgroundColor(bgScreen)
        binding.root.setBackgroundColor(bgScreen)
        window.decorView.setBackgroundColor(bgScreen)

        v<TextView>("tvPollIntervalValue")?.setTextColor(textPrimary)
        v<TextView>("tvMafFactorValue")?.setTextColor(textPrimary)
        v<TextView>("tvRawLog")?.setTextColor(textPrimary)
        v<TextView>("tvModulesSummary")?.setTextColor(textPrimary)
        v<TextView>("tvSoundVolumeLabel")?.setTextColor(textPrimary)

        listOf(
            "cardHeader", "cardRpm", "cardSpeed",
            "cardTurbo", "cardVoltage", "cardFuelTank", "cardIntakeTemp",
            "cardCoolant", "cardOilTemp",
            "cardInstantFuel", "cardTripCurrent", "cardLastTrip", "cardTripHistory",
            "cardOilInterval", "cardOilDetail", "cardDpfSoot", "cardDpfRegen", "cardDpfDistance",
            "cardDpfTemp", "cardDpfDiff", "layoutChartsSectionContent",
            "layoutModulesSectionContent", "layoutLogsSectionContent"
        ).forEach { name ->
            styleCardCleanReference(v<View>(name), bgCard, stroke, radiusDp = 16f)
        }

        v<ViewGroup>("layoutSplashOverlay")?.let { overlay ->
            styleSplashOverlayTileLook(overlay, dark)
        }

        applyTintedRoundedSurface(
            target = v<View>("layoutSettingsPanel"),
            fillHex = settingsPanelBg,
            strokeHex = stroke,
            radiusDp = 16f,
            strokeWidthDp = 1f
        )

        listOf("layoutThemeGroupContent", "layoutSoundGroupContent", "layoutObdAlertsGroupContent").forEach { groupId ->
            applyTintedRoundedSurface(
                target = v<View>(groupId),
                fillHex = settingsInnerCardBg,
                strokeHex = stroke,
                radiusDp = 14f,
                strokeWidthDp = 1f
            )
        }

        applyTintedRoundedSurface(
            target = v<View>("btnToggleSettings"),
            fillHex = bgCard,
            strokeHex = stroke,
            radiusDp = 14f,
            strokeWidthDp = 1f
        )
        v<TextView>("btnToggleSettings")?.setTextColor(textPrimary)

        applyTintedRoundedSurface(
            target = v<View>("tvSelectedBtDevice"),
            fillHex = settingsPanelBg,
            strokeHex = stroke,
            radiusDp = 12f,
            strokeWidthDp = 1f
        )
        val selectBtFill = if (dark) "#172554" else "#EFF6FF"
        val selectBtStroke = customHex(ColorTargetSlot.GAUGE_ACCENT, if (dark) "#2563EB" else "#BFDBFE")
        applyTintedRoundedSurface(
            target = v<View>("btnSelectBtDevice"),
            fillHex = selectBtFill,
            strokeHex = selectBtStroke,
            radiusDp = 12f,
            strokeWidthDp = 1f
        )
        v<Button>("btnSelectBtDevice")?.setTextColor(
            Color.parseColor(if (isHexLightColor(selectBtFill)) "#0F172A" else "#F8FAFC")
        )

        applyTintedRoundedSurface(
            target = v<View>("btnDisconnectBtQuick"),
            fillHex = settingsPanelBg,
            strokeHex = stroke,
            radiusDp = 12f,
            strokeWidthDp = 1f
        )
        v<Button>("btnDisconnectBtQuick")?.setTextColor(textPrimary)

        listOf(
            "btnToggleDpfSection",
            "btnToggleTripSection",
            "btnToggleOilSection",
            "btnToggleModulesSection",
            "btnToggleChartsSection",
            "btnToggleLogsSection"
        ).forEach { secId ->
            applyTintedRoundedSurface(
                target = v<View>(secId),
                fillHex = bgCard,
                strokeHex = stroke,
                radiusDp = 16f,
                strokeWidthDp = 1f
            )
        }

        listOf("btnToggleThemeGroup", "btnToggleSoundGroup", "btnToggleObdAlertsGroup").forEach { id ->
            styleBlueSettingsTab(v<View>(id), dark)
        }
        ensureBrightnessSectionInSettings()
        ensureVoltageCalibrationInSettings()
        ensureElmInterfaceSectionInSettings()
        ensureColorAndFontTabInSettings()
        normalizeSettingsProportions(dark)
        syncVoltageCalibrationUi()
        syncElmInterfaceSectionUi()
        syncColorAndFontTabUi()

        v<SeekBar>("seekPollInterval")?.let { DiagUiHelpers.styleModernSeekBar(it, accent, dark) }
        v<SeekBar>("seekMafFactor")?.let { DiagUiHelpers.styleModernSeekBar(it, accent, dark) }
        styleBrightGreenSeekBar(v<SeekBar>("seekSoundVolume"), dark)
        styleDpfBigBar(dark)
        styleOilIntervalBar(dark)

        refreshAlertLabels()
        refreshChartStyleButton()

        normalizeMainTilesGrid()
        updateThemeButtonsUi()
        updateSoundControlsUi()
        updateDiagnosticsSubTabUi()
        updateChartChipStyles()
        refreshSelectedChartView()
        applyThemeAdaptiveTextAndFrames(dark)

        runCatching {
            dpfController.updateStatsUi()
            tripController.updateTripUi()
            tripController.renderTripHistory()
            updateOilUi(oilTemp = lastOilTempC, oilLifePct = lastOilLifePct)
            modulesScanner.refreshModuleCardsTheme()
        }
        attachDpfScanButton()
        attachObdLogCsvButton()
        applyTypographyRecursively(binding.root)
    }

    private fun ensureBluetoothPermissionsIfNeeded(autoConnectAfterGrant: Boolean) {
        ensureNotificationPermissionIfNeeded()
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
            runCatching {
                requestBtPermissionsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        if (!canShowDialog()) return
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
                selectedDeviceName = chosen.name ?: "ELM327"
                savePreferences()
                updateSelectedDeviceLabel()
                syncElmInterfaceSectionUi()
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
        reconnectTriggeredForDisconnect.set(false)
        autoSavedCurrentSession = false
        lastAccumulatedTripKmForOil = tripController.tripDistanceKm.coerceAtLeast(0.0)
        reconnectJob?.cancel()
        pollJob?.cancel()
        fastGaugeJob?.cancel()
        updateConnectionUi(connected = false, statusLabel = "Łączenie...")

        uiScope.launch {
            busMutex.withLock {
                withContext(Dispatchers.IO) {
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
                            btInput?.let { drainInputBuffer(it, settleMs = 60L) }
                        }

                        isConnected = true
                        elmSessionStartMs = SystemClock.elapsedRealtime()
                        initElm327Sequence()

                        withContext(Dispatchers.Main) {
                            updateConnectionUi(connected = true, statusLabel = "Połączono")
                            syncElmInterfaceSectionUi()
                            playSoundSafe("BT_CONNECTED", "CONNECTED", "ALERT_WARNING")
                            appendLog("Połączono z ELM327 [$address].")
                        }
                        startFastGaugeLoop()
                        startPollingLoop()
                    } catch (e: Exception) {
                        closeSocketQuietly()
                        isConnected = false
                        elmSessionStartMs = null
                        withContext(Dispatchers.Main) {
                            updateConnectionUi(connected = false, statusLabel = "Błąd połączenia")
                            syncElmInterfaceSectionUi()
                            appendLog("Nie udało się połączyć: ${e.message ?: e.javaClass.simpleName}")
                        }
                        scheduleAutoReconnectIfNeeded()
                    }
                }
            }
        }
    }

    private fun initElm327Sequence() {
        val resetResp = sendCommandAndRead("AT Z", 450L, flushBefore = true)
        Thread.sleep(100L)
        uiScope.launch(Dispatchers.Main) {
            appendLog("AT INIT AT Z -> ${formatFullRawBytes(resetResp)}")
        }

        val fwResp = sendCommandAndRead("AT I", 140L, flushBefore = false)
        elmFirmwareInfo = fwResp.lines().firstOrNull()?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("NO DATA", ignoreCase = true)
        }

        val baseCmds = listOf(
            "AT E0" to 110L,
            "AT L0" to 110L,
            "AT S0" to 110L,
            "AT H0" to 110L,
            "AT AT 1" to 110L,
            "AT ST 18" to 110L,
            "AT SP 6" to 160L,
            "AT SH 7E0" to 120L,
            "AT CRA 7E8" to 120L,
            "0100" to 240L,
            "010C" to 180L,
            "223275" to 200L,
            "017A" to 220L
        )

        var protocolOk = false
        for ((cmd, wait) in baseCmds) {
            val resp = sendCommandAndRead(cmd, wait, flushBefore = false)
            val clean = resp.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
            if (cmd == "0100" && clean.contains("4100")) {
                protocolOk = true
            }
            uiScope.launch(Dispatchers.Main) {
                appendLog("AT INIT $cmd -> ${formatFullRawBytes(resp)}")
            }
        }

        if (!protocolOk) {
            val fallbackResp = sendCommandAndRead("AT SP 0", 260L, flushBefore = false)
            val headerResp = sendCommandAndRead("AT SH 7E0", 130L, flushBefore = false)
            val craResp = sendCommandAndRead("AT CRA 7E8", 130L, flushBefore = false)
            val probeResp = sendCommandAndRead("010C", 260L, flushBefore = false)
            uiScope.launch(Dispatchers.Main) {
                appendLog("AT FALLBACK AT SP 0 -> $fallbackResp | SH -> $headerResp | CRA -> $craResp | 010C -> $probeResp")
            }
        }

        val dpResp = sendCommandAndRead("AT DP", 140L, flushBefore = false)
        elmProtocolInfo = dpResp.lines().firstOrNull()?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("NO DATA", ignoreCase = true)
        }
    }

    private fun restoreDefaultEngineBus() {
        sendCommandAndRead("AT SP 6", 150L, flushBefore = false)
        sendCommandAndRead("AT H0", 110L, flushBefore = false)
        sendCommandAndRead("AT SH 7E0", 110L, flushBefore = false)
        sendCommandAndRead("AT CRA 7E8", 110L, flushBefore = false)
    }

    private fun ensureEngineHeaderActive() {
        sendCommandAndRead("AT H0", 100L, flushBefore = false)
        sendCommandAndRead("AT SH 7E0", 100L, flushBefore = false)
        sendCommandAndRead("AT CRA 7E8", 100L, flushBefore = false)
    }

    private fun startFastGaugeLoop() {
        fastGaugeJob?.cancel()
        fastGaugeJob = uiScope.launch(Dispatchers.IO) {
            while (isActive && isConnected) {
                if (!busMutex.isLocked && !isBusyScanner()) {
                    val rpmRaw = sendCommandAndRead("010C", 120L, flushBefore = false)
                    val spdRaw = sendCommandAndRead("010D", 120L, flushBefore = false)
                    val parsedRpm = parsePid010CRpm(rpmRaw)
                    val parsedSpd = parsePid010DSpeed(spdRaw)
                    if (parsedRpm != null) lastRpm = parsedRpm
                    if (parsedSpd != null) lastSpeedKmh = parsedSpd

                    val alphaRpm = 0.45
                    val alphaSpd = 0.45
                    smoothRpm = if (smoothRpm == 0.0 && lastRpm > 0.0) {
                        lastRpm
                    } else {
                        smoothRpm + alphaRpm * (lastRpm - smoothRpm)
                    }
                    smoothSpeedKmh += alphaSpd * (lastSpeedKmh.toDouble() - smoothSpeedKmh)

                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            val dark = isDarkThemeActive()
                            val dispRpm = smoothRpm.toInt()
                            val dispSpd = smoothSpeedKmh.toInt()
                            v<TextView>("tvRpmValue")?.text = dispRpm.toString()
                            v<TextView>("tvRpmSub")?.text =
                                "OBR./MIN ×1000: ${"%.1f".format(Locale.US, smoothRpm / 1000.0).replace('.', ',')}"
                            updateGaugeVisual(
                                gaugeView = v<View>("gaugeRpm"),
                                value = smoothRpm.toFloat(),
                                minValue = 0f,
                                maxValue = 5000f,
                                dark = dark
                            )

                            v<TextView>("tvSpeedValue")?.text = dispSpd.toString()
                            v<TextView>("tvGearBadge")?.text = estimateGear(smoothRpm, dispSpd)
                            updateGaugeVisual(
                                gaugeView = v<View>("gaugeSpeed"),
                                value = smoothSpeedKmh.toFloat(),
                                minValue = 0f,
                                maxValue = 260f,
                                dark = dark
                            )
                        }
                    }
                }
                delay(70L)
            }
        }
    }

    private fun startPollingLoop() {
        pollJob?.cancel()
        pollJob = uiScope.launch(Dispatchers.IO) {
            while (isActive && isConnected) {
                if (!busMutex.isLocked && !isBusyScanner()) {
                    pollLiveTelemetryOnce()
                }
                delay(pollIntervalMs)
            }
        }
    }

    private fun extractHexStreamDataBytes(raw: String, serviceHex: String, pidOrDidHex: String): List<Int> {
        if (raw.isBlank() || raw.contains("NO DATA", true) || raw.contains("ERROR", true)) {
            return emptyList()
        }
        val cleanHex = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (cleanHex.length < 4) return emptyList()

        val needle = (serviceHex + pidOrDidHex).uppercase(Locale.US)
        val idx = cleanHex.indexOf(needle)
        if (idx >= 0) {
            val start = idx + needle.length
            val tail = cleanHex.substring(start)
            val out = ArrayList<Int>(tail.length / 2)
            for (i in 0 until tail.length - 1 step 2) {
                val b = tail.substring(i, i + 2).toIntOrNull(16) ?: break
                out.add(b)
            }
            if (out.isNotEmpty()) return out
        }

        val idx7E8 = cleanHex.indexOf("7E8")
        if (idx7E8 >= 0 && idx7E8 + 6 <= cleanHex.length) {
            val tail = cleanHex.substring(idx7E8 + 6)
            val out = ArrayList<Int>(tail.length / 2)
            for (i in 0 until tail.length - 1 step 2) {
                val b = tail.substring(i, i + 2).toIntOrNull(16) ?: break
                out.add(b)
            }
            return out
        }
        return emptyList()
    }

    private fun parseDiffPressure017AKpa(raw: String): Double? {
        val decoded = DpfEgtDecoder.decode017ADpDiff(raw)
        if (decoded != null && decoded.dataBytes.size >= 3) {
            val hi = decoded.dataBytes[1].toByte().toInt()
            val lo = decoded.dataBytes[2] and 0xFF
            val signedRaw = (hi shl 8) or lo
            return (signedRaw * 0.01).coerceIn(-10.0, 120.0)
        }

        val bytes = extractHexBytesList(raw)
        if (bytes.isEmpty()) return null

        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 0x41 && bytes[i + 1] == 0x7A) {
                val idxHi = if (i + 3 < bytes.size && bytes[i + 2] == 0x01) i + 3 else i + 2
                val idxLo = idxHi + 1
                if (idxLo < bytes.size) {
                    val hi = bytes[idxHi].toByte().toInt()
                    val lo = bytes[idxLo] and 0xFF
                    val signedRaw = (hi shl 8) or lo
                    return (signedRaw * 0.01).coerceIn(-10.0, 120.0)
                }
            }
        }
        return null
    }

    private suspend fun pollLiveTelemetryOnce() {
        ensureEngineHeaderActive()
        val rtt = obdQueue.executeCycle()
        recordElmRttSample(rtt)
        lastElmUpdateMs = SystemClock.elapsedRealtime()

        val rpm = parsePid010CRpm(obdQueue.responseFor("rpm")) ?: lastRpm
        val speed = parsePid010DSpeed(obdQueue.responseFor("speed")) ?: lastSpeedKmh
        val coolant = parsePid0105Temp(obdQueue.responseFor("coolant")) ?: lastCoolantC
        val mapKpa = parsePid010BKpa(obdQueue.responseFor("map")) ?: lastMapKpa
        val baroKpa = parsePid0133Kpa(obdQueue.responseFor("baro")) ?: lastBaroKpa
        val mafGs = parsePid0110Maf(obdQueue.responseFor("maf")) ?: lastMafGs
        val intakeC = parsePid010FTemp(obdQueue.responseFor("intake")) ?: lastIntakeTempC
        val fuelPct = parsePid012FFuelPct(obdQueue.responseFor("fuel"))
        val railBar = parsePid0123RailBar(obdQueue.responseFor("rail")) ?: lastRailBar
        val egrPct = parsePid012CEgrPct(obdQueue.responseFor("egr")) ?: lastEgrPct
        val parsedRawVoltage = parseVoltageResponse(obdQueue.responseFor("voltage"))
        if (parsedRawVoltage != null) {
            lastRawVoltageV = parsedRawVoltage
        }
        val voltage = applyVoltageCalibration(parsedRawVoltage) ?: lastVoltageV
        val oilTemp = parsePid0105Temp(obdQueue.responseFor("oil")) ?: lastOilTempC

        val sootRaw = obdQueue.responseFor("dpf_soot")
        val sinceReplaceRaw = obdQueue.responseFor("dpf_since_replace")
        val distRegenRaw = obdQueue.responseFor("dpf_dist_regen")
        val egtDidRaw = obdQueue.responseFor("dpf_egt")
        val intrDidRaw = obdQueue.responseFor("dpf_interrupted")
        val m01DiffRaw = obdQueue.responseFor("dpf_diff_017a")

        var nextSootPct = lastSootPercent
        val decodedSoot = DpfEgtDecoder.decode223275Soot(sootRaw)
        if (decodedSoot?.u16Value != null && decodedSoot.u16Value in 0..100) {
            nextSootPct = decodedSoot.u16Value
        } else {
            val p3275 = extractHexStreamDataBytes(sootRaw, "62", "3275")
            if (p3275.isNotEmpty()) {
                val candidate = p3275.last() and 0xFF
                if (candidate in 0..100) {
                    nextSootPct = candidate
                }
            }
        }

        var nextSinceReplaceKm = lastDpfSinceReplaceKm
        val p3276 = extractHexStreamDataBytes(sinceReplaceRaw, "62", "3276")
        if (p3276.size >= 3) {
            nextSinceReplaceKm = ((p3276[0] and 0xFF) shl 16) or
                ((p3276[1] and 0xFF) shl 8) or
                (p3276[2] and 0xFF)
        }

        var nextDistanceKm = lastDpfDistanceKm
        val decodedDist = DpfEgtDecoder.decode223277KmSinceRegen(distRegenRaw)
        if (decodedDist?.u16Value != null && decodedDist.u16Value in 0..50000) {
            nextDistanceKm = decodedDist.u16Value
        } else {
            val p3277 = extractHexStreamDataBytes(distRegenRaw, "62", "3277")
            if (p3277.size >= 2) {
                val kmVal = if (p3277.size >= 3) {
                    ((p3277[0] and 0xFF) shl 16) or ((p3277[1] and 0xFF) shl 8) or (p3277[2] and 0xFF)
                } else {
                    ((p3277[0] and 0xFF) shl 8) or (p3277[1] and 0xFF)
                }
                if (kmVal in 0..50000) {
                    nextDistanceKm = kmVal
                }
            }
        }

        var nextEgtC = lastEgtC
        val p303B = extractHexStreamDataBytes(egtDidRaw, "62", "303B")
        if (p303B.size >= 2) {
            val rawEgtU16 = ((p303B[0] and 0xFF) shl 8) or (p303B[1] and 0xFF)
            val candidateEgt = if (rawEgtU16 > 1000) {
                (rawEgtU16 * 0.1).toInt()
            } else {
                rawEgtU16
            }
            if (candidateEgt in 0..950) {
                nextEgtC = candidateEgt
            }
        }
        if (nextEgtC != null) {
            smoothEgtC = if (smoothEgtC == null) {
                nextEgtC.toDouble()
            } else {
                smoothEgtC!! + 0.35 * (nextEgtC.toDouble() - smoothEgtC!!)
            }
        }

        var nextInterruptCount = lastDpfInterruptCount
        val p3047 = extractHexStreamDataBytes(intrDidRaw, "62", "3047")
        if (p3047.size >= 2) {
            nextInterruptCount = ((p3047[0] and 0xFF) shl 8) or (p3047[1] and 0xFF)
        }

        var nextDiffDouble = lastDpfDiffPressureKpaDouble
        var nextDiffInt = lastDpfDiffKpa
        val parsedDiffKpa = parseDiffPressure017AKpa(m01DiffRaw)
        if (parsedDiffKpa != null) {
            nextDiffDouble = parsedDiffKpa
            smoothDiffPressureKpa = if (smoothDiffPressureKpa == null) {
                parsedDiffKpa
            } else {
                smoothDiffPressureKpa!! + 0.30 * (parsedDiffKpa - smoothDiffPressureKpa!!)
            }
            nextDiffInt = (smoothDiffPressureKpa ?: parsedDiffKpa).toInt()
        }

        val didPairs = mutableListOf(
            "223275" to sootRaw,
            "223276" to sinceReplaceRaw,
            "223277" to distRegenRaw,
            "22303B" to egtDidRaw,
            "223047" to intrDidRaw,
            "017A" to m01DiffRaw,
            "221154" to obdQueue.responseFor("did_1154"),
            "221155" to obdQueue.responseFor("did_1155"),
            "221130" to obdQueue.responseFor("did_1130"),
            "221152" to obdQueue.responseFor("did_1152"),
            "221121" to obdQueue.responseFor("did_1121"),
            "223201" to obdQueue.responseFor("did_3201"),
            "223202" to obdQueue.responseFor("did_3202"),
            "223210" to obdQueue.responseFor("did_3210"),
            "223220" to obdQueue.responseFor("did_3220")
        )
        extraPolledDidKeys.forEach { key ->
            val didHex = "22" + key.removePrefix("did_")
            didPairs.add(didHex to obdQueue.responseFor(key))
        }
        val didLogLines = buildDidChangeLines(didPairs)

        if (voltage != null && voltage > 4.0) {
            minCrankVoltageV = minOf(minCrankVoltageV ?: voltage, voltage)
        }

        lastRpm = rpm
        lastSpeedKmh = speed
        lastCoolantC = coolant
        lastMapKpa = mapKpa
        lastBaroKpa = baroKpa
        lastMafGs = mafGs
        lastIntakeTempC = intakeC
        lastRailBar = railBar
        lastEgrPct = egrPct
        lastSootPercent = nextSootPct
        lastDpfSinceReplaceKm = nextSinceReplaceKm
        lastDpfDistanceKm = nextDistanceKm
        lastDpfInterruptCount = nextInterruptCount
        lastDpfDiffPressureKpaDouble = nextDiffDouble
        lastDpfDiffKpa = nextDiffInt
        lastEgtC = nextEgtC
        lastOilTempC = oilTemp
        lastVoltageV = voltage

        val effectiveEgtInt = (smoothEgtC?.toInt()) ?: nextEgtC
        val nowMs = SystemClock.elapsedRealtime()
        processDpfRegenState(sootPct = nextSootPct, egtC = effectiveEgtInt, nowMs = nowMs)

        withContext(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@withContext
            dpfController.updateLiveTelemetry(
                sootPercent = nextSootPct,
                distanceSinceRegenKm = nextDistanceKm,
                egtTempC = effectiveEgtInt,
                diffPressureKpa = smoothDiffPressureKpa ?: nextDiffDouble ?: nextDiffInt?.toDouble(),
                regenActive = isDpfRegenActive
            )
            didLogLines.forEach { appendLog(it) }
            syncVoltageCalibrationUi()
            syncElmInterfaceSectionUi()
            applyTelemetryToUi(
                rpm = rpm,
                speedKmh = speed,
                coolantC = coolant,
                mapKpa = mapKpa,
                baroKpa = baroKpa,
                mafGs = mafGs,
                intakeC = intakeC,
                fuelPct = fuelPct,
                railBar = railBar,
                egrPct = egrPct,
                voltage = voltage,
                oilC = oilTemp,
                sootPct = nextSootPct,
                distanceKm = nextDistanceKm,
                diffKpaDouble = smoothDiffPressureKpa ?: nextDiffDouble,
                diffKpa = nextDiffInt,
                egtC = effectiveEgtInt,
                nowMs = nowMs
            )
        }
    }

    private fun extractHexBytesAfter(raw: String, serviceHex: String, pidHex: String, count: Int): List<Int>? {
        val cleanHex = raw.uppercase(Locale.US)
            .replace(Regex("[^0-9A-F]"), "")
        val needle = (serviceHex + pidHex).uppercase(Locale.US)
        val idx = cleanHex.indexOf(needle)
        if (idx < 0) return null
        val start = idx + needle.length
        val neededChars = count * 2
        if (start + neededChars > cleanHex.length) return null
        val out = ArrayList<Int>(count)
        for (i in 0 until count) {
            val byteStr = cleanHex.substring(start + i * 2, start + i * 2 + 2)
            out.add(byteStr.toIntOrNull(16) ?: return null)
        }
        return out
    }

    private fun parsePid010CRpm(raw: String): Double? {
        val b = extractHexBytesAfter(raw, "41", "0C", 2) ?: return null
        return ((b[0] * 256) + b[1]) / 4.0
    }

    private fun parsePid010DSpeed(raw: String): Int? {
        val b = extractHexBytesAfter(raw, "41", "0D", 1) ?: return null
        return b[0]
    }

    private fun parsePid0105Temp(raw: String): Int? {
        val cleanHex = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        val pid = if (cleanHex.contains("415C")) "5C" else "05"
        val b = extractHexBytesAfter(raw, "41", pid, 1) ?: return null
        return b[0] - 40
    }

    private fun parsePid010BKpa(raw: String): Int? {
        val b = extractHexBytesAfter(raw, "41", "0B", 1) ?: return null
        return b[0]
    }

    private fun parsePid0133Kpa(raw: String): Int? {
        val b = extractHexBytesAfter(raw, "41", "33", 1) ?: return null
        return b[0]
    }

    private fun parsePid0110Maf(raw: String): Double? {
        val b = extractHexBytesAfter(raw, "41", "10", 2) ?: return null
        return ((b[0] * 256) + b[1]) / 100.0
    }

    private fun parsePid010FTemp(raw: String): Int? {
        val b = extractHexBytesAfter(raw, "41", "0F", 1) ?: return null
        return b[0] - 40
    }

    private fun parsePid012FFuelPct(raw: String): Double? {
        val b = extractHexBytesAfter(raw, "41", "2F", 1) ?: return null
        return (b[0] * 100.0) / 255.0
    }

    private fun parsePid0123RailBar(raw: String): Double? {
        val b = extractHexBytesAfter(raw, "41", "23", 2) ?: return null
        val kpa = ((b[0] * 256) + b[1]) * 10.0
        return kpa / 100.0
    }

    private fun parsePid012CEgrPct(raw: String): Double? {
        val b = extractHexBytesAfter(raw, "41", "2C", 1) ?: return null
        return (b[0] * 100.0) / 255.0
    }

    private fun parseVoltageResponse(raw: String): Double? {
        val match = Regex("(\\d{1,2}[.,]\\d{1,2})").find(raw) ?: return null
        val v = match.value.replace(',', '.').toDoubleOrNull() ?: return null
        return if (v in 5.0..20.0) v else null
    }

    private fun estimateGear(rpm: Double, speedKmh: Int): String {
        if (speedKmh <= 2 || rpm < 600.0) return "BIEG —"
        val ratio = rpm / speedKmh.toDouble()
        val gear = when {
            ratio > 95.0 -> "1"
            ratio > 58.0 -> "2"
            ratio > 40.0 -> "3"
            ratio > 29.0 -> "4"
            ratio > 22.0 -> "5"
            else -> "6"
        }
        return "BIEG $gear"
    }

    private fun processDpfRegenState(sootPct: Int?, egtC: Int?, nowMs: Long) {
        val highTempCondition = egtC != null && egtC >= 550 && (sootPct == null || sootPct >= 25)
        if (highTempCondition && !isDpfRegenActive) {
            dpfRegenCandidateCount++
        } else if (!isDpfRegenActive) {
            dpfRegenCandidateCount = 0
        }

        val confirmedStart = !isDpfRegenActive && dpfRegenCandidateCount >= 3
        val stillActive = isDpfRegenActive && (egtC == null || egtC >= 430)

        if (confirmedStart) {
            dpfRegenCandidateCount = 0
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
            playSoundSafe("DPF_REGEN_START", "ALERT_WARNING", "ALERT_CRITICAL")
            appendLog("Wykryto start wypalania DPF (sadza: ${sootPct?.let { "$it%" } ?: "—"}, EGT: ${egtC?.let { "$it °C" } ?: "—"}). ")
        } else if (stillActive) {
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
                playSoundSafe("TRIP_SAVED", "BT_CONNECTED", "ALERT_WARNING")
                appendLog("Zakończono wypalanie DPF (sadza końcowa: ${sootPct?.let { "$it%" } ?: "—"}). ")
                clearActiveDpfRegenState()
            }
        } else if (isDpfRegenActive) {
            clearActiveDpfRegenState()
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
        dpfRegenCandidateCount = 0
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
        railBar: Double?,
        egrPct: Double?,
        voltage: Double?,
        oilC: Int?,
        sootPct: Int?,
        distanceKm: Int?,
        diffKpaDouble: Double?,
        diffKpa: Int?,
        egtC: Int?,
        nowMs: Long
    ) {
        val dark = isDarkThemeActive()

        val dispRpm = smoothRpm.toInt()
        val dispSpd = smoothSpeedKmh.toInt()
        v<TextView>("tvRpmValue")?.text = dispRpm.toString()
        v<TextView>("tvRpmSub")?.text =
            "OBR./MIN ×1000: ${"%.1f".format(Locale.US, smoothRpm / 1000.0).replace('.', ',')}"
        updateGaugeVisual(
            gaugeView = v<View>("gaugeRpm"),
            value = smoothRpm.toFloat(),
            minValue = 0f,
            maxValue = 5000f,
            dark = dark
        )

        v<TextView>("tvSpeedValue")?.text = dispSpd.toString()
        v<TextView>("tvGearBadge")?.text = estimateGear(smoothRpm, dispSpd)
        updateGaugeVisual(
            gaugeView = v<View>("gaugeSpeed"),
            value = smoothSpeedKmh.toFloat(),
            minValue = 0f,
            maxValue = 260f,
            dark = dark
        )

        v<TextView>("tvCoolantValue")?.text = coolantC?.toString() ?: "—"

        val boostBar = when {
            mapKpa != null && baroKpa != null -> (mapKpa - baroKpa) / 100.0
            mapKpa != null -> (mapKpa - 101) / 100.0
            else -> null
        }
        v<TextView>("tvTurboValue")?.text =
            boostBar?.let { "%.2f".format(Locale.US, it).replace('.', ',') } ?: "—"
        v<TextView>("tvMapBaroSub")?.text =
            "MAP: ${mapKpa?.let { "$it kPa" } ?: "—"} · baro: ${baroKpa?.let { "$it kPa" } ?: "—"}"

        v<TextView>("tvVoltageValue")?.text =
            voltage?.let { "%.1f".format(Locale.US, it).replace('.', ',') } ?: "—"

        v<TextView>("tvOilTempValue")?.text = oilC?.toString() ?: "—"

        if (fuelPct != null) {
            val liters = (fuelPct / 100.0) * 70.0
            v<TextView>("tvFuelTankValue")?.text =
                "${"%.1f".format(Locale.US, liters).replace('.', ',')} L"
        }

        v<TextView>("tvIntakeTempValue")?.text = intakeC?.toString() ?: "—"

        v<TextView>("tvRailPressure")?.text =
            "⛽ Ciśnienie rail: ${railBar?.let { "${it.toInt()} bar" } ?: "— bar"}"

        v<TextView>("tvEgrAndIat")?.text =
            "🔄 EGR: ${egrPct?.let { "${"%.1f".format(Locale.US, it).replace('.', ',')}%" } ?: "—%"} · " +
                "Dolot: ${intakeC?.let { "$it °C" } ?: "— °C"}"

        v<TextView>("tvMinCrankVoltage")?.text =
            "🔋 Min. napięcie rozruchu: ${minCrankVoltageV?.let { "${"%.1f".format(Locale.US, it).replace('.', ',')} V" } ?: "— V"}"

        val avgRtt = getAverageElmRttMs()
        val stabilityPct = getElmStabilityPercent()
        val stabilityStr = stabilityPct?.let {
            "${"%.1f".format(Locale.getDefault(), it).replace('.', ',')}%"
        } ?: "—"
        v<TextView>("tvElmPerfStats")?.text =
            "⚡ RTT: ${lastElmRttMs?.let { "$it ms" } ?: "— ms"}" +
                (avgRtt?.let { " (śr. $it ms)" } ?: "") +
                " · OK: $elmOkCount · Błędy: $elmErrCount ($stabilityStr)"

        tripController.updateTelemetry(
            rpm = rpm,
            speedKmh = speedKmh,
            mafGs = mafGs,
            nowMs = nowMs
        )
        updateOilMileageFromTrip()
        updateOilUi(oilTemp = oilC, oilLifePct = lastOilLifePct)

        pushChartSample(ChartMetric.SPEED, speedKmh.toFloat())
        egtC?.let { pushChartSample(ChartMetric.EGT, it.toFloat()) }
        sootPct?.let { pushChartSample(ChartMetric.DPF, it.toFloat()) }
        boostBar?.let { pushChartSample(ChartMetric.BOOST, it.toFloat()) }
        railBar?.let { pushChartSample(ChartMetric.RAIL, it.toFloat()) }
        voltage?.let { pushChartSample(ChartMetric.VOLTAGE, it.toFloat()) }
        mafGs?.let { pushChartSample(ChartMetric.MAF, it.toFloat()) }

        updateDpfUi()
        checkThresholdAlerts(
            coolantC = coolantC,
            oilC = oilC,
            egtC = egtC,
            voltage = voltage,
            nowMs = nowMs
        )

        notifierAndExport.updateLiveConnectionNotification(
            connected = isConnected,
            deviceLabel = selectedDeviceName ?: selectedDeviceAddress ?: "ELM327",
            speedKmh = dispSpd,
            tripDistanceKm = tripController.tripDistanceKm,
            sootPercent = sootPct,
            regenProgress = if (isDpfRegenActive) computeRegenProgress(sootPct) else null
        )
    }

    private fun updateOilUi(oilTemp: Int?, oilLifePct: Int?) {
        val dark = isDarkThemeActive()
        val pct = (oilLifePct ?: 0).coerceIn(0, 100)
        val interval = oilIntervalKm.coerceIn(5000, 50000)
        val remKm = (interval - oilDistanceKm).coerceAtLeast(0.0)
        v<TextView>("tvOilLifePercent")?.text = "$pct%"
        v<TextView>("tvOilLifeStatus")?.text =
            "Przejechane: ${"%.0f".format(Locale.US, oilDistanceKm)} / $interval km · Pozostało: ${"%.0f".format(Locale.US, remKm)} km"
        v<TextView>("tvOilDetailValue")?.text = oilTemp?.let { "$it °C" } ?: "— °C"
        styleOilIntervalBar(dark)
    }

    private fun updateDpfUi() {
        val dark = isDarkThemeActive()
        val soot = lastSootPercent
        val dist = lastDpfDistanceKm
        val egt = (smoothEgtC?.toInt()) ?: lastEgtC
        val diffDouble = smoothDiffPressureKpa ?: lastDpfDiffPressureKpaDouble
        val diff = diffDouble?.toInt() ?: lastDpfDiffKpa

        v<TextView>("tvDpfSootValue")?.text = soot?.let { "$it%" } ?: "—%"
        v<TextView>("tvDpfDistanceValue")?.text = dist?.let { "$it km" } ?: "— km"
        v<TextView>("tvDpfTempValue")?.text = egt?.let { "$it °C" } ?: "— °C"
        v<TextView>("tvDpfDiffValue")?.text = diffDouble?.let {
            if (it < 10.0) "${"%.2f".format(Locale.US, it).replace('.', ',')} kPa"
            else "${it.toInt()} kPa"
        } ?: (diff?.let { "$it kPa" } ?: "— kPa")

        val stateText = when {
            isDpfRegenActive -> "🔥 Wypalanie aktywne"
            (soot ?: 0) >= 85 -> "⚠️ Wysokie nasycenie"
            (soot ?: 0) >= 70 -> "🟠 Zbliża się wypalanie"
            else -> "🟢 Normalna praca"
        }
        v<TextView>("tvRegenStatus")?.text = stateText
        v<TextView>("tvDpfStateSubtitle")?.text = when {
            isDpfRegenActive -> "Trwa regeneracja filtra DPF"
            soot != null -> "Nasycenie sadzą: $soot% (limit ostrzegawczy: 70%)"
            else -> "Oczekiwanie na dane DPF"
        }

        styleDpfBigBar(dark)
    }

    private fun checkThresholdAlerts(
        coolantC: Int?,
        oilC: Int?,
        egtC: Int?,
        voltage: Double?,
        nowMs: Long
    ) {
        val cooldownMs = 20_000L

        if (coolantC != null && coolantC >= alertCoolantC && (nowMs - lastAlertCoolantMs) > cooldownMs) {
            lastAlertCoolantMs = nowMs
            val msg = "Temperatura płynu chłodzącego: $coolantC °C (próg: $alertCoolantC °C)"
            playSoundSafe("ALERT_CRITICAL", "ALERT_WARNING")
            notifyThresholdSafe(2001, "Alert temperatury płynu", msg)
            appendLog("ALERT: $msg")
        }

        if (oilC != null && oilC >= alertOilC && (nowMs - lastAlertOilMs) > cooldownMs) {
            lastAlertOilMs = nowMs
            val msg = "Temperatura oleju: $oilC °C (próg: $alertOilC °C)"
            playSoundSafe("ALERT_CRITICAL", "ALERT_WARNING")
            notifyThresholdSafe(2002, "Alert temperatury oleju", msg)
            appendLog("ALERT: $msg")
        }

        if (egtC != null && egtC >= alertEgtC && (nowMs - lastAlertEgtMs) > cooldownMs) {
            lastAlertEgtMs = nowMs
            val msg = "Temperatura spalin EGT: $egtC °C (próg: $alertEgtC °C)"
            playSoundSafe("ALERT_CRITICAL", "ALERT_WARNING")
            notifyThresholdSafe(2003, "Alert temperatury EGT", msg)
            appendLog("ALERT: $msg")
        }

        if (voltage != null && voltage > 5.0 && voltage < alertVoltageMin && (nowMs - lastAlertVoltMs) > cooldownMs) {
            lastAlertVoltMs = nowMs
            val msg = "Niskie napięcie ładowania: ${"%.1f".format(voltage)} V (min: ${"%.1f".format(alertVoltageMin)} V)"
            playSoundSafe("ALERT_WARNING", "ALERT_CRITICAL")
            notifyThresholdSafe(2004, "Alert napięcia ładowania", msg)
            appendLog("ALERT: $msg")
        }
    }

    private suspend fun scanEngineDtcCodes() {
        if (!isConnected) {
            appendLog("Brak połączenia ELM327 do odczytu błędów DTC.")
            return
        }
        busMutex.withLock {
            val raw03 = withContext(Dispatchers.IO) {
                ensureEngineHeaderActive()
                sendCommandAndRead("03", 320L, flushBefore = true)
            }
            val raw07 = withContext(Dispatchers.IO) {
                sendCommandAndRead("07", 320L, flushBefore = false)
            }
            val codes = (parseDtcListFromHex(raw03, 0x43) + parseDtcListFromHex(raw07, 0x47)).distinct()
            detectedDtcCodes = codes
            updateDtcBannerUi(codes)
            v<TextView>("tvModulesSummary")?.text =
                "Aktywne moduły: ${activeModulesCount.coerceAtLeast(if (codes.isNotEmpty()) 1 else 0)}/${INSIGNIA_MODULE_TARGETS.size} · Wykryte DTC: ${codes.size}"
            if (codes.isEmpty()) {
                appendLog("Skan DTC: brak zarejestrowanych błędów (03/07).")
            } else {
                appendLog("Skan DTC: wykryto ${codes.size} kodów: ${codes.joinToString(", ")}")
            }
        }
    }

    private fun confirmAndClearDtcCodes() {
        if (!canShowDialog()) return
        if (!isConnected) {
            appendLog("Brak połączenia ELM327 do kasowania błędów DTC.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Skasować kody błędów DTC?")
            .setMessage("Wysłanie komendy Mode 04 skasuje zapisane błędy DTC oraz status MIL.")
            .setPositiveButton("Kasuj (Mode 04)") { _, _ ->
                uiScope.launch {
                    busMutex.withLock {
                        val resp = withContext(Dispatchers.IO) {
                            ensureEngineHeaderActive()
                            sendCommandAndRead("04", 350L, flushBefore = true)
                        }
                        detectedDtcCodes = emptyList()
                        updateDtcBannerUi(emptyList())
                        appendLog("Wysłano kasowanie DTC (04). Odpowiedź: $resp")
                    }
                }
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun updateDtcBannerUi(codes: List<String>) {
        val banner = v<TextView>("tvDtcStatusBanner") ?: return
        if (codes.isEmpty()) {
            banner.text = "✅ Brak aktywnych błędów DTC (dotknij, aby sprawdzić)"
        } else {
            banner.text = "⚠️ Wykryto DTC (${codes.size}): ${codes.joinToString(", ")} (dotknij po szczegóły)"
        }
    }

    private fun showDtcDetailsDialog() {
        if (!canShowDialog()) return
        val codes = detectedDtcCodes
        val message = if (codes.isEmpty()) {
            "Brak zapisanych kodów błędów DTC w sterowniku silnika.\nUżyj przycisku „Skanuj DTC”, aby wykonać pełny odczyt (Mode 03 + Mode 07)."
        } else {
            codes.joinToString("\n") { code -> "• $code — ${describeDtcCode(code)}" }
        }
        AlertDialog.Builder(this)
            .setTitle("Kody błędów DTC (${codes.size})")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun describeDtcCode(code: String): String {
        return when (code.uppercase(Locale.US)) {
            "P0087" -> "Zbyt niskie ciśnienie na listwie paliwowej (Rail)"
            "P0088" -> "Zbyt wysokie ciśnienie na listwie paliwowej (Rail)"
            "P0100", "P0101", "P0102", "P0103" -> "Układ przepływomierza powietrza MAF"
            "P0110", "P0112", "P0113" -> "Czujnik temperatury powietrza dolotowego IAT"
            "P0115", "P0117", "P0118" -> "Czujnik temperatury płynu chłodzącego ECT"
            "P0234" -> "Przeładowanie układu doładowania turbo"
            "P0299" -> "Niedomaganie ciśnienia doładowania turbo"
            "P0400", "P0401", "P0402", "P0403", "P0404" -> "Układ recyrkulacji spalin EGR"
            "P2002" -> "Sprawność filtra cząstek stałych DPF poniżej progu"
            "P242F", "P2452", "P2453", "P2454", "P2455" -> "Czujnik/układ różnicy ciśnień DPF"
            "U0100" -> "Brak komunikacji z modułem ECM/PCM"
            else -> "Kod usterki OBD-II (sprawdź w dokumentacji serwisowej Opla/GM)"
        }
    }

    private fun parseDtcListFromHex(raw: String, responseSid: Int): List<String> {
        val clean = raw.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        val sidHex = String.format(Locale.US, "%02X", responseSid)
        val idx = clean.indexOf(sidHex)
        if (idx < 0 || idx + 2 >= clean.length) return emptyList()
        val dataPart = clean.substring(idx + 2)
        val result = mutableListOf<String>()
        var i = 0
        while (i + 3 < dataPart.length) {
            val b1 = dataPart.substring(i, i + 2).toIntOrNull(16) ?: break
            val b2 = dataPart.substring(i + 2, i + 4).toIntOrNull(16) ?: break
            i += 4
            if (b1 == 0 && b2 == 0) continue
            val firstChar = when ((b1 ushr 6) and 0x03) {
                0 -> 'P'
                1 -> 'C'
                2 -> 'B'
                else -> 'U'
            }
            val d1 = (b1 ushr 4) and 0x03
            val d2 = b1 and 0x0F
            val d3 = (b2 ushr 4) and 0x0F
            val d4 = b2 and 0x0F
            result.add(String.format(Locale.US, "%c%d%X%X%X", firstChar, d1, d2, d3, d4))
        }
        return result
    }

    private fun sendCommandAndRead(command: String, waitMs: Long, flushBefore: Boolean): String {
        if (!isConnected) {
            elmErrCount++
            return "NO_CONN"
        }
        val cmdStartMs = SystemClock.elapsedRealtime()
        synchronized(btIoLock) {
            val input = btInput
            val output = btOutput
            if (input == null || output == null) {
                isConnected = false
                elmErrCount++
                return "NO_CONN"
            }
            try {
                if (flushBefore) {
                    drainInputBuffer(input, settleMs = 20L)
                }
                output.write((command.trim() + "\r").toByteArray(Charsets.US_ASCII))
                output.flush()

                val deadline = SystemClock.elapsedRealtime() + waitMs.coerceIn(80L, 1500L)
                val sb = StringBuilder()
                val buf = ByteArray(256)
                var promptSeen = false

                while (SystemClock.elapsedRealtime() < deadline) {
                    val avail = try {
                        input.available()
                    } catch (_: IOException) {
                        -1
                    }
                    if (avail > 0) {
                        val readLen = input.read(buf, 0, minOf(avail, buf.size))
                        if (readLen > 0) {
                            val chunk = String(buf, 0, readLen, Charsets.US_ASCII)
                            sb.append(chunk)
                            if (chunk.contains('>')) {
                                promptSeen = true
                                break
                            }
                        }
                    } else if (avail < 0) {
                        throw IOException("Bluetooth stream closed")
                    } else {
                        Thread.sleep(10L)
                    }
                }

                val rtt = (SystemClock.elapsedRealtime() - cmdStartMs).coerceAtLeast(1L)
                recordElmRttSample(rtt)

                val cleaned = sb.toString()
                    .replace(">", "")
                    .replace("\r", "\n")
                    .lines()
                    .map { it.trim() }
                    .filter { line ->
                        line.isNotEmpty() && !line.equals(command.trim(), ignoreCase = true)
                    }
                    .joinToString(" | ")

                if (cleaned.isBlank()) {
                    if (!promptSeen) {
                        elmTimeoutCount++
                    }
                    return "NO DATA"
                }

                val upper = cleaned.uppercase(Locale.US)
                if (upper.contains("ERROR") || upper.contains("UNABLE TO CONNECT") || upper.contains("BUS INIT: ...ERROR")) {
                    elmErrCount++
                } else {
                    elmOkCount++
                }
                return cleaned
            } catch (e: Exception) {
                elmErrCount++
                val wasConnected = isConnected
                isConnected = false
                elmSessionStartMs = null
                closeSocketQuietly()
                if (wasConnected && !manualDisconnect) {
                    scheduleAutoReconnectIfNeeded()
                }
                return "NO_CONN"
            }
        }
    }

    private fun drainInputBuffer(input: InputStream, settleMs: Long) {
        val endAt = SystemClock.elapsedRealtime() + settleMs
        val tmp = ByteArray(128)
        while (SystemClock.elapsedRealtime() < endAt) {
            val n = try {
                input.available()
            } catch (_: IOException) {
                0
            }
            if (n <= 0) break
            val readCount = try {
                input.read(tmp, 0, minOf(n, tmp.size))
            } catch (_: IOException) {
                break
            }
            if (readCount <= 0) break
        }
    }

    private fun scheduleAutoReconnectIfNeeded() {
        if (!autoReconnect || manualDisconnect) return
        if (!reconnectTriggeredForDisconnect.compareAndSet(false, true)) return
        val address = selectedDeviceAddress ?: return
        if (reconnectJob?.isActive == true) return

        reconnectJob = uiScope.launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive && !isConnected && !manualDisconnect && autoReconnect) {
                attempt++
                elmReconnectCount++
                val backoffMs = (attempt * 1500L).coerceAtMost(8000L)
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        updateConnectionUi(connected = false, statusLabel = "Ponowne łączenie ($attempt)...")
                        syncElmInterfaceSectionUi()
                        appendLog("Auto-reconnect próba #$attempt za ${backoffMs / 1000}s...")
                    }
                }
                delay(backoffMs)
                if (!isActive || isConnected || manualDisconnect) break

                val adapter = bluetoothAdapter ?: break
                val connectedNow = busMutex.withLock {
                    try {
                        closeSocketQuietly()
                        val device = adapter.getRemoteDevice(address)
                        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                        runCatching { adapter.cancelDiscovery() }
                        socket.connect()
                        synchronized(btIoLock) {
                            btSocket = socket
                            btInput = socket.inputStream
                            btOutput = socket.outputStream
                            btInput?.let { drainInputBuffer(it, settleMs = 60L) }
                        }
                        isConnected = true
                        elmSessionStartMs = SystemClock.elapsedRealtime()
                        initElm327Sequence()
                        true
                    } catch (_: Exception) {
                        closeSocketQuietly()
                        isConnected = false
                        elmSessionStartMs = null
                        false
                    }
                }

                if (connectedNow) {
                    reconnectTriggeredForDisconnect.set(false)
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            updateConnectionUi(connected = true, statusLabel = "Połączono")
                            syncElmInterfaceSectionUi()
                            playSoundSafe("BT_CONNECTED", "CONNECTED", "ALERT_WARNING")
                            appendLog("Połączono ponownie z ELM327 [$address].")
                        }
                    }
                    startFastGaugeLoop()
                    startPollingLoop()
                    break
                }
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
        val dark = isDarkThemeActive()
        setKeepScreenOn(connected)
        setModulesScannerConnectedSafe(connected)

        val statusText = v<TextView>("tvConnectionStatus")
        val statusDot = v<View>("viewStatusDot")
        val btnConnect = v<Button>("btnConnectBt")
        val btnScanModules = v<Button>("btnScanModules")

        statusText?.text = statusLabel
        val colorHex = when {
            connected -> "#16A34A"
            statusLabel.contains("Łączenie", ignoreCase = true) ||
                statusLabel.contains("Ponowne", ignoreCase = true) -> "#D97706"
            else -> "#DC2626"
        }
        val colorInt = Color.parseColor(colorHex)
        statusText?.setTextColor(colorInt)

        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colorInt)
        }

        if (connected) {
            connectionBlinkAnimator?.cancel()
            connectionBlinkAnimator = null
            statusDot?.alpha = 1f
        } else if (statusLabel.contains("Łączenie", ignoreCase = true) ||
            statusLabel.contains("Ponowne", ignoreCase = true)
        ) {
            if (connectionBlinkAnimator == null) {
                connectionBlinkAnimator = ValueAnimator.ofFloat(0.25f, 1f).apply {
                    duration = 550L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { anim ->
                        statusDot?.alpha = anim.animatedValue as Float
                    }
                    start()
                }
            }
        } else {
            connectionBlinkAnimator?.cancel()
            connectionBlinkAnimator = null
            statusDot?.alpha = 1f
        }

        btnConnect?.apply {
            text = if (connected) "Rozłącz" else "Połącz"
            applyTintedRoundedSurface(
                target = this,
                fillHex = if (connected) "#DC2626" else customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB"),
                strokeHex = if (connected) "#B91C1C" else customHex(ColorTargetSlot.GAUGE_ACCENT, "#1D4ED8"),
                radiusDp = 12f,
                strokeWidthDp = 1f
            )
            setTextColor(Color.WHITE)
        }

        btnScanModules?.isEnabled = connected && !isScanningMultiModules &&
            (!::modulesScanner.isInitialized || !modulesScanner.isScanningModules)

        val dayNightText = if (isAutoDaytimeNow()) "Dzień" else "Noc"
        v<TextView>("tvDayNightBadge")?.text = when (themeMode) {
            ThemeMode.AUTO -> "Auto ($dayNightText)"
            ThemeMode.LIGHT -> "Jasny"
            ThemeMode.DARK -> "Ciemny"
        }

        v<TextView>("tvThemeScheduleHint")?.text =
            "Tryb: ${when (themeMode) {
                ThemeMode.AUTO -> "Auto ($dayNightText)"
                ThemeMode.LIGHT -> "Jasny"
                ThemeMode.DARK -> "Ciemny"
            }} · Auto: dzień 06:00–18:59, noc 19:00–05:59"

        val activeBlue = customHex(ColorTargetSlot.GAUGE_ACCENT, "#2563EB")
        val inactiveBg = if (dark) "#162032" else "#F8FAFC"
        val inactiveBorder = if (dark) "#293548" else "#E2E8F0"
        val inactiveText = Color.parseColor(if (dark) "#E2E8F0" else "#334155")
        listOf(
            "btnThemeLight" to ThemeMode.LIGHT,
            "btnThemeDark" to ThemeMode.DARK,
            "btnThemeAuto" to ThemeMode.AUTO
        ).forEach { (id, mode) ->
            v<Button>(id)?.apply {
                val sel = themeMode == mode
                applyTintedRoundedSurface(
                    target = this,
                    fillHex = if (sel) activeBlue else inactiveBg,
                    strokeHex = if (sel) activeBlue else inactiveBorder,
                    radiusDp = 12f,
                    strokeWidthDp = 1f
                )
                setTextColor(if (sel) Color.WHITE else inactiveText)
            }
        }
    }

    private fun appendLog(message: String) {
        if (!::logHelper.isInitialized) return
        val writeLog = {
            if (!isFinishing && !isDestroyed) {
                logHelper.append(message)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            writeLog()
        } else {
            runOnUiThread(writeLog)
        }
    }
}
