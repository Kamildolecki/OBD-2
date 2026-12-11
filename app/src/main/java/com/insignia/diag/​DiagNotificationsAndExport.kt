package com.insignia.diag

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
        const val CHANNEL_ALERT_ID = "insignia_safety_alerts_channel"

        const val NOTIF_ID_LIVE_STATUS = 1001
        const val NOTIF_ID_TRIP_STARTED = 1002
        const val NOTIF_ID_DPF_REGEN = 2001
        const val NOTIF_ID_DPF_FINISHED = 2002
        const val NOTIF_ID_SAFETY_ALERT = 4001

        private const val TRIP_NOTIF_ID_MIN = 3000
        private const val TRIP_NOTIF_ID_MAX = 3999
        private var nextTripNotifId = TRIP_NOTIF_ID_MIN
    }

    private var lastBlockedLogMs: Long = 0L

    fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val liveChannel = NotificationChannel(
            CHANNEL_LIVE_ID,
            "Status połączenia i jazdy",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Stałe powiadomienie o połączeniu z adapterem OBD, trasie i stanie DPF"
            setShowBadge(false)
        }

        val tripChannel = NotificationChannel(
            CHANNEL_TRIP_ID,
            "Trasy i spalanie",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Powiadomienia o rozpoczęciu i zakończeniu trasy: dystans, czas, spalanie i paliwo"
        }

        val dpfChannel = NotificationChannel(
            CHANNEL_DPF_ID,
            "Regeneracja filtra DPF",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Powiadomienia o rozpoczęciu, postępie i zakończeniu wypalania DPF"
        }

        val alertChannel = NotificationChannel(
            CHANNEL_ALERT_ID,
            "Alerty parametrów silnika i napięcia",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerty przekroczenia temperatur (płyn, olej, EGT) oraz spadku napięcia"
        }

        manager.createNotificationChannel(liveChannel)
        manager.createNotificationChannel(tripChannel)
        manager.createNotificationChannel(dpfChannel)
        manager.createNotificationChannel(alertChannel)
    }

    fun canPostNotifications(): Boolean {
        val enabledInSystem = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!enabledInSystem) {
            logBlockedOnce("Powiadomienia aplikacji są wyłączone w ustawieniach systemu.")
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                logBlockedOnce("Brak uprawnienia POST_NOTIFICATIONS (Android 13+).")
                return false
            }
        }
        return true
    }

    private fun logBlockedOnce(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastBlockedLogMs > 15_000L) {
            lastBlockedLogMs = now
            onLog("Powiadomienie pominięte: $reason")
        }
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

    private fun buildLaunchAppPendingIntent(requestCode: Int): PendingIntent? {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, requestCode, intent, flags)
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

        val safeSpeed = speedKmh.coerceAtLeast(0)
        val safeDist = tripDistanceKm.coerceAtLeast(0.0)
        val distText = "%.1f km".format(Locale.getDefault(), safeDist).replace('.', ',')
        val sootText = sootPercent?.coerceIn(0, 100)?.let { "DPF $it%" } ?: "DPF —"
        val regenText = regenProgress?.coerceIn(0, 100)?.let { " · Wypalanie $it%" } ?: ""

        val title = if (connected) {
            "Połączono · $deviceLabel"
        } else {
            "Rozłączono · Oczekiwanie na OBD"
        }

        val text = if (connected) {
            "$safeSpeed km/h · Trasa: $distText · $sootText$regenText"
        } else {
            "Dotknij, aby otworzyć Insignia Diag i połączyć z adapterem"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_LIVE_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(buildLaunchAppPendingIntent(NOTIF_ID_LIVE_STATUS))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setOngoing(connected)
            .setAutoCancel(!connected)
            .build()

        manager.notify(NOTIF_ID_LIVE_STATUS, notification)
    }

    @SuppressLint("MissingPermission")
    fun sendTripStartedNotification(rpm: Double, speedKmh: Int, coolantC: Int?) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val rpmText = "${rpm.toInt().coerceAtLeast(0)} obr./min"
        val spdText = "${speedKmh.coerceAtLeast(0)} km/h"
        val coolantText = coolantC?.let { " · Płyn $it °C" } ?: ""
        val body = "Wykryto pracę silnika ($rpmText · $spdText$coolantText)"

        val notification = NotificationCompat.Builder(context, CHANNEL_TRIP_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Jazda rozpoczęta")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(buildLaunchAppPendingIntent(NOTIF_ID_TRIP_STARTED))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIF_ID_TRIP_STARTED, notification)
        onLog("Powiadomienie: Jazda rozpoczęta ($rpmText).")
    }

    @SuppressLint("MissingPermission")
    fun sendTripCompletedNotification(trip: SavedTrip) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val distText = "%.1f km".format(Locale.getDefault(), trip.distanceKm.coerceAtLeast(0.0)).replace('.', ',')
        val timeText = formatTripDuration(trip.durationSec)
        val fuelText = "%.2f l".format(Locale.getDefault(), trip.fuelLiters.coerceAtLeast(0.0)).replace('.', ',')
        val avgText = "%.1f l/100".format(Locale.getDefault(), trip.avgL100.coerceAtLeast(0.0)).replace('.', ',')

        val body = "Dystans: $distText · Czas: $timeText · Spalanie: $avgText ($fuelText)"

        val id = nextTripNotifId++
        if (nextTripNotifId > TRIP_NOTIF_ID_MAX) {
            nextTripNotifId = TRIP_NOTIF_ID_MIN
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_TRIP_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle("Trasa zapisana · $distText")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(buildLaunchAppPendingIntent(id))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        manager.notify(id, notification)
        onLog("Powiadomienie: Trasa zapisana ($distText).")
    }

    @SuppressLint("MissingPermission")
    fun updateDpfRegenNotification(
        sootPercent: Int?,
        regenProgressPercent: Int,
        egtTempC: Int?
    ) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val sootLabel = sootPercent?.coerceIn(0, 100)?.let { "$it%" } ?: "—"
        val progressClamped = regenProgressPercent.coerceIn(0, 100)
        val egtLabel = egtTempC?.let { " · EGT $it °C" } ?: ""

        val title = "Wypalanie DPF: $progressClamped% · Sadza: $sootLabel"
        val text = "Postęp: $progressClamped% · Zapełnienie DPF: $sootLabel$egtLabel · Nie gaś silnika"

        val notification = NotificationCompat.Builder(context, CHANNEL_DPF_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(buildLaunchAppPendingIntent(NOTIF_ID_DPF_REGEN))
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

        val sootLabel = sootPercent?.coerceIn(0, 100)?.let { "$it%" } ?: "—"
        val title = "Wypalanie DPF zakończone · Sadza: $sootLabel"
        val text = "Proces regeneracji zakończony · Aktualne zapełnienie DPF: $sootLabel"

        val notification = NotificationCompat.Builder(context, CHANNEL_DPF_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(buildLaunchAppPendingIntent(NOTIF_ID_DPF_FINISHED))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIF_ID_DPF_FINISHED, notification)
        onLog("Powiadomienie: Wypalanie DPF zakończone ($sootLabel).")
    }

    fun cancelDpfNotification() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIF_ID_DPF_REGEN)
    }

    @SuppressLint("MissingPermission")
    fun sendSafetyAlertNotification(
        alertTitle: String,
        alertBody: String,
        alertKey: String
    ) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val stableSubId = (alertKey.hashCode() and 0x7FFF)
        val notifId = NOTIF_ID_SAFETY_ALERT + stableSubId

        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT_ID)
            .setSmallIcon(R.drawable.ic_launcher_ps_car_fg)
            .setContentTitle(alertTitle)
            .setContentText(alertBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alertBody))
            .setContentIntent(buildLaunchAppPendingIntent(notifId))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()

        manager.notify(notifId, notification)
        onLog("Powiadomienie alertu: $alertTitle.")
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val mime = if (fileName.endsWith(".csv", ignoreCase = true)) "text/csv" else "text/plain"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                    onLog("$successPrefix w Pobrane: $fileName")
                    return
                }
            } catch (_: Exception) {
            }
        }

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
