package com.insignia.diag

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.insignia.diag.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal class DiagTripController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val binding: ActivityMainBinding,
    private val notifierAndExport: DiagNotificationsAndExport,
    private val onSoundEvent: (SoundEvent) -> Unit,
    private val onFuel100Sample: (Float) -> Unit,
    private val onFuelHourSample: (Float) -> Unit,
    private val isDarkTheme: () -> Boolean,
    private val currentCoolantProvider: () -> Int? = { null },
    private val onLog: (String) -> Unit
) {
    companion object {
        private const val PREF_TRIP_HISTORY = "trip_history_20"
        private const val MAX_HISTORY_ITEMS = 20
    }

    var dieselMafFuelFactor: Double = 0.31
    var isTripHistoryExpanded: Boolean = false

    private var isEngineRunning: Boolean = false
    private var tripStartElapsedMs: Long? = null
    private var lastSampleElapsedMs: Long? = null
    private var lastTripStartedNotifMs: Long = 0L
    private var fallbackTripHistoryList: LinearLayout? = null

    var tripDistanceKm: Double = 0.0
        private set
    var tripFuelLiters: Double = 0.0
        private set
    var tripElapsedSec: Long = 0L
        private set

    private val history = mutableListOf<SavedTrip>()
    val tripHistory: List<SavedTrip>
        get() = history.toList()

    fun currentAvgL100OrNull(): Double? {
        return if (tripDistanceKm >= 0.1) {
            ((tripFuelLiters * 100.0) / tripDistanceKm).coerceIn(0.0, 49.9)
        } else {
            null
        }
    }

    fun fuelPerHourFor(rpm: Double, mafGs: Double?): Double {
        val engineRunning = rpm >= 400.0
        return when {
            !engineRunning -> 0.0
            mafGs != null && mafGs > 0.0 -> (((mafGs / 16.5) * 3600.0) / 835.0) * dieselMafFuelFactor
            else -> 0.75
        }
    }

    fun loadTripHistory() {
        history.clear()
        val rawJson = prefs.getString(PREF_TRIP_HISTORY, null) ?: return
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                history.add(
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

    fun clearTripHistory() {
        history.clear()
        prefs.edit().remove(PREF_TRIP_HISTORY).apply()
        renderTripHistory()
        updateTripUi()
    }

    fun resetCurrentTrip() {
        isEngineRunning = false
        tripStartElapsedMs = null
        lastSampleElapsedMs = null
        tripDistanceKm = 0.0
        tripFuelLiters = 0.0
        tripElapsedSec = 0L
        updateTripUi()
    }

    fun saveCurrentTripManual() {
        if (tripDistanceKm < 0.05 && tripFuelLiters < 0.01 && tripElapsedSec < 5L) {
            onLog("Brak danych trasy do zapisania.")
            return
        }
        recordTripToHistory("zapis ręczny")
        resetCurrentTrip()
        onSoundEvent(SoundEvent.TRIP_SAVED)
        onLog("Zapisano trasę w historii (ostatnie $MAX_HISTORY_ITEMS).")
    }

    fun finalizeCurrentTripIfNeeded(reason: String) {
        if (tripDistanceKm >= 0.1 || tripFuelLiters >= 0.02 || tripElapsedSec >= 15L) {
            recordTripToHistory(reason)
            onSoundEvent(SoundEvent.TRIP_SAVED)
            onLog("Automatycznie zapisano trasę ($reason).")
        }
        resetCurrentTrip()
    }

    fun onBluetoothDisconnected() {
        finalizeCurrentTripIfNeeded("rozłączenie BT")
        lastSampleElapsedMs = null
    }

    fun updateAccumulator(
        rpm: Double,
        speedKmh: Int,
        mafGs: Double?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        val prevElapsed = lastSampleElapsedMs
        lastSampleElapsedMs = nowElapsedMs

        val deltaSec = if (prevElapsed != null) {
            ((nowElapsedMs - prevElapsed) / 1000.0).coerceIn(0.05, 5.0)
        } else {
            0.25
        }

        val engineActive = rpm >= 400.0

        if (engineActive && !isEngineRunning) {
            isEngineRunning = true
            if (tripStartElapsedMs == null) {
                tripStartElapsedMs = nowElapsedMs
            }
            binding.tvEngineStateBadge.text = "● Silnik pracuje"
            binding.tvEngineStateBadge.setTextColor(Color.parseColor("#16A34A"))

            val nowWallMs = System.currentTimeMillis()
            if (nowWallMs - lastTripStartedNotifMs > 15_000L) {
                lastTripStartedNotifMs = nowWallMs
                val coolantNow = currentCoolantProvider()
                notifierAndExport.sendTripStartedNotification(
                    rpm = rpm,
                    speedKmh = speedKmh,
                    coolantC = coolantNow
                )
            }
        } else if (!engineActive && isEngineRunning) {
            val startMs = tripStartElapsedMs ?: nowElapsedMs
            tripElapsedSec = ((nowElapsedMs - startMs) / 1000L).coerceAtLeast(0L)
            if (speedKmh > 0) {
                tripDistanceKm += (speedKmh.toDouble() * deltaSec) / 3600.0
            }
            val fuelPerHour = fuelPerHourFor(rpm = 650.0, mafGs = mafGs)
            tripFuelLiters += (fuelPerHour * deltaSec) / 3600.0

            isEngineRunning = false
            binding.tvEngineStateBadge.text = "● Silnik zgaszony"
            binding.tvEngineStateBadge.setTextColor(Color.parseColor("#DC2626"))
            finalizeCurrentTripIfNeeded("zgaszenie silnika")
            return
        }

        if (!isEngineRunning) return

        val startMs = tripStartElapsedMs ?: nowElapsedMs
        tripElapsedSec = ((nowElapsedMs - startMs) / 1000L).coerceAtLeast(0L)

        if (speedKmh > 0) {
            tripDistanceKm += (speedKmh.toDouble() * deltaSec) / 3600.0
        }

        val fuelPerHour = fuelPerHourFor(rpm = rpm, mafGs = mafGs)
        tripFuelLiters += (fuelPerHour * deltaSec) / 3600.0
    }

    fun updateFuelUi(rpm: Double, speedKmh: Int, mafGs: Double?) {
        val engineRunning = rpm >= 400.0
        val fuelPerHour = fuelPerHourFor(rpm = rpm, mafGs = mafGs)

        binding.tvFuelPerHour.text = "${"%.2f".format(fuelPerHour).replace('.', ',')} l/h"
        if (engineRunning) {
            onFuelHourSample(fuelPerHour.toFloat())
        }

        if (mafGs != null) {
            binding.tvMafInfo.text = "MAF: ${"%.1f".format(mafGs).replace('.', ',')} g/s · PID 0110"
        } else {
            binding.tvMafInfo.text = "MAF: szacowane (brak PID 0110)"
        }

        if (!engineRunning || speedKmh < 5) {
            binding.tvInstantFuel100.text = "—"
        } else {
            val l100 = ((fuelPerHour / speedKmh.toDouble()) * 100.0).coerceIn(0.0, 49.9)
            binding.tvInstantFuel100.text = "%.1f".format(l100).replace('.', ',')
            onFuel100Sample(l100.toFloat())
        }
    }

    fun updateTripUi() {
        val mins = tripElapsedSec / 60L
        val secs = tripElapsedSec % 60L
        binding.tvTripElapsedTime.text = "Czas: %02d:%02d".format(mins, secs)
        binding.tvTripDistance.text = "Dystans: ${"%.1f".format(tripDistanceKm).replace('.', ',')} km"
        binding.tvTripFuelUsed.text = "Paliwo: ${"%.2f".format(tripFuelLiters).replace('.', ',')} l"

        val avg = currentAvgL100OrNull()
        binding.tvTripAvgFuel.text = if (avg != null) {
            "%.1f".format(avg).replace('.', ',')
        } else {
            "—"
        }

        val last = history.firstOrNull()
        if (last != null) {
            binding.tvLastTripDistance.text = "%.1f".format(last.distanceKm).replace('.', ',')
            binding.tvLastTripAvg.text = "Śr. ${"%.1f".format(last.avgL100).replace('.', ',')} l/100"
            binding.tvLastTripFuel.text = "Paliwo: ${"%.2f".format(last.fuelLiters).replace('.', ',')} l"
            val m = last.durationSec / 60L
            val s = last.durationSec % 60L
            binding.tvLastTripMeta.text = "${last.timestamp} · %02d:%02d".format(m, s)
        } else {
            binding.tvLastTripDistance.text = "—"
            binding.tvLastTripAvg.text = "Śr. — l/100"
            binding.tvLastTripFuel.text = "Paliwo: — l"
            binding.tvLastTripMeta.text = "Brak zapisanej trasy"
        }

        binding.tvTripHistoryToggleLabel.text =
            if (isTripHistoryExpanded) "Ukryj ▲" else "Pokaż ▼ (${history.size})"
    }

    fun renderTripHistory() {
        val listContainer = resolveTripHistoryListContainer()
        listContainer.removeAllViews()
        val dark = isDarkTheme()
        val cardBg = Color.parseColor(if (dark) "#1A2336" else "#F9FAFB")
        val cardStroke = Color.parseColor(if (dark) "#2E3D59" else "#E5E7EB")
        val primaryCol = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val secondaryCol = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
        val saveBtnFill = Color.parseColor(if (dark) "#2563EB" else "#1D4ED8")

        if (history.isEmpty()) {
            val emptyTv = TextView(context).apply {
                text = "Brak zapisanych tras. Trasa zapisze się automatycznie po zgaszeniu silnika lub kliknięciu „Zapisz”."
                textSize = 12.5f
                setTextColor(secondaryCol)
                setPadding(16, 14, 16, 14)
            }
            DiagUiHelpers.styleRoundedCard(emptyTv, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 10f)
            listContainer.addView(emptyTv)
            return
        }

        val density = context.resources.displayMetrics.density
        history.forEachIndexed { index, item ->
            val mins = item.durationSec / 60L
            val secs = item.durationSec % 60L

            val rowBox = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    (12 * density).toInt(),
                    (9 * density).toInt(),
                    (10 * density).toInt(),
                    (9 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
            }
            DiagUiHelpers.styleRoundedCard(rowBox, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 10f)

            val infoBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    rightMargin = (8 * density).toInt()
                }
            }

            val topTv = TextView(context).apply {
                text = "#${index + 1} · ${"%.1f".format(item.distanceKm).replace('.', ',')} km  ·  Śr. ${"%.1f".format(item.avgL100).replace('.', ',')} l/100"
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(primaryCol)
            }

            val subTv = TextView(context).apply {
                text = "${item.timestamp}  ·  Paliwo: ${"%.2f".format(item.fuelLiters).replace('.', ',')} l  ·  %02d:%02d".format(mins, secs)
                textSize = 12f
                setTextColor(secondaryCol)
            }

            val savePhoneBtn = Button(context).apply {
                text = "💾"
                setAllCaps(false)
                textSize = 14f
                setTextColor(Color.WHITE)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(
                    (12 * density).toInt(),
                    (7 * density).toInt(),
                    (12 * density).toInt(),
                    (7 * density).toInt()
                )
                setOnClickListener {
                    notifierAndExport.saveTripToPhoneFile(index = index, trip = item)
                }
            }
            DiagUiHelpers.styleRoundedCard(
                savePhoneBtn,
                fillColor = saveBtnFill,
                strokeColor = saveBtnFill,
                radiusDp = 8f
            )
            savePhoneBtn.backgroundTintList = null

            infoBox.addView(topTv)
            infoBox.addView(subTv)
            rowBox.addView(infoBox)
            rowBox.addView(savePhoneBtn)
            listContainer.addView(rowBox)
        }
    }

    private fun recordTripToHistory(reason: String) {
        val avg = currentAvgL100OrNull() ?: 0.0
        val stamp = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
        val trip = SavedTrip(
            timestamp = "$stamp ($reason)",
            distanceKm = tripDistanceKm,
            fuelLiters = tripFuelLiters,
            avgL100 = avg,
            durationSec = tripElapsedSec
        )
        history.add(0, trip)
        while (history.size > MAX_HISTORY_ITEMS) {
            history.removeAt(history.lastIndex)
        }
        persistTripHistory()
        renderTripHistory()
        updateTripUi()
        notifierAndExport.sendTripCompletedNotification(trip)
    }

    private fun persistTripHistory() {
        val arr = JSONArray()
        for (item in history) {
            val obj = JSONObject().apply {
                put("ts", item.timestamp)
                put("dist", item.distanceKm)
                put("fuel", item.fuelLiters)
                put("avg", item.avgL100)
                put("dur", item.durationSec)
            }
            arr.put(obj)
        }
        prefs.edit().putString(PREF_TRIP_HISTORY, arr.toString()).apply()
    }

    private fun resolveTripHistoryListContainer(): LinearLayout {
        val fromBinding = runCatching {
            binding.javaClass.getField("layoutTripHistoryList").get(binding) as? LinearLayout
        }.getOrNull()
        if (fromBinding != null) return fromBinding

        val existingFallback = fallbackTripHistoryList
        if (existingFallback != null) return existingFallback

        val density = context.resources.displayMetrics.density
        val created = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }
        binding.layoutTripHistoryContainer.addView(created)
        fallbackTripHistoryList = created
        return created
    }
}
