package com.insignia.diag

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import java.util.Locale

internal data class WidgetTelemetryState(
    val connected: Boolean,
    val sootPercent: Int?,
    val coolantC: Double?,
    val oilTempC: Double?,
    val rpm: Double?,
    val speedKmh: Double?,
    val tripKm: Double,
    val tripAvgL100: Double?,
    val fuelPerHour: Double?
)

open class InsigniaDiagWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val state = loadState(context)
        val sizeTag = sizeTagForProvider(this)
        appWidgetIds.forEach { widgetId ->
            updateSingleWidget(context, appWidgetManager, widgetId, sizeTag, state)
        }
    }

    companion object {
        private const val PREFS_STATE = "insignia_widget_last_state"

        private fun allProviderClasses(): List<Pair<String, Class<out InsigniaDiagWidgetProvider>>> = listOf(
            "4x1" to InsigniaDiagWidgetProvider::class.java,
            "1x1" to Widget1x1Provider::class.java,
            "1x2" to Widget1x2Provider::class.java,
            "2x1" to Widget2x1Provider::class.java,
            "2x2" to Widget2x2Provider::class.java,
            "2x3" to Widget2x3Provider::class.java,
            "3x3" to Widget3x3Provider::class.java,
            "4x2" to Widget4x2Provider::class.java,
            "4x4" to Widget4x4Provider::class.java
        )

        private fun sizeTagForProvider(provider: InsigniaDiagWidgetProvider): String = when (provider) {
            is Widget1x1Provider -> "1x1"
            is Widget1x2Provider -> "1x2"
            is Widget2x1Provider -> "2x1"
            is Widget2x2Provider -> "2x2"
            is Widget2x3Provider -> "2x3"
            is Widget3x3Provider -> "3x3"
            is Widget4x2Provider -> "4x2"
            is Widget4x4Provider -> "4x4"
            else -> "4x1"
        }

        private fun saveState(context: Context, state: WidgetTelemetryState) {
            val prefs = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            prefs.edit().apply {
                putBoolean("connected", state.connected)
                if (state.sootPercent != null) putInt("soot", state.sootPercent) else remove("soot")
                if (state.coolantC != null) putFloat("coolant", state.coolantC.toFloat()) else remove("coolant")
                if (state.oilTempC != null) putFloat("oil", state.oilTempC.toFloat()) else remove("oil")
                if (state.rpm != null) putFloat("rpm", state.rpm.toFloat()) else remove("rpm")
                if (state.speedKmh != null) putFloat("speed", state.speedKmh.toFloat()) else remove("speed")
                putFloat("trip_km", state.tripKm.toFloat())
                if (state.tripAvgL100 != null) putFloat("trip_avg", state.tripAvgL100.toFloat()) else remove("trip_avg")
                if (state.fuelPerHour != null) putFloat("fuel_h", state.fuelPerHour.toFloat()) else remove("fuel_h")
                apply()
            }
        }

        private fun loadState(context: Context): WidgetTelemetryState {
            val prefs = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
            return WidgetTelemetryState(
                connected = prefs.getBoolean("connected", false),
                sootPercent = if (prefs.contains("soot")) prefs.getInt("soot", 0) else null,
                coolantC = if (prefs.contains("coolant")) prefs.getFloat("coolant", 0f).toDouble() else null,
                oilTempC = if (prefs.contains("oil")) prefs.getFloat("oil", 0f).toDouble() else null,
                rpm = if (prefs.contains("rpm")) prefs.getFloat("rpm", 0f).toDouble() else null,
                speedKmh = if (prefs.contains("speed")) prefs.getFloat("speed", 0f).toDouble() else null,
                tripKm = prefs.getFloat("trip_km", 0f).toDouble(),
                tripAvgL100 = if (prefs.contains("trip_avg")) prefs.getFloat("trip_avg", 0f).toDouble() else null,
                fuelPerHour = if (prefs.contains("fuel_h")) prefs.getFloat("fuel_h", 0f).toDouble() else null
            )
        }

        fun pushAllWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            connected: Boolean,
            sootPercent: Int?,
            coolantC: Double?,
            oilTempC: Double?,
            rpm: Double?,
            speedKmh: Double?,
            tripKm: Double,
            tripAvgL100: Double?,
            fuelPerHour: Double?
        ) {
            val state = WidgetTelemetryState(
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
            saveState(context, state)

            allProviderClasses().forEach { (sizeTag, clazz) ->
                val ids = appWidgetManager.getAppWidgetIds(ComponentName(context, clazz))
                ids.forEach { widgetId ->
                    updateSingleWidget(context, appWidgetManager, widgetId, sizeTag, state)
                }
            }
        }

        internal fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            sizeTag: String,
            state: WidgetTelemetryState = loadState(context)
        ) {
            val selected = WidgetFieldConfig.getSelectedFields(context, appWidgetId, sizeTag)
            val useLargeLayout = sizeTag in setOf("2x2", "2x3", "3x3", "4x2", "4x4")
            val layoutId = if (useLargeLayout) {
                R.layout.widget_insignia_4x4
            } else {
                R.layout.widget_insignia_diag
            }

            val views = RemoteViews(context.packageName, layoutId)

            val launchIntent = Intent(context, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pendingIntent)

            val showStatus = selected.contains(WidgetFieldConfig.FIELD_STATUS)
            views.setViewVisibility(R.id.tvWidgetStatus, if (showStatus) View.VISIBLE else View.GONE)
            if (showStatus) {
                if (state.connected) {
                    views.setTextViewText(R.id.tvWidgetStatus, "● Połączono")
                    views.setTextColor(R.id.tvWidgetStatus, Color.parseColor("#4ADE80"))
                } else {
                    views.setTextViewText(R.id.tvWidgetStatus, "● Niepołączono")
                    views.setTextColor(R.id.tvWidgetStatus, Color.parseColor("#9CA3AF"))
                }
            }

            val showDpf = selected.contains(WidgetFieldConfig.FIELD_DPF)
            views.setViewVisibility(R.id.tvWidgetDpf, if (showDpf) View.VISIBLE else View.GONE)
            if (showDpf) {
                val dpfText = state.sootPercent?.let { "DPF: $it%" } ?: "DPF: —"
                views.setTextViewText(R.id.tvWidgetDpf, dpfText)
            }

            val showCoolant = selected.contains(WidgetFieldConfig.FIELD_COOLANT)
            views.setViewVisibility(R.id.tvWidgetCoolant, if (showCoolant) View.VISIBLE else View.GONE)
            if (showCoolant) {
                val coolantText = state.coolantC?.let {
                    String.format(Locale.getDefault(), "Płyn: %.0f °C", it)
                } ?: "Płyn: —"
                views.setTextViewText(R.id.tvWidgetCoolant, coolantText)
            }

            val showTrip = selected.contains(WidgetFieldConfig.FIELD_TRIP)
            views.setViewVisibility(R.id.tvWidgetTrip, if (showTrip) View.VISIBLE else View.GONE)
            if (showTrip) {
                val tripText = String.format(Locale.getDefault(), "Trasa: %.1f km", state.tripKm)
                    .replace('.', ',')
                views.setTextViewText(R.id.tvWidgetTrip, tripText)
            }

            if (useLargeLayout) {
                val showOil = selected.contains(WidgetFieldConfig.FIELD_OIL)
                views.setViewVisibility(R.id.tvWidgetOil, if (showOil) View.VISIBLE else View.GONE)
                if (showOil) {
                    val oilText = state.oilTempC?.let {
                        String.format(Locale.getDefault(), "Olej: %.0f °C", it)
                    } ?: "Olej: —"
                    views.setTextViewText(R.id.tvWidgetOil, oilText)
                }

                val showRpmSpeed = selected.contains(WidgetFieldConfig.FIELD_RPM_SPEED)
                views.setViewVisibility(R.id.tvWidgetRpmSpeed, if (showRpmSpeed) View.VISIBLE else View.GONE)
                if (showRpmSpeed) {
                    val rpmPart = state.rpm?.let { "${it.toInt()} obr" } ?: "—"
                    val speedPart = state.speedKmh?.let { "${it.toInt()} km/h" } ?: "—"
                    views.setTextViewText(R.id.tvWidgetRpmSpeed, "$rpmPart · $speedPart")
                }

                val showFuel = selected.contains(WidgetFieldConfig.FIELD_FUEL)
                views.setViewVisibility(R.id.tvWidgetFuel, if (showFuel) View.VISIBLE else View.GONE)
                if (showFuel) {
                    val avgPart = state.tripAvgL100?.let {
                        String.format(Locale.getDefault(), "%.1f l/100", it).replace('.', ',')
                    } ?: "—"
                    val hPart = state.fuelPerHour?.let {
                        String.format(Locale.getDefault(), "%.2f l/h", it).replace('.', ',')
                    } ?: "—"
                    views.setTextViewText(R.id.tvWidgetFuel, "Śr: $avgPart · $hPart")
                }
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

class Widget1x1Provider : InsigniaDiagWidgetProvider()
class Widget1x2Provider : InsigniaDiagWidgetProvider()
class Widget2x1Provider : InsigniaDiagWidgetProvider()
class Widget2x2Provider : InsigniaDiagWidgetProvider()
class Widget2x3Provider : InsigniaDiagWidgetProvider()
class Widget3x3Provider : InsigniaDiagWidgetProvider()
class Widget4x2Provider : InsigniaDiagWidgetProvider()
class Widget4x4Provider : InsigniaDiagWidgetProvider()
