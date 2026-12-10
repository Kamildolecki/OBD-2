package com.insignia.diag

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal class DiagDpfController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val notifierAndExport: DiagNotificationsAndExport,
    private val isDarkTheme: () -> Boolean
) {
    companion object {
        private const val PREF_DPF_HISTORY = "dpf_regen_history_20"
        private const val MAX_HISTORY_ITEMS = 20
        private const val DPF_WARN_PERCENT = 70
        private const val DPF_CRITICAL_PERCENT = 85
    }

    private val history = mutableListOf<DpfRegenRecord>()
    val dpfRegenHistory: List<DpfRegenRecord>
        get() = history

    private var currentSootPercent: Int? = null
    private var currentDistanceKm: Int? = null
    private var currentEgtC: Int? = null
    private var currentDiffPressureKpa: Double? = null
    private var smoothedDiffKpa: Double? = null
    private var smoothedEgtC: Double? = null
    private var currentRegenActive: Boolean = false

    private lateinit var tvDpfStatsSummary: TextView
    private lateinit var btnShowDpfRegenHistory: Button

    private inline fun <reified T : View> findView(resName: String): T? {
        val id = context.resources.getIdentifier(resName, "id", context.packageName)
        if (id == 0) return null
        val root = (context as? MainActivity)?.findViewById<View>(android.R.id.content)
        return root?.findViewById(id) as? T
    }

    private fun resolveDpfBarColor(pct: Int, dark: Boolean, regenActive: Boolean): Int = when {
        regenActive -> Color.parseColor("#F59E0B")
        pct >= DPF_CRITICAL_PERCENT -> Color.parseColor("#DC2626")
        pct >= DPF_WARN_PERCENT -> Color.parseColor("#EA580C")
        dark -> Color.parseColor("#22C55E")
        else -> Color.parseColor("#16A34A")
    }

    private fun ensureDpfBarDrawable(bar: ProgressBar, dark: Boolean, fillColor: Int) {
        val density = context.resources.displayMetrics.density
        val targetHeightPx = (24f * density).toInt().coerceAtLeast(22)
        val lp = bar.layoutParams
        if (lp != null && lp.height != targetHeightPx) {
            lp.height = targetHeightPx
            bar.layoutParams = lp
        }
        val radiusPx = targetHeightPx / 2f
        val trackColor = Color.parseColor(if (dark) "#1E293B" else "#E2E8F0")
        val borderColor = Color.parseColor(if (dark) "#475569" else "#94A3B8")

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(trackColor)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
        }
        val fg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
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
    }

    private fun setBarPercent(bar: ProgressBar, pct: Int, dark: Boolean, regenActive: Boolean) {
        val clamped = pct.coerceIn(0, 100)
        val fillColor = resolveDpfBarColor(clamped, dark, regenActive)

        if (bar.progressDrawable !is LayerDrawable) {
            ensureDpfBarDrawable(bar, dark, fillColor)
        } else {
            val layer = bar.progressDrawable as LayerDrawable
            val clip = layer.findDrawableByLayerId(android.R.id.progress) as? ClipDrawable
            val fg = clip?.drawable as? GradientDrawable
            fg?.setColor(fillColor)
        }

        bar.max = 100
        bar.progress = clamped
        val drawable = bar.progressDrawable?.mutate() ?: return
        if (drawable is LayerDrawable) {
            drawable.findDrawableByLayerId(android.R.id.progress)?.level = clamped * 100
            drawable.level = clamped * 100
        } else {
            drawable.level = clamped * 100
        }
        bar.requestLayout()
        bar.invalidate()
    }

    fun updateLiveTelemetry(
        sootPercent: Int?,
        distanceSinceRegenKm: Int?,
        egtTempC: Int?,
        diffPressureKpa: Double?,
        regenActive: Boolean
    ) {
        if (sootPercent != null) currentSootPercent = sootPercent.coerceIn(0, 100)
        if (distanceSinceRegenKm != null && distanceSinceRegenKm >= 0) {
            currentDistanceKm = distanceSinceRegenKm
        }
        if (egtTempC != null && egtTempC in -40..950) {
            smoothedEgtC = if (smoothedEgtC == null) {
                egtTempC.toDouble()
            } else {
                smoothedEgtC!! + 0.35 * (egtTempC.toDouble() - smoothedEgtC!!)
            }
            currentEgtC = smoothedEgtC?.toInt()
        }
        if (diffPressureKpa != null && diffPressureKpa in -20.0..120.0) {
            smoothedDiffKpa = if (smoothedDiffKpa == null) {
                diffPressureKpa
            } else {
                smoothedDiffKpa!! + 0.30 * (diffPressureKpa - smoothedDiffKpa!!)
            }
            currentDiffPressureKpa = smoothedDiffKpa
        }
        currentRegenActive = regenActive
        applyLiveCards()
    }

    private fun applyLiveCards() {
        val dark = isDarkTheme()
        val valueColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val pct = (currentSootPercent ?: 0).coerceIn(0, 100)

        findView<TextView>("tvDpfSootValue")?.apply {
            text = currentSootPercent?.let { "$it%" } ?: "— %"
            setTextColor(valueColor)
        }

        findView<View>("dpfBigBar")?.let { barView ->
            when (barView) {
                is DpfBarView -> barView.setDpfPercent(
                    value = pct,
                    threshold = DPF_CRITICAL_PERCENT,
                    isRegenActive = currentRegenActive
                )
                is ProgressBar -> setBarPercent(barView, pct, dark, currentRegenActive)
            }
        }

        findView<DpfBarView>("dpfBarView")?.setDpfPercent(
            value = pct,
            threshold = DPF_CRITICAL_PERCENT,
            isRegenActive = currentRegenActive
        )

        findView<TextView>("tvDpfDistanceValue")?.apply {
            text = currentDistanceKm?.let { "$it km" } ?: "— km"
            setTextColor(valueColor)
        }

        findView<TextView>("tvDpfTempValue")?.apply {
            text = currentEgtC?.let { "$it °C" } ?: "— °C"
            setTextColor(valueColor)
        }

        findView<TextView>("tvDpfDiffValue")?.apply {
            text = currentDiffPressureKpa?.let {
                "${"%.1f".format(Locale.US, it).replace('.', ',')} kPa"
            } ?: "— kPa"
            setTextColor(valueColor)
        }

        findView<TextView>("tvDpfStateSubtitle")?.apply {
            text = when {
                currentRegenActive -> "🔥 Wypalanie w toku — nie gaś silnika"
                currentSootPercent == null && currentEgtC == null -> "Oczekiwanie na odczyt"
                (currentSootPercent ?: 0) >= DPF_CRITICAL_PERCENT -> "⚠️ Wysoki poziom sadzy — planowane wypalanie"
                (currentSootPercent ?: 0) >= DPF_WARN_PERCENT -> "🟠 Zbliża się wypalanie DPF"
                else -> "Stan prawidłowy"
            }
        }
    }

    fun loadHistory() {
        history.clear()
        val rawJson = prefs.getString(PREF_DPF_HISTORY, null) ?: return
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                history.add(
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

    fun attachToGroup(dpfGroupContent: LinearLayout) {
        val density = context.resources.displayMetrics.density
        val pad = (12 * density).toInt()

        tvDpfStatsSummary = TextView(context).apply {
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

        btnShowDpfRegenHistory = Button(context).apply {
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
            setOnClickListener { showHistoryDialog() }
        }

        dpfGroupContent.addView(tvDpfStatsSummary)
        dpfGroupContent.addView(btnShowDpfRegenHistory)
        updateStatsUi()
    }

    fun updateStatsUi() {
        applyLiveCards()
        if (!::tvDpfStatsSummary.isInitialized || !::btnShowDpfRegenHistory.isInitialized) return
        val dark = isDarkTheme()
        val primary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val cardBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val cardStroke = Color.parseColor(if (dark) "#0369A1" else "#0284C7")
        val btnBg = Color.parseColor(if (dark) "#0284C7" else "#0369A1")

        DiagUiHelpers.styleRoundedCard(tvDpfStatsSummary, fillColor = cardBg, strokeColor = cardStroke, radiusDp = 12f)
        tvDpfStatsSummary.setTextColor(primary)

        DiagUiHelpers.styleRoundedCard(btnShowDpfRegenHistory, fillColor = btnBg, strokeColor = cardStroke, radiusDp = 12f)
        btnShowDpfRegenHistory.backgroundTintList = null
        btnShowDpfRegenHistory.setTextColor(Color.WHITE)

        val count = history.size
        val last = history.firstOrNull()
        val distances = history.mapNotNull { it.regenDistanceKm }
        val avgDistText = if (distances.isNotEmpty()) {
            "${distances.average().toInt()} km"
        } else {
            "— km"
        }

        val lastText = if (last != null) {
            val sootRange = "${last.sootStart?.let { "$it%" } ?: "—"}→${last.sootEnd?.let { "$it%" } ?: "—"}"
            "${last.startTimestamp} ($sootRange, ${notifierAndExport.formatTripDuration(last.durationSec)})"
        } else {
            "brak zapisów"
        }

        tvDpfStatsSummary.text =
            "📈 Wypalania ($count/$MAX_HISTORY_ITEMS) · Śr. dystans: $avgDistText\n" +
                "🕒 Ostatnie: $lastText"
    }

    fun recordCompletedRegen(
        startSootPercent: Int?,
        endSootPercent: Int?,
        startTimeMs: Long?,
        activeStartTimestamp: String?,
        activeMaxEgtC: Int?,
        activeDistanceKm: Int?,
        lastDistanceKm: Int?,
        egtTempC: Int?,
        nowMs: Long,
        statusNote: String
    ) {
        val startMs = startTimeMs ?: nowMs
        val durationSec = ((nowMs - startMs) / 1000L).coerceAtLeast(1L)
        val nowStr = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(nowMs))
        val startStr = activeStartTimestamp ?: nowStr
        val distKm = activeDistanceKm ?: lastDistanceKm

        val record = DpfRegenRecord(
            startTimestamp = startStr,
            endTimestamp = nowStr,
            durationSec = durationSec,
            sootStart = startSootPercent,
            sootEnd = endSootPercent,
            maxEgtC = activeMaxEgtC ?: egtTempC,
            regenDistanceKm = distKm,
            statusNote = statusNote
        )

        history.add(0, record)
        while (history.size > MAX_HISTORY_ITEMS) {
            history.removeAt(history.lastIndex)
        }
        persistHistory()
        updateStatsUi()
    }

    fun showHistoryDialog() {
        val dark = isDarkTheme()
        val density = context.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val cardPad = (12 * density).toInt()

        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val rowBg = Color.parseColor(if (dark) "#1A2336" else "#F8FAFC")
        val rowStroke = Color.parseColor(if (dark) "#2E3D59" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#64748B")

        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        DiagUiHelpers.styleRoundedCard(root, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(context).apply {
            text = "📊 Statystyki wypalań DPF (${history.size}/$MAX_HISTORY_ITEMS)"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        root.addView(titleTv)

        val avgDurSec = if (history.isNotEmpty()) {
            history.map { it.durationSec }.average().toLong()
        } else {
            0L
        }
        val avgDist = if (history.any { it.regenDistanceKm != null }) {
            "${history.mapNotNull { it.regenDistanceKm }.average().toInt()} km"
        } else {
            "— km"
        }

        val summaryTv = TextView(context).apply {
            text = "Średni czas: ${if (history.isNotEmpty()) notifierAndExport.formatTripDuration(avgDurSec) else "—"} · Średni dystans: $avgDist"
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

        if (history.isEmpty()) {
            val emptyTv = TextView(context).apply {
                text = "Brak zapisanych wypalań DPF. Proces zapisze się automatycznie po wykryciu i zakończeniu regeneracji."
                textSize = 13.5f
                setTextColor(textSecondary)
                setPadding(cardPad, cardPad, cardPad, cardPad)
            }
            DiagUiHelpers.styleRoundedCard(emptyTv, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
            root.addView(emptyTv)
        } else {
            history.forEachIndexed { idx, rec ->
                val itemTv = TextView(context).apply {
                    val sootInfo = "${rec.sootStart?.let { "$it%" } ?: "—"} → ${rec.sootEnd?.let { "$it%" } ?: "—"}"
                    val egtInfo = rec.maxEgtC?.let { "$it °C" } ?: "— °C"
                    val distInfo = rec.regenDistanceKm?.let { "$it km" } ?: "— km"
                    text = "#${idx + 1} · ${rec.startTimestamp} → ${rec.endTimestamp} (${rec.statusNote})\n" +
                        "Sadza: $sootInfo · Czas: ${notifierAndExport.formatTripDuration(rec.durationSec)} · Max EGT: $egtInfo · Dystans: $distInfo"
                    textSize = 12.5f
                    setTextColor(textPrimary)
                    setPadding(cardPad, (10 * density).toInt(), cardPad, (10 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * density).toInt() }
                }
                DiagUiHelpers.styleRoundedCard(itemTv, fillColor = rowBg, strokeColor = rowStroke, radiusDp = 12f)
                root.addView(itemTv)
            }
        }

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        val exportBtn = Button(context).apply {
            text = "💾 Eksport"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener { notifierAndExport.exportDpfRegenHistoryToFile(history) }
        }
        DiagUiHelpers.styleRoundedCard(
            exportBtn,
            fillColor = Color.parseColor("#2563EB"),
            strokeColor = Color.parseColor("#1D4ED8"),
            radiusDp = 12f
        )

        val closeBtn = Button(context).apply {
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
        DiagUiHelpers.styleRoundedCard(
            closeBtn,
            fillColor = Color.parseColor(if (dark) "#263248" else "#E2E8F0"),
            strokeColor = rowStroke,
            radiusDp = 12f
        )

        btnRow.addView(exportBtn)
        btnRow.addView(closeBtn)
        root.addView(btnRow)

        scroll.addView(root)
        val dialog = AlertDialog.Builder(context)
            .setView(scroll)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialogRef = dialog
        dialog.show()
    }

    private fun persistHistory() {
        val arr = JSONArray()
        for (item in history) {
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
        prefs.edit().putString(PREF_DPF_HISTORY, arr.toString()).apply()
    }
}
