package com.insignia.diag

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context

open class InsigniaDiagWidgetProvider : AppWidgetProvider() {
    companion object {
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
            val providers = listOf(
                InsigniaDiagWidgetProvider::class.java,
                Widget1x1Provider::class.java,
                Widget1x2Provider::class.java,
                Widget2x1Provider::class.java,
                Widget2x2Provider::class.java,
                Widget2x3Provider::class.java,
                Widget3x3Provider::class.java,
                Widget4x2Provider::class.java,
                Widget4x4Provider::class.java
            )
            // Miejsce na aktualizację RemoteViews po podpięciu layoutów widgetów
            val _unused = listOf(
                context,
                appWidgetManager,
                connected,
                sootPercent,
                coolantC,
                oilTempC,
                rpm,
                speedKmh,
                tripKm,
                tripAvgL100,
                fuelPerHour,
                providers
            )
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
