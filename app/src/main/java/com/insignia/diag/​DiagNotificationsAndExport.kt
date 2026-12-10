package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class DiagNotificationsAndExport(
    private val context: Context,
    private val onLog: (String) -> Unit
) {
    companion object {
        const val CHANNEL_LIVE_ID = "insignia_live_status_channel"
        const val CHANNEL_TRIP_ID = "insignia_trip_channel"
        const val CHANNEL_DPF_ID = "insignia_dpf_channel"
        const val NOTIF_ID_LIVE_STATUS = 1001
        const val NOTIF_ID_DPF_REGEN = 2001
        private var nextTripNotifId = 3000
    }

    fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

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

    fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun formatTripDuration(durationSec: Long): String {
        val safeSec = durationSec.coerceAtLeast(0L)
        val hours = safeSec / 3600L
        val mins = (safeSec / 60L) % 60L
        val secs = safeSec % 60L
        return if (hours > 0) {
            "%d:%02d:%02d".format(Locale.US, hours, mins, secs)
        } else {
            "%02d:%02d".format(Locale.US, mins, secs)
        }
    }

    @SuppressLint("MissingPermission")
    fun updateLiveConnectionNotification(
        connected: Boolean,
        deviceLabel: String,
        speedKmh: Int,
        tripDistanceKm: Double,
        sootPercent: Int?,
        regenProgress: Int?
    ) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val distText = "%.1f km".format(Locale.getDefault(), tripDistanceKm).replace('.', ',')
        val sootText = sootPercent?.let { "DPF $it%" } ?: "DPF —"
        val regenText = regenProgress?.let { " · Wypalanie $it%" } ?: ""

        val title = if (connected) {
            "Połączono z autem · $deviceLabel"
        } else {
            "Aplikacja niepołączona · Oczekiwanie na BT"
        }

        val text = if (connected) {
            "Jazda aktywna ($speedKmh km/h) · Trasa: $distText · $sootText$regenText"
        } else {
            "Dotknij aplikację, aby połączyć z adapterem OBD"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_LIVE_ID)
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

    @SuppressLint("MissingPermission")
    fun sendTripCompletedNotification(trip: SavedTrip) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val distText = "%.1f km".format(Locale.getDefault(), trip.distanceKm).replace('.', ',')
        val timeText = formatTripDuration(trip.durationSec)
        val fuelText = "%.2f l".format(Locale.getDefault(), trip.fuelLiters).replace('.', ',')
        val avgText = "%.1f l/100".format(Locale.getDefault(), trip.avgL100).replace('.', ',')

        val body = "Dystans: $distText · Czas: $timeText · Paliwo: $fuelText ($avgText)"

        val notification = NotificationCompat.Builder(context, CHANNEL_TRIP_ID)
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

    @SuppressLint("MissingPermission")
    fun updateDpfRegenNotification(
        sootPercent: Int?,
        regenProgressPercent: Int,
        egtTempC: Int?
    ) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val sootLabel = sootPercent?.let { "$it%" } ?: "—"
        val progressClamped = regenProgressPercent.coerceIn(0, 100)
        val egtLabel = egtTempC?.let { " · $it°C" } ?: ""

        val text = "Zapełnienie DPF: $sootLabel · Wypalanie: $progressClamped%$egtLabel"

        val notification = NotificationCompat.Builder(context, CHANNEL_DPF_ID)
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

    @SuppressLint("MissingPermission")
    fun sendDpfRegenFinishedNotification(sootPercent: Int?) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIF_ID_DPF_REGEN)

        val sootLabel = sootPercent?.let { "$it%" } ?: "—"
        val text = "Wypalanie zakończone (100%) · Aktualne zapełnienie DPF: $sootLabel"

        val notification = NotificationCompat.Builder(context, CHANNEL_DPF_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Wypalanie DPF zakończone · Zapełnienie $sootLabel")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIF_ID_DPF_REGEN + 1, notification)
    }

    fun cancelDpfNotification() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIF_ID_DPF_REGEN)
    }

    fun saveTripToPhoneFile(index: Int, trip: SavedTrip) {
        val timeFormatted = formatTripDuration(trip.durationSec)
        val distText = "%.1f km".format(Locale.getDefault(), trip.distanceKm).replace('.', ',')
        val avgText = "%.1f l/100".format(Locale.getDefault(), trip.avgL100).replace('.', ',')
        val fuelText = "%.2f l".format(Locale.getDefault(), trip.fuelLiters).replace('.', ',')
        val safeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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

        writeReportFile(fileName, content, successPrefix = "Zapisano trasę", errorPrefix = "Błąd zapisu trasy na telefonie")
    }

    fun exportTripHistoryToCsv(tripHistory: List<SavedTrip>) {
        if (tripHistory.isEmpty()) {
            onLog("Brak tras w historii do eksportu CSV.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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
        writeReportFile(fileName, csvContent, successPrefix = "Wyeksportowano CSV", errorPrefix = "Błąd eksportu CSV")
    }

    fun exportDpfRegenHistoryToFile(dpfRegenHistory: List<DpfRegenRecord>) {
        if (dpfRegenHistory.isEmpty()) {
            onLog("Brak wypalań DPF do eksportu.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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
        writeReportFile(fileName, body, successPrefix = "Zapisano historię DPF", errorPrefix = "Błąd eksportu historii DPF")
    }

    fun saveDtcCodesToFile(codes: List<String>) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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
        writeReportFile(fileName, body, successPrefix = "Zapisano błędy DTC", errorPrefix = "Błąd zapisu błędów DTC")
    }

    private fun writeReportFile(fileName: String, content: String, successPrefix: String, errorPrefix: String) {
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.exists() || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                outFile.writeText(content, Charsets.UTF_8)
                onLog("$successPrefix w Pobrane: $fileName")
                return
            }
        } catch (_: Exception) {
        }
        try {
            val fallbackDir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
            val outFile = File(fallbackDir, fileName)
            outFile.writeText(content, Charsets.UTF_8)
            onLog("$successPrefix: ${outFile.absolutePath}")
        } catch (err: Exception) {
            onLog("$errorPrefix: ${err.message}")
        }
    }
}
