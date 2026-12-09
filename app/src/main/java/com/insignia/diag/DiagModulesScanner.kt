package com.insignia.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.insignia.diag.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class DiagModulesScanner(
    private val context: Context,
    private val binding: ActivityMainBinding,
    private val isConnected: () -> Boolean,
    private val sendRawCommand: (String, Long) -> String,
    private val isDarkTheme: () -> Boolean,
    private val onLog: (String) -> Unit
) {
    private val moduleResults = linkedMapOf<String, ModuleScanResult>()
    private val moduleCardViews = linkedMapOf<String, LinearLayout>()
    private val moduleTitleViews = linkedMapOf<String, TextView>()
    private val moduleStatusViews = linkedMapOf<String, TextView>()
    private val moduleSubViews = linkedMapOf<String, TextView>()

    var isScanningModules: Boolean = false
        private set

    fun buildModuleCards() {
        val grid = binding.layoutModulesGrid
        grid.removeAllViews()
        moduleCardViews.clear()
        moduleTitleViews.clear()
        moduleStatusViews.clear()
        moduleSubViews.clear()

        val density = context.resources.displayMetrics.density
        val dark = isDarkTheme()

        for (i in VEHICLE_MODULES.indices step 2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (i > 0) topMargin = (8 * density).toInt()
                }
            }

            for (offset in 0..1) {
                val idx = i + offset
                if (idx >= VEHICLE_MODULES.size) {
                    val spacer = View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    row.addView(spacer)
                    continue
                }

                val mod = VEHICLE_MODULES[idx]
                val existing = moduleResults[mod.id]

                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (offset == 0) rightMargin = (4 * density).toInt()
                        else leftMargin = (4 * density).toInt()
                    }
                    setPadding(
                        (12 * density).toInt(),
                        (10 * density).toInt(),
                        (12 * density).toInt(),
                        (10 * density).toInt()
                    )
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showModuleDetailsDialog(mod) }
                }

                val titleTv = TextView(context).apply {
                    text = "${mod.name} (${mod.txHeader})"
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                }

                val statusTv = TextView(context).apply {
                    text = existing?.statusText ?: "Nie skanowano"
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * density).toInt() }
                }

                val subTv = TextView(context).apply {
                    text = existing?.summaryText ?: mod.subtitle
                    textSize = 11.5f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (2 * density).toInt() }
                }

                card.addView(titleTv)
                card.addView(statusTv)
                card.addView(subTv)
                row.addView(card)

                moduleCardViews[mod.id] = card
                moduleTitleViews[mod.id] = titleTv
                moduleStatusViews[mod.id] = statusTv
                moduleSubViews[mod.id] = subTv

                styleModuleCard(card, titleTv, statusTv, subTv, existing, dark)
            }

            grid.addView(row)
        }
    }

    fun refreshModuleCardsTheme() {
        val dark = isDarkTheme()
        for (mod in VEHICLE_MODULES) {
            val card = moduleCardViews[mod.id] ?: continue
            val titleTv = moduleTitleViews[mod.id] ?: continue
            val statusTv = moduleStatusViews[mod.id] ?: continue
            val subTv = moduleSubViews[mod.id] ?: continue
            styleModuleCard(card, titleTv, statusTv, subTv, moduleResults[mod.id], dark)
        }
    }

    suspend fun scanAllModules() {
        if (!isConnected()) {
            onLog("Skaner modułów: brak połączenia ELM327/BT.")
            return
        }
        if (isScanningModules) {
            onLog("Skaner modułów już trwa.")
            return
        }

        isScanningModules = true
        withContext(Dispatchers.Main) {
            binding.btnScanModules.isEnabled = false
            binding.tvModulesSummary.text = "Skanowanie 0/${VEHICLE_MODULES.size} modułów..."
        }

        var respondedCount = 0
        var dtcModulesCount = 0

        try {
            for ((index, mod) in VEHICLE_MODULES.withIndex()) {
                if (!isConnected()) break

                withContext(Dispatchers.Main) {
                    binding.tvModulesSummary.text = "Skanowanie ${index + 1}/${VEHICLE_MODULES.size}: ${mod.name}..."
                }

                val res = withContext(Dispatchers.IO) { querySingleModule(mod) }
                moduleResults[mod.id] = res
                if (res.responded) {
                    respondedCount++
                    if (res.dtcCodes.isNotEmpty()) dtcModulesCount++
                }

                withContext(Dispatchers.Main) {
                    val card = moduleCardViews[mod.id]
                    val titleTv = moduleTitleViews[mod.id]
                    val statusTv = moduleStatusViews[mod.id]
                    val subTv = moduleSubViews[mod.id]
                    if (card != null && titleTv != null && statusTv != null && subTv != null) {
                        statusTv.text = res.statusText
                        subTv.text = res.summaryText
                        styleModuleCard(card, titleTv, statusTv, subTv, res, isDarkTheme())
                    }
                    binding.tvModulesSummary.text =
                        "Aktywne: $respondedCount/${VEHICLE_MODULES.size} · Błędy DTC: $dtcModulesCount modułów"
                }
                delay(70L)
            }
        } finally {
            withContext(Dispatchers.IO) {
                runCatching {
                    sendRawCommand("AT SH 7E0", 400L)
                    sendRawCommand("AT CRA 7E8", 400L)
                }
            }
            isScanningModules = false
            withContext(Dispatchers.Main) {
                binding.btnScanModules.isEnabled = isConnected()
                if (respondedCount == 0 && !isConnected()) {
                    binding.tvModulesSummary.text = "Skan przerwany — brak połączenia"
                } else {
                    binding.tvModulesSummary.text =
                        "Gotowe: aktywne $respondedCount/${VEHICLE_MODULES.size} · Moduły z DTC: $dtcModulesCount"
                }
            }
            onLog("Zakończono skan modułów: aktywne $respondedCount/${VEHICLE_MODULES.size}, z DTC: $dtcModulesCount.")
        }
    }

    private fun querySingleModule(mod: VehicleModuleSpec): ModuleScanResult {
        val rawLog = StringBuilder()

        fun runCmd(cmd: String, waitMs: Long = 550L): String {
            val resp = sendRawCommand(cmd, waitMs)
            rawLog.append("> $cmd\n$resp\n\n")
            return resp
        }

        val shResp = runCmd("AT SH ${mod.txHeader}", 450L)
        val craResp = runCmd("AT CRA ${mod.rxHeader}", 450L)
        if (shResp.contains("ERROR", ignoreCase = true) || craResp.contains("ERROR", ignoreCase = true)) {
            return ModuleScanResult(
                module = mod,
                responded = false,
                statusText = "Błąd nagłówka",
                summaryText = "ELM odrzucił ${mod.txHeader}→${mod.rxHeader}",
                rawDump = rawLog.toString().trim()
            )
        }

        val dtcCodes = linkedSetOf<String>()
        var anyPositiveReply = false

        val mode03Resp = runCmd("03", 650L)
        if (ObdParsers.isPositiveObdResponse(mode03Resp, "43")) {
            anyPositiveReply = true
            dtcCodes.addAll(ObdParsers.parseDtcFromResponse(mode03Resp, "43"))
        }

        val mode07Resp = runCmd("07", 650L)
        if (ObdParsers.isPositiveObdResponse(mode07Resp, "47")) {
            anyPositiveReply = true
            dtcCodes.addAll(ObdParsers.parseDtcFromResponse(mode07Resp, "47"))
        }

        val mode0aResp = runCmd("0A", 650L)
        if (ObdParsers.isPositiveObdResponse(mode0aResp, "4A")) {
            anyPositiveReply = true
            dtcCodes.addAll(ObdParsers.parseDtcFromResponse(mode0aResp, "4A"))
        }

        var supportedPidsSummary: String? = null
        if (!anyPositiveReply) {
            val pid0100Resp = runCmd("0100", 600L)
            if (ObdParsers.isPositiveObdResponse(pid0100Resp, "41")) {
                anyPositiveReply = true
                supportedPidsSummary = "PID 0100 OK"
            }
        }

        val vin = runCmd("22F190", 600L).let { ObdParsers.parseAsciiDid(it, "62F190") }
        val partNo = runCmd("22F187", 600L).let { ObdParsers.parseAsciiDid(it, "62F187") }
        val swVer = runCmd("22F194", 600L).let { ObdParsers.parseAsciiDid(it, "62F194") }

        if (vin != null || partNo != null || swVer != null) {
            anyPositiveReply = true
        }

        if (!anyPositiveReply) {
            return ModuleScanResult(
                module = mod,
                responded = false,
                statusText = "Brak odpowiedzi",
                summaryText = "Brak ramki ${mod.rxHeader} (uśpiony lub inny ID)",
                rawDump = rawLog.toString().trim()
            )
        }

        val dtcList = dtcCodes.toList()
        val statusText = if (dtcList.isNotEmpty()) {
            "DTC: ${dtcList.joinToString(", ")}"
        } else {
            "OK · Brak DTC"
        }

        val idParts = buildList {
            if (partNo != null) add("PN: $partNo")
            if (swVer != null) add("SW: $swVer")
            if (vin != null) add("VIN: $vin")
            if (isEmpty() && supportedPidsSummary != null) add(supportedPidsSummary)
            if (isEmpty()) add("Odpowiedź ${mod.rxHeader}")
        }

        return ModuleScanResult(
            module = mod,
            responded = true,
            statusText = statusText,
            summaryText = idParts.joinToString(" · "),
            dtcCodes = dtcList,
            partNumber = partNo,
            softwareVersion = swVer,
            vin = vin,
            rawDump = rawLog.toString().trim()
        )
    }

    private fun styleModuleCard(
        card: LinearLayout,
        titleTv: TextView,
        statusTv: TextView,
        subTv: TextView,
        result: ModuleScanResult?,
        dark: Boolean
    ) {
        val hasDtc = result?.dtcCodes?.isNotEmpty() == true
        val responded = result?.responded == true

        val bgColor = when {
            hasDtc -> Color.parseColor(if (dark) "#2A1519" else "#FEF2F2")
            responded -> Color.parseColor(if (dark) "#12241D" else "#F0FDF4")
            else -> Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        }
        val strokeColor = when {
            hasDtc -> Color.parseColor(if (dark) "#EF4444" else "#DC2626")
            responded -> Color.parseColor(if (dark) "#22C55E" else "#16A34A")
            else -> Color.parseColor(if (dark) "#263248" else "#E5E7EB")
        }
        val statusColor = when {
            hasDtc -> Color.parseColor(if (dark) "#F87171" else "#DC2626")
            responded -> Color.parseColor(if (dark) "#4ADE80" else "#15803D")
            else -> Color.parseColor(if (dark) "#9CA3AF" else "#6B7280")
        }

        DiagUiHelpers.styleRoundedCard(card, fillColor = bgColor, strokeColor = strokeColor, radiusDp = 12f)
        titleTv.setTextColor(Color.parseColor(if (dark) "#F9FAFB" else "#111827"))
        statusTv.setTextColor(statusColor)
        subTv.setTextColor(Color.parseColor(if (dark) "#9CA3AF" else "#6B7280"))
    }

    private fun showModuleDetailsDialog(mod: VehicleModuleSpec) {
        val res = moduleResults[mod.id]
        val dark = isDarkTheme()
        val density = context.resources.displayMetrics.density
        val pad = (18 * density).toInt()

        val dialogBg = Color.parseColor(if (dark) "#131A2A" else "#FFFFFF")
        val dialogStroke = Color.parseColor(if (dark) "#334155" else "#CBD5E1")
        val boxBg = Color.parseColor(if (dark) "#0B0F17" else "#F8FAFC")
        val boxStroke = Color.parseColor(if (dark) "#1E293B" else "#E2E8F0")
        val textPrimary = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val textSecondary = Color.parseColor(if (dark) "#9CA3AF" else "#475569")

        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        DiagUiHelpers.styleRoundedCard(root, fillColor = dialogBg, strokeColor = dialogStroke, radiusDp = 20f)

        val titleTv = TextView(context).apply {
            text = "${mod.name} (${mod.txHeader} → ${mod.rxHeader})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        root.addView(titleTv)

        val infoText = if (res == null) {
            "Moduł nie był jeszcze skanowany.\nPodłącz ELM327/BT i kliknij „Skanuj moduły”."
        } else {
            buildString {
                appendLine("Status: ${res.statusText}")
                if (res.dtcCodes.isNotEmpty()) appendLine("Kody DTC: ${res.dtcCodes.joinToString(", ")}")
                if (res.partNumber != null) appendLine("Numer części (F187): ${res.partNumber}")
                if (res.softwareVersion != null) appendLine("Wersja SW (F194): ${res.softwareVersion}")
                if (res.vin != null) appendLine("VIN (F190): ${res.vin}")
                if (res.rawDump.isNotBlank()) {
                    appendLine()
                    append("Odpowiedzi ELM327:\n${res.rawDump}")
                }
            }.trim()
        }

        val bodyTv = TextView(context).apply {
            text = infoText
            textSize = 12.5f
            setTextColor(textSecondary)
            setPadding(
                (12 * density).toInt(),
                (10 * density).toInt(),
                (12 * density).toInt(),
                (10 * density).toInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (12 * density).toInt()
            }
        }
        DiagUiHelpers.styleRoundedCard(bodyTv, fillColor = boxBg, strokeColor = boxStroke, radiusDp = 12f)
        root.addView(bodyTv)

        var dialogRef: AlertDialog? = null

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val copyBtn = Button(context).apply {
            text = "📋 Kopiuj"
            setAllCaps(false)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            backgroundTintList = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (6 * density).toInt()
            }
            setOnClickListener {
                val clip = ClipData.newPlainText("Moduł ${mod.name}", infoText)
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(clip)
                Toast.makeText(context, "Skopiowano dane modułu", Toast.LENGTH_SHORT).show()
            }
        }
        DiagUiHelpers.styleRoundedCard(
            copyBtn,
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
            strokeColor = boxStroke,
            radiusDp = 12f
        )

        btnRow.addView(copyBtn)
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
}
