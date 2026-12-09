package com.insignia.diag

internal enum class ThemeMode {
    LIGHT, DARK, AUTO
}

internal enum class SoundEvent {
    BT_CONNECTED,
    BT_DISCONNECTED,
    DPF_REGEN_START,
    HIGH_THRESHOLD,
    TRIP_SAVED
}

internal enum class ChartMetric(val label: String, val unit: String, val accentHex: String) {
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

internal enum class MainTileId(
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

internal enum class SectionGroupId(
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

internal data class VehicleModuleSpec(
    val id: String,
    val name: String,
    val txHeader: String,
    val rxHeader: String,
    val probeCmd: String
)

internal data class ModuleScanResult(
    val spec: VehicleModuleSpec,
    val connected: Boolean,
    val rttMs: Long?,
    val dtcCodes: List<String>,
    val detailNote: String
)

internal data class SavedTrip(
    val timestamp: String,
    val distanceKm: Double,
    val fuelLiters: Double,
    val avgL100: Double,
    val durationSec: Long
)

internal data class DpfRegenRecord(
    val startTimestamp: String,
    val endTimestamp: String,
    val durationSec: Long,
    val sootStart: Int?,
    val sootEnd: Int?,
    val maxEgtC: Int?,
    val regenDistanceKm: Int?,
    val statusNote: String
)

internal val VEHICLE_MODULES: List<VehicleModuleSpec> = listOf(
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
