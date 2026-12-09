package com.insignia.diag

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject

class DiagTileEditor(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val mainContainer: ViewGroup,
    private val anchorBeforeView: View?,
    private val isDarkTheme: () -> Boolean,
    private val onLayoutChanged: () -> Unit,
    private val onLog: (String) -> Unit
) {

    companion object {
        private const val PREF_TILES_JSON = "custom_main_tiles_v2"
    }

    data class TileConfig(
        val id: String,
        val defaultTitle: String,
        val defaultSubtitle: String,
        val isExtraLiveTile: Boolean = false,
        var customTitle: String? = null,
        var customSubtitle: String? = null,
        var visible: Boolean = true
    ) {
        val displayTitle: String
            get() = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle

        val displaySubtitle: String
            get() = customSubtitle?.trim()?.takeIf { it.isNotEmpty() } ?: defaultSubtitle
    }

    private val defaultTiles: List<TileConfig>
        get() = listOf(
            TileConfig("cardRpm", "⚙️ Obroty silnika", "OBR./MIN ×1000: 0,0", isExtraLiveTile = false, visible = true),
            TileConfig("cardSpeed", "🏁 Prędkość", "KM/H", isExtraLiveTile = false, visible = true),
            TileConfig("cardCoolant", "🌡️ PŁYN CHŁODNICZY", "Norma pracy: 85–95 °C", isExtraLiveTile = false, visible = true),
            TileConfig("cardTurbo", "💨 DOŁADOWANIE TURBO", "MAP: — kPa · baro: — kPa", isExtraLiveTile = false, visible = true),
            TileConfig("cardVoltage", "🔋 NAPIĘCIE / ALTERNATOR", "Akumulator / ładowanie", isExtraLiveTile = false, visible = true),
            TileConfig("cardOilTemp", "🛢️ TEMP. OLEJU", "Optymalna: 90–108 °C", isExtraLiveTile = false, visible = true),
            TileConfig("cardFuelTank", "⛽ PALIWO W BAKU", "Pozostało w baku (70 l)", isExtraLiveTile = false, visible = true),
            TileConfig("cardIntakeTemp", "❄️ TEMP. W DOLOCIE", "Powietrze za intercoolerem", isExtraLiveTile = false, visible = true),
            TileConfig("extra_egt", "🔥 TEMP. SPALIN EGT", "Czujnik spalin DPF", isExtraLiveTile = true, visible = false),
            TileConfig("extra_dpf", "🛡️ ZAPEŁNIENIE DPF", "Poziom sadzy w filtrze", isExtraLiveTile = true, visible = false),
            TileConfig("extra_rail", "⛽ CIŚNIENIE RAIL", "Szyna Common Rail", isExtraLiveTile = true, visible = false),
            TileConfig("extra_fuel_inst", "📉 SPALANIE CHWILOWE", "Chwilowe zużycie paliwa", isExtraLiveTile = true, visible = false),
            TileConfig("extra_egr", "♻️ ZAWÓR EGR", "Wysterowanie recyrkulacji", isExtraLiveTile = true, visible = false),
            TileConfig("extra_maf", "🌬️ PRZEPŁYW MAF", "Masa powietrza dolotowego", isExtraLiveTile = true, visible = false)
        )

    private val tiles = mutableListOf<TileConfig>()
    private val detachedTileViews = mutableMapOf<String, View>()
    private val extraValueViews = mutableMapOf<String, TextView>()
    private var lastLiveValues: Map<String, String> = emptyMap()

    private val gridContainer = LinearLayout(context).apply {
        id = View.generateViewId()
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(12)
        }
        orientation = LinearLayout.VERTICAL
    }

    fun initAndAttach() {
        loadTiles()
        detachOriginalTileViews()
        attachGridToMainContainer()
        rebuildGrid()
    }

    fun updateExtraLiveValues(valuesById: Map<String, String>) {
        lastLiveValues = valuesById
        for ((tileId, tv) in extraValueViews) {
            tv.text = valuesById[tileId] ?: "—"
        }
    }

    private fun detachOriginalTileViews() {
        val ids = defaultTiles.filter { !it.isExtraLiveTile }.map { it.id }
        for (tileId in ids) {
            val resId = context.resources.getIdentifier(tileId, "id", context.packageName)
            if (resId == 0) continue
            val view = mainContainer.findViewById<View>(resId) ?: continue
            val parent = view.parent as? ViewGroup
            parent?.removeView(view)
            detachedTileViews[tileId] = view
        }

        val toRemove = mutableListOf<View>()
        for (i in 0 until mainContainer.childCount) {
            val child = mainContainer.getChildAt(i)
            if (child !== gridContainer && child is LinearLayout && child.childCount == 0 && child.id == 0) {
                toRemove.add(child)
            }
        }
        toRemove.forEach { mainContainer.removeView(it) }
    }

    private fun attachGridToMainContainer() {
        if (gridContainer.parent != null) return
        val idx = if (anchorBeforeView != null) mainContainer.indexOfChild(anchorBeforeView) else -1
        if (idx >= 0) {
            mainContainer.addView(gridContainer, idx)
        } else {
            mainContainer.addView(gridContainer)
        }
    }

    private fun getOrBuildTileView(cfg: TileConfig): View {
        if (!cfg.isExtraLiveTile) {
            val existing = detachedTileViews[cfg.id]
            if (existing != null) {
                (existing.parent as? ViewGroup)?.removeView(existing)
                applyTileCustomLabels(cfg, existing)
                return existing
            }
        }

        val dark = isDarkTheme()
        val cardBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val stroke = Color.parseColor(if (dark) "#475569" else "#94A3B8")
        val titleColor = Color.parseColor(if (dark) "#CBD5E1" else "#6B7280")
        val valueColor = Color.parseColor(if (dark) "#F8FAFC" else "#111827")
        val subColor = Color.parseColor(if (dark) "#94A3B8" else "#6B7280")

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(cardBg)
                setStroke(dp(1), stroke)
            }
        }

        val tvTitle = TextView(context).apply {
            text = cfg.displayTitle
            setTextColor(titleColor)
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        val tvVal = TextView(context).apply {
            text = lastLiveValues[cfg.id] ?: "—"
            setTextColor(valueColor)
            textSize = 24f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        extraValueViews[cfg.id] = tvVal

        val tvSub = TextView(context).apply {
            text = cfg.displaySubtitle
            setTextColor(subColor)
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }

        card.addView(tvTitle)
        card.addView(tvVal)
        card.addView(tvSub)
        return card
    }

    fun rebuildGrid() {
        gridContainer.removeAllViews()
        extraValueViews.clear()

        val activeList = tiles.filter { it.visible }.ifEmpty {
            tiles.firstOrNull()?.visible = true
            tiles.filter { it.visible }
        }

        var i = 0
        while (i < activeList.size) {
            val row = LinearLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (i > 0) topMargin = dp(10)
                }
                orientation = LinearLayout.HORIZONTAL
            }

            val leftCfg = activeList[i]
            val leftView = getOrBuildTileView(leftCfg)
            bindLongPress(leftCfg, leftView)
            row.addView(
                leftView,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(5)
                }
            )

            if (i + 1 < activeList.size) {
                val rightCfg = activeList[i + 1]
                val rightView = getOrBuildTileView(rightCfg)
                bindLongPress(rightCfg, rightView)
                row.addView(
                    rightView,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(5)
                    }
                )
            } else {
                row.addView(
                    View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            marginStart = dp(5)
                        }
                    }
                )
            }

            gridContainer.addView(row)
            i += 2
        }

        updateExtraLiveValues(lastLiveValues)
        onLayoutChanged()
    }

    private fun applyTileCustomLabels(cfg: TileConfig, tileView: View) {
        when (cfg.id) {
            "cardRpm" -> {
                findTv(tileView, "tvRpmLabel")?.text = cfg.displayTitle
                if (!cfg.customSubtitle.isNullOrBlank()) {
                    findTv(tileView, "tvRpmSub")?.text = cfg.displaySubtitle
                }
            }
            "cardSpeed" -> {
                findTv(tileView, "tvSpeedLabel")?.text = cfg.displayTitle
                if (!cfg.customSubtitle.isNullOrBlank()) {
                    findTv(tileView, "tvSpeedUnit")?.text = cfg.displaySubtitle
                }
            }
            else -> {
                val textViews = collectTextViews(tileView)
                if (textViews.size >= 3) {
                    textViews.first().text = cfg.displayTitle
                    textViews.last().text = cfg.displaySubtitle
                }
            }
        }
    }

    private fun bindLongPress(cfg: TileConfig, tileView: View) {
        tileView.setOnLongClickListener {
            showTileEditorDialog(cfg)
            true
        }
    }

    private fun showTileEditorDialog(cfg: TileConfig) {
        val visibleList = tiles.filter { it.visible }
        val pos = (visibleList.indexOfFirst { it.id == cfg.id } + 1).coerceAtLeast(1)
        val total = visibleList.size.coerceAtLeast(1)
        val availableCount = tiles.count { !it.visible }
        val dark = isDarkTheme()

        val dialogBg = Color.parseColor(if (dark) "#111827" else "#FFFFFF")
        val itemBg = if (dark) "#1E293B" else "#F1F5F9"
        val itemStroke = if (dark) "#334155" else "#CBD5E1"
        val dangerBg = if (dark) "#451A1A" else "#FEE2E2"
        val dangerStroke = if (dark) "#991B1B" else "#FCA5A5"
        val primaryText = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val secondaryText = Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
            setBackgroundColor(dialogBg)
        }

        val tvHeader = TextView(context).apply {
            text = "🧩 Kafelek: ${cfg.displayTitle}"
            setTextColor(primaryText)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val tvSub = TextView(context).apply {
            text = "Sekcja główna · Pozycja $pos z $total"
            setTextColor(secondaryText)
            textSize = 12f
            setPadding(0, dp(3), 0, dp(12))
        }
        container.addView(tvHeader)
        container.addView(tvSub)

        lateinit var dialog: AlertDialog

        fun makeActionButton(
            label: String,
            bgHex: String,
            strokeHex: String,
            textColor: Int,
            onClick: () -> Unit
        ): Button {
            return Button(context).apply {
                text = label
                textSize = 13f
                setTextColor(textColor)
                textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                setPadding(dp(14), dp(12), dp(14), dp(12))
                backgroundTintList = null
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor(bgHex))
                    setStroke(dp(1), Color.parseColor(strokeHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
            }
        }

        container.addView(
            makeActionButton("⇄  Zamień miejscami z innym kafelkiem", itemBg, itemStroke, primaryText) {
                showSwapTileDialog(cfg)
            }
        )
        container.addView(
            makeActionButton("✏️  Edytuj nazwę i opis kafelka", itemBg, itemStroke, primaryText) {
                showRenameTileDialog(cfg)
            }
        )
        container.addView(
            makeActionButton(
                "+  Dodaj kafelek ($availableCount dostępnych)",
                itemBg,
                itemStroke,
                primaryText
            ) {
                showAddHiddenTileDialog()
            }
        )
        container.addView(
            makeActionButton(
                "🗑️  Ukryj / usuń ten kafelek z ekranu",
                dangerBg,
                dangerStroke,
                Color.parseColor(if (dark) "#FCA5A5" else "#991B1B")
            ) {
                hideTile(cfg)
            }
        )
        container.addView(
            makeActionButton("↺  Przywróć domyślny układ sekcji głównej", itemBg, itemStroke, primaryText) {
                resetDefaultLayout()
            }
        )
        container.addView(
            makeActionButton("Anuluj", itemBg, itemStroke, secondaryText) {}
        )

        dialog = AlertDialog.Builder(context)
            .setView(container)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    private fun showSwapTileDialog(source: TileConfig) {
        val candidates = tiles.filter { it.visible && it.id != source.id }
        if (candidates.isEmpty()) {
            onLog("Brak innych widocznych kafelków do zamiany.")
            return
        }
        val labels = candidates.mapIndexed { index, t -> "${index + 1}. ${t.displayTitle}" }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("Zamień „${source.displayTitle}” z:")
            .setItems(labels) { _, which ->
                val target = candidates[which]
                val idxA = tiles.indexOfFirst { it.id == source.id }
                val idxB = tiles.indexOfFirst { it.id == target.id }
                if (idxA >= 0 && idxB >= 0) {
                    val tmp = tiles[idxA]
                    tiles[idxA] = tiles[idxB]
                    tiles[idxB] = tmp
                    saveTiles()
                    rebuildGrid()
                    onLog("Zamieniono miejscami kafelki: ${source.displayTitle} ↔ ${target.displayTitle}.")
                }
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun showRenameTileDialog(cfg: TileConfig) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val etTitle = EditText(context).apply {
            hint = "Nazwa kafelka"
            setText(cfg.displayTitle)
            setSelection(text.length)
        }
        val etSub = EditText(context).apply {
            hint = "Opis / podtytuł"
            setText(cfg.displaySubtitle)
            setSelection(text.length)
        }
        box.addView(etTitle)
        box.addView(etSub)

        AlertDialog.Builder(context)
            .setTitle("Edytuj kafelek")
            .setView(box)
            .setPositiveButton("Zapisz") { _, _ ->
                val newTitle = etTitle.text?.toString()?.trim().orEmpty()
                val newSub = etSub.text?.toString()?.trim().orEmpty()
                cfg.customTitle = if (newTitle.isEmpty() || newTitle == cfg.defaultTitle) null else newTitle
                cfg.customSubtitle = if (newSub.isEmpty() || newSub == cfg.defaultSubtitle) null else newSub
                saveTiles()
                rebuildGrid()
                onLog("Zaktualizowano etykietę kafelka: ${cfg.displayTitle}.")
            }
            .setNeutralButton("Domyślne") { _, _ ->
                cfg.customTitle = null
                cfg.customSubtitle = null
                saveTiles()
                rebuildGrid()
                onLog("Przywrócono domyślną nazwę kafelka ${cfg.defaultTitle}.")
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun showAddHiddenTileDialog() {
        val hidden = tiles.filter { !it.visible }
        if (hidden.isEmpty()) {
            onLog("Wszystkie dostępne kafelki są już widoczne na ekranie.")
            return
        }
        val labels = hidden.map { "+ ${it.displayTitle}" }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("Dodaj kafelek do ekranu głównego")
            .setItems(labels) { _, which ->
                val chosen = hidden[which]
                chosen.visible = true
                saveTiles()
                rebuildGrid()
                onLog("Dodano kafelek: ${chosen.displayTitle}.")
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun hideTile(cfg: TileConfig) {
        if (tiles.count { it.visible } <= 1) {
            onLog("Na ekranie głównym musi pozostać co najmniej jeden kafelek.")
            return
        }
        cfg.visible = false
        saveTiles()
        rebuildGrid()
        onLog("Ukryto kafelek: ${cfg.displayTitle}.")
    }

    private fun resetDefaultLayout() {
        tiles.clear()
        tiles.addAll(defaultTiles)
        saveTiles()
        rebuildGrid()
        onLog("Przywrócono domyślny układ kafelków sekcji głównej.")
    }

    private fun loadTiles() {
        tiles.clear()
        val defaults = defaultTiles
        val raw = prefs.getString(PREF_TILES_JSON, null)
        if (raw.isNullOrBlank()) {
            tiles.addAll(defaults)
            return
        }

        val byId = defaults.associateBy { it.id }.toMutableMap()
        val ordered = mutableListOf<TileConfig>()

        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val base = byId.remove(id) ?: continue
                base.customTitle = obj.optString("customTitle", "").takeIf { it.isNotEmpty() }
                base.customSubtitle = obj.optString("customSubtitle", "").takeIf { it.isNotEmpty() }
                base.visible = obj.optBoolean("visible", base.visible)
                ordered.add(base)
            }
        }
        ordered.addAll(byId.values)
        tiles.addAll(if (ordered.isEmpty()) defaults else ordered)
    }

    private fun saveTiles() {
        val arr = JSONArray()
        for (cfg in tiles) {
            arr.put(
                JSONObject().apply {
                    put("id", cfg.id)
                    put("customTitle", cfg.customTitle ?: "")
                    put("customSubtitle", cfg.customSubtitle ?: "")
                    put("visible", cfg.visible)
                }
            )
        }
        prefs.edit().putString(PREF_TILES_JSON, arr.toString()).apply()
    }

    private fun findTv(root: View, resName: String): TextView? {
        val id = context.resources.getIdentifier(resName, "id", context.packageName)
        if (id == 0) return null
        return root.findViewById(id) as? TextView
    }

    private fun collectTextViews(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (root is TextView) {
            out.add(root)
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out.addAll(collectTextViews(root.getChildAt(i)))
            }
        }
        return out
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }
}
