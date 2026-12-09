package com.insignia.diag

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class DiagModulesScanner(
    private val activity: Activity,
    private val isConnected: () -> Boolean,
    private val sendRawCommand: (String, Long) -> String,
    private val isDarkTheme: () -> Boolean,
    private val onLog: (String) -> Unit
) {
    private val context: Context get() = activity

    private val moduleResults = linkedMapOf<String, ModuleScanResult>()
    private val moduleCardViews = linkedMapOf<String, LinearLayout>()
    private val moduleTitleViews = linkedMapOf<String, TextView>()
    private val moduleStatusViews = linkedMapOf<String, TextView>()
    private val moduleSubViews = linkedMapOf<String, TextView>()

    var isScanningModules: Boolean = false
        private set

    private val layoutModulesGrid: LinearLayout?
        get() = activity.findViewById(R.id.layoutModulesGrid)

    private val btnScanModules: Button?
        get() = activity.findViewById(R.id.btnScanModules)

    private val tvModulesSummary: TextView?
        get() = activity.findViewById(R.id.tvModulesSummary)

    fun buildModuleCards() {
        val grid = layoutModulesGrid ?: return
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

                val spec = VEHICLE_MODULES[idx]
                val existing = moduleResults[spec.id]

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
                    setOnClickListener { showModuleDetailsDialog(spec) }
                }

                val titleTv = TextView(context).apply {
                    text = "${spec.name} (${spec.txHeader})"
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                }

                val statusTv = TextView(context).apply {
                    text = formatStatusText(existing)
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * density).toInt() }
                }

                val subTv = TextView(context).apply {
                    text = existing?.detailNote ?: "Komenda: ${spec.probeCmd} · ${spec.txHeader}→${spec.rxHeader}"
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

                moduleCardViews[spec.id] = card
                moduleTitleViews[spec.id] = titleTv
                moduleStatusViews[spec.id] = statusTv
                moduleSubViews[spec.id] = subTv

                styleModuleCard(card, titleTv, statusTv, subTv, existing, dark)
            }

            grid.addView(row)
        }
    }

    fun refreshModuleCardsTheme() {
        val dark = isDarkTheme()
        for (spec in VEHICLE_MODULES) {
            val card = moduleCardViews[spec.id] ?: continue
            val titleTv = moduleTitleViews[spec.id] ?: continue
            val statusTv = moduleStatusViews[spec.id] ?: continue
            val subTv = moduleSubViews[spec.id] ?: continue
            styleModuleCard(card, titleTv, statusTv, subTv, moduleResults[spec.id], dark)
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
            btnScanModules?.isEnabled = false
            tvModulesSummary?.text = "Skanowanie 0/${VEHICLE_MODULES.size} modułów..."
        }

        var respondedCount = 0
        var dtcModulesCount = 0

        try {
            for ((index, spec) in VEHICLE_MODULES.withIndex()) {
                if (!isConnected()) break

                withContext(Dispatchers.Main) {
                    tvModulesSummary?.text = "Skanowanie ${index + 1}/${VEHICLE_MODULES.size}: ${spec.name}..."
                }

                val res = withContext(Dispatchers.IO) { querySingleModule(spec) }
                moduleResults[spec.id] = res
                if (res.connected) {
                    respondedCount++
                    if (res.dtcCodes.isNotEmpty()) dtcModulesCount++
                }

                withContext(Dispatchers.Main) {
                    val card = moduleCardViews[spec.id]
                    val titleTv = moduleTitleViews[spec.id]
                    val statusTv = moduleStatusViews[spec.id]
                    val subTv = moduleSubViews[spec.id]
                    if (card != null && titleTv != null && statusTv != null && subTv != null) {
                        statusTv.text = formatStatusText(res)
                        subTv.text = res.detailNote
                        styleModuleCard(card, titleTv, statusTv, subTv, res, isDarkTheme())
                    }
                    tvModulesSummary?.text =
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
                btnScanModules?.isEnabled = isConnected()
                if (respondedCount == 0 && !isConnected()) {
                    tvModulesSummary?.text = "Skan przerwany — brak połączenia"
                } else {
                    tvModulesSummary?.text =
                        "Gotowe: aktywne $respondedCount/${VEHICLE_MODULES.size} · Moduły z DTC: $dtcModulesCount"
                }
            }
            onLog("Zakończono skan modułów: aktywne $respondedCount/${VEHICLE_MODULES.size}, z DTC: $dtcModulesCount.")
        }
    }

    private fun formatStatusText(result: ModuleScanResult?): String {
        if (result == null) return "Nie skanowano"
        if (!result.connected) return "Brak odpowiedzi"
        return if (result.dtcCodes.isNotEmpty()) {
            "DTC: ${result.dtcCodes.joinToString(", ")}"
        } else {
            val rtt = result.rttMs?.let { " · ${it}ms" } ?: ""
            "OK · Brak DTC$rtt"
        }
    }

    private fun querySingleModule(spec: VehicleModuleSpec): ModuleScanResult {
        val rawLog = StringBuilder()
        val startMs = SystemClock.elapsedRealtime()

        fun runCmd(cmd: String, waitMs: Long = 550L): String {
            val resp = sendRawCommand(cmd, waitMs)
            rawLog.append("> $cmd\n$resp\n\n")
            return resp
        }

        val shResp = runCmd("AT SH ${spec.txHeader}", 450L)
        val craResp = runCmd("AT CRA ${spec.rxHeader}", 450L)
        if (shResp.contains("ERROR", ignoreCase = true) || craResp.contains("ERROR", ignoreCase = true)) {
            return ModuleScanResult(
                spec = spec,
                connected = false,
                rttMs = null,
                dtcCodes = emptyList(),
                detailNote = "ELM odrzucił ${spec.txHeader}→${spec.rxHeader}\n\n${rawLog.toString().trim()}"
            )
        }

        val dtcCodes = linkedSetOf<String>()
        var anyPositiveReply = false

        val probeResp = runCmd(spec.probeCmd, 600L)
        if (hasPositiveObdHex(probeResp)) {
            anyPositiveReply = true
        }

        val mode03Resp = runCmd("03", 650L)
        if (hasPositiveObdHex(mode03Resp, "43")) {
            anyPositiveReply = true
            dtcCodes.addAll(extractObdDtcCodes(mode03Resp))
        }

        val mode07Resp = runCmd("07", 650L)
        if (hasPositiveObdHex(mode07Resp, "47")) {
            anyPositiveReply = true
            dtcCodes.addAll(extractObdDtcCodes(mode07Resp))
        }

        val mode0aResp = runCmd("0A", 650L)
        if (hasPositiveObdHex(mode0aResp, "4A")) {
            anyPositiveReply = true
            dtcCodes.addAll(extractObdDtcCodes(mode0aResp))
        }

        val rtt = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

        if (!anyPositiveReply) {
            return ModuleScanResult(
                spec = spec,
                connected = false,
                rttMs = rtt,
                dtcCodes = emptyList(),
                detailNote = "Brak ramki ${spec.rxHeader} (uśpiony lub inny ID)\n\n${rawLog.toString().trim()}"
            )
        }

        val dtcList = dtcCodes.toList()
        val note = buildString {
            append("Odpowiedź ${spec.rxHeader} (${rtt} ms) · Sonda ${spec.probeCmd}")
            if (dtcList.isNotEmpty()) {
                append(" · DTC: ${dtcList.joinToString(", ")}")
            }
            append("\n\n${rawLog.toString().trim()}")
        }

        return ModuleScanResult(
            spec = spec,
            connected = true,
            rttMs = rtt,
            dtcCodes = dtcList,
            detailNote = note
        )
    }

    private fun hasPositiveObdHex(response: String, expectedPrefix: String? = null): Boolean {
        val cleaned = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        if (cleaned.isEmpty()) return false
        if (response.contains("NO DATA", ignoreCase = true) ||
            response.contains("ERROR", ignoreCase = true) ||
            response.contains("UNABLE TO CONNECT", ignoreCase = true) ||
            response.contains("BUS INIT", ignoreCase = true)
        ) {
            return false
        }
        if (expectedPrefix != null) {
            return cleaned.contains(expectedPrefix.uppercase())
        }
        return Regex("(41|43|47|4A|61|62|7F)").containsMatchIn(cleaned) && !cleaned.startsWith("7F")
    }

    private fun extractObdDtcCodes(response: String): List<String> {
        val hex = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        if (hex.length < 6) return emptyList()
        val payload = if (hex.startsWith("43") || hex.startsWith("47") || hex.startsWith("4A")) {
            hex.drop(2)
        } else {
            hex
        }
        val codes = mutableListOf<String>()
        var i = 0
        while (i + 3 < payload.length) {
            val pair = payload.substring(i, i + 4)
            if (pair != "0000") {
                val firstNibble = pair[0].digitToIntOrNull(16) ?: 0
                val prefixChar = when ((firstNibble shr 2) and 0x03) {
                    0 -> 'P'
                    1 -> 'C'
                    2 -> 'B'
                    else -> 'U'
                }
                val secondDigit = firstNibble and 0x03
                val rest = pair.substring(1)
                codes.add("$prefixChar$secondDigit$rest")
            }
            i += 4
        }
        return codes.distinct()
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
        val responded = result?.connected == true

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

    private fun showModuleDetailsDialog(spec: VehicleModuleSpec) {
        val res = moduleResults[spec.id]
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
            text = "${spec.name} (${spec.txHeader} → ${spec.rxHeader})"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        root.addView(titleTv)

        val infoText = if (res == null) {
            "Moduł nie był jeszcze skanowany.\nPodłącz ELM327/BT i kliknij „Skanuj moduły”."
        } else {
            buildString {
                appendLine("Status: ${formatStatusText(res)}")
                res.rttMs?.let { appendLine("Czas odpowiedzi: ${it} ms") }
                if (res.dtcCodes.isNotEmpty()) appendLine("Kody DTC: ${res.dtcCodes.joinToString(", ")}")
                if (res.detailNote.isNotBlank()) {
                    appendLine()
                    append(res.detailNote)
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
                val clip = ClipData.newPlainText("Moduł ${spec.name}", infoText)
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
