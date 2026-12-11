package com.insignia.diag

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

object WidgetFieldConfig {
    const val FIELD_STATUS = "status"
    const val FIELD_DPF = "dpf"
    const val FIELD_COOLANT = "coolant"
    const val FIELD_OIL = "oil"
    const val FIELD_RPM_SPEED = "rpm_speed"
    const val FIELD_FUEL = "fuel"
    const val FIELD_TRIP = "trip"

    val ALL_FIELDS: List<Pair<String, String>> = listOf(
        FIELD_STATUS to "● Status połączenia BT",
        FIELD_DPF to "🫧 Zapełnienie DPF (%)",
        FIELD_COOLANT to "🌡️ Temperatura płynu chłodzącego (°C)",
        FIELD_OIL to "🛢️ Temperatura oleju (°C)",
        FIELD_RPM_SPEED to "⏱️ Obroty i prędkość (RPM · km/h)",
        FIELD_FUEL to "⛽ Spalanie (średnie l/100 · l/h)",
        FIELD_TRIP to "🛣️ Dystans trasy (km)"
    )

    private const val PREFS_NAME = "insignia_widget_fields_prefs"

    fun defaultFieldsForSize(sizeTag: String): Set<String> {
        return when (sizeTag) {
            "1x1" -> setOf(FIELD_DPF)
            "2x1" -> setOf(FIELD_DPF, FIELD_COOLANT)
            "1x2" -> setOf(FIELD_DPF, FIELD_COOLANT, FIELD_TRIP)
            else -> setOf(
                FIELD_STATUS,
                FIELD_DPF,
                FIELD_COOLANT,
                FIELD_OIL,
                FIELD_RPM_SPEED,
                FIELD_FUEL,
                FIELD_TRIP
            )
        }
    }

    fun getSelectedFields(context: Context, appWidgetId: Int, sizeTag: String): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getStringSet("widget_$appWidgetId", null)
        return saved?.toSet() ?: defaultFieldsForSize(sizeTag)
    }

    fun saveSelectedFields(context: Context, appWidgetId: Int, fields: Set<String>) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("widget_$appWidgetId", fields.toSet()).apply()
    }
}

class WidgetConfigActivity : AppCompatActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var sizeTag: String = "2x2"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        sizeTag = intent?.getStringExtra("size_tag") ?: "2x2"

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val gap = (10 * density).toInt()

        val bgDark = Color.parseColor("#0B0F19")
        val cardDark = Color.parseColor("#131A2A")
        val strokeDark = Color.parseColor("#2E3D59")
        val textPrimary = Color.parseColor("#F9FAFB")
        val textSecondary = Color.parseColor("#9CA3AF")
        val accentBlue = Color.parseColor("#2563EB")

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgDark)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val titleTv = TextView(this).apply {
            text = "⚙️ Wybierz dane w widgetcie ($sizeTag)"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }

        val subtitleTv = TextView(this).apply {
            text = "Zaznacz pola, które mają być widoczne na tym kafelku."
            textSize = 13f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (14 * density).toInt()
            }
        }

        root.addView(titleTv)
        root.addView(subtitleTv)

        val currentSelection = WidgetFieldConfig.getSelectedFields(this, appWidgetId, sizeTag).toMutableSet()
        val checkBoxes = mutableMapOf<String, CheckBox>()

        WidgetFieldConfig.ALL_FIELDS.forEach { (key, label) ->
            val rowCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(
                    (12 * density).toInt(),
                    (8 * density).toInt(),
                    (12 * density).toInt(),
                    (8 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * density
                    setColor(cardDark)
                    setStroke((1 * density).toInt().coerceAtLeast(1), strokeDark)
                }
            }

            val cb = CheckBox(this).apply {
                text = label
                textSize = 14f
                setTextColor(textPrimary)
                isChecked = currentSelection.contains(key)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            rowCard.setOnClickListener { cb.toggle() }
            rowCard.addView(cb)
            root.addView(rowCard)
            checkBoxes[key] = cb
        }

        val btnSave = Button(this).apply {
            text = "✓ Zapisz konfigurację"
            setAllCaps(false)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            setPadding(pad, (13 * density).toInt(), pad, (13 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(accentBlue)
            }
            setOnClickListener {
                val chosen = checkBoxes.filterValues { it.isChecked }.keys.toMutableSet()
                if (chosen.isEmpty()) {
                    chosen.add(WidgetFieldConfig.FIELD_DPF)
                }
                WidgetFieldConfig.saveSelectedFields(this@WidgetConfigActivity, appWidgetId, chosen)

                val appWidgetManager = AppWidgetManager.getInstance(this@WidgetConfigActivity)
                val provider = when (sizeTag) {
                    "1x1" -> Widget1x1Provider()
                    "1x2" -> Widget1x2Provider()
                    "2x1" -> Widget2x1Provider()
                    "4x1" -> InsigniaDiagWidgetProvider()
                    "2x2" -> Widget2x2Provider()
                    "2x3" -> Widget2x3Provider()
                    "4x2" -> Widget4x2Provider()
                    "3x3" -> Widget3x3Provider()
                    "4x4" -> Widget4x4Provider()
                    else -> InsigniaDiagWidgetProvider()
                }
                provider.onUpdate(this@WidgetConfigActivity, appWidgetManager, intArrayOf(appWidgetId))

                val resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                setResult(RESULT_OK, resultIntent)
                finish()
            }
        }

        root.addView(btnSave)
        scroll.addView(root)
        setContentView(scroll)
    }
}
