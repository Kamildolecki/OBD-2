package com.insignia.diag

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UniversalDidHit(
    val did: String,
    val label: String,
    val command: String,
    val rawResponse: String
)

enum class ScanProfile(val title: String, val shortLabel: String) {
    ALL("Pełny skan (DPF + EGT + Silnik A20DTH)", "Wszystko"),
    DPF_EGT("DPF & EGT (sadza, wypalanie, spalin)", "DPF + EGT"),
    ENGINE("Silnik & Czujniki (MAP, Rail, EGR, Temp)", "Silnik")
}

private class UniversalA20DthScanner(
    private val sendRawCommand: (cmd: String, waitMs: Long) -> String
) {
    private data class DidSpec(val did: String, val label: String, val group: ScanProfile)

    private val specs: List<DidSpec> = listOf(
        DidSpec("223275", "DPF sadza (%)", ScanProfile.DPF_EGT),
        DidSpec("223276", "DPF km od wymiany", ScanProfile.DPF_EGT),
        DidSpec("223277", "DPF km od wypalania", ScanProfile.DPF_EGT),
        DidSpec("22303B", "EGT temperatura spalin", ScanProfile.DPF_EGT),
        DidSpec("223047", "Przerwane wypalania DPF", ScanProfile.DPF_EGT),
        DidSpec("017A", "DPF ciśnienie różnicowe", ScanProfile.DPF_EGT),
        DidSpec("017C", "EGT / temp. katalizatora/DPF", ScanProfile.DPF_EGT),
        DidSpec("223201", "DPF / układ wydechowy 3201", ScanProfile.DPF_EGT),
        DidSpec("223202", "DPF / układ wydechowy 3202", ScanProfile.DPF_EGT),
        DidSpec("223203", "DPF / układ wydechowy 3203", ScanProfile.DPF_EGT),
        DidSpec("223204", "DPF / układ wydechowy 3204", ScanProfile.DPF_EGT),
        DidSpec("223205", "DPF / układ wydechowy 3205", ScanProfile.DPF_EGT),
        DidSpec("223210", "DPF regeneracja / stan 3210", ScanProfile.DPF_EGT),
        DidSpec("223220", "DPF / sadza 3220", ScanProfile.DPF_EGT),

        DidSpec("010C", "Obroty silnika RPM", ScanProfile.ENGINE),
        DidSpec("010D", "Prędkość pojazdu km/h", ScanProfile.ENGINE),
        DidSpec("010B", "Doładowanie / MAP kPa", ScanProfile.ENGINE),
        DidSpec("0133", "Ciśnienie barometryczne kPa", ScanProfile.ENGINE),
        DidSpec("0110", "Przepływomierz MAF g/s", ScanProfile.ENGINE),
        DidSpec("0105", "Temp. płynu chłodzącego", ScanProfile.ENGINE),
        DidSpec("015C", "Temp. oleju silnikowego", ScanProfile.ENGINE),
        DidSpec("010F", "Temp. powietrza dolotowego IAT", ScanProfile.ENGINE),
        DidSpec("0123", "Ciśnienie na listwie Rail", ScanProfile.ENGINE),
        DidSpec("012C", "Wysterowanie EGR %", ScanProfile.ENGINE),
        DidSpec("012F", "Poziom paliwa w zbiorniku %", ScanProfile.ENGINE),
        DidSpec("AT RV", "Napięcie akumulatora / ładowania", ScanProfile.ENGINE),
        DidSpec("221121", "Parametr A20DTH 1121", ScanProfile.ENGINE),
        DidSpec("221130", "Parametr A20DTH 1130", ScanProfile.ENGINE),
        DidSpec("221152", "Parametr A20DTH 1152", ScanProfile.ENGINE),
        DidSpec("221154", "Parametr A20DTH 1154", ScanProfile.ENGINE),
        DidSpec("221155", "Parametr A20DTH 1155", ScanProfile.ENGINE),
        DidSpec("221110", "Czujnik / stan 1110", ScanProfile.ENGINE),
        DidSpec("221111", "Czujnik / stan 1111", ScanProfile.ENGINE),
        DidSpec("221112", "Czujnik / stan 1112", ScanProfile.ENGINE),
        DidSpec("221113", "Czujnik / stan 1113", ScanProfile.ENGINE),
        DidSpec("221120", "Czujnik / stan 1120", ScanProfile.ENGINE),
        DidSpec("22114E", "Czujnik / stan 114E", ScanProfile.ENGINE),
        DidSpec("22114F", "Czujnik / stan 114F", ScanProfile.ENGINE),
        DidSpec("221150", "Czujnik / stan 1150", ScanProfile.ENGINE),
        DidSpec("221151", "Czujnik / stan 1151", ScanProfile.ENGINE),
        DidSpec("221153", "Czujnik / stan 1153", ScanProfile.ENGINE),
        DidSpec("221180", "Czujnik / stan 1180", ScanProfile.ENGINE),
        DidSpec("221181", "Czujnik / stan 1181", ScanProfile.ENGINE),
        DidSpec("221200", "Czujnik / stan 1200", ScanProfile.ENGINE),
        DidSpec("221801", "Czujnik / stan 1801", ScanProfile.ENGINE)
    )

    fun commandsFor(profile: ScanProfile): List<Pair<String, String>> {
        val list = when (profile) {
            ScanProfile.ALL -> specs
            ScanProfile.DPF_EGT -> specs.filter { it.group == ScanProfile.DPF_EGT }
            ScanProfile.ENGINE -> specs.filter { it.group == ScanProfile.ENGINE }
        }
        return list.map { it.did to it.label }
    }

    suspend fun scan(
        profile: ScanProfile,
        stepDelayMs: Long = 55L,
        onProgress: suspend (current: Int, total: Int, hit: UniversalDidHit?) -> Unit
    ): List<UniversalDidHit> {
        val queue = commandsFor(profile)
        val total = queue.size
        val results = mutableListOf<UniversalDidHit>()

        for ((index, item) in queue.withIndex()) {
            val (cmd, label) = item
            val resp = sendRawCommand(cmd, 280L)
            val compact = resp.replace("\n", " ").replace("\r", " ").trim()
            val cleanHex = compact.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")

            val hasValidResponse = compact.isNotBlank() &&
                !compact.equals("NO DATA", ignoreCase = true) &&
                !compact.startsWith("NO_CONN", ignoreCase = true) &&
                !compact.startsWith("IO_ERROR", ignoreCase = true) &&
                !compact.contains("ERROR", ignoreCase = true) &&
                !compact.contains("UNABLE", ignoreCase = true) &&
                !cleanHex.startsWith("7F") &&
                (cleanHex.length >= 4 || Regex("\\d+[.,]\\d+").containsMatchIn(compact))

            var hit: UniversalDidHit? = null
            if (hasValidResponse) {
                hit = UniversalDidHit(
                    did = cmd,
                    label = label,
                    command = cmd,
                    rawResponse = compact
                )
                results.add(hit)
            }

            onProgress(index + 1, total, hit)
            if (index + 1 < total) {
                delay(stepDelayMs)
            }
        }
        return results
    }
}

object DpfDiscoveryDialog {

    private fun stylePillButton(
        button: Button,
        fillHex: String,
        strokeHex: String,
        textColor: Int,
        density: Float,
        textSp: Float = 10.5f
    ) {
        button.backgroundTintList = null
        button.isAllCaps = true
        button.maxLines = 2
        button.ellipsize = TextUtils.TruncateAt.END
        button.gravity = Gravity.CENTER
        button.setTextColor(textColor)
        button.textSize = textSp
        button.setTypeface(button.typeface, Typeface.BOLD)
        button.minHeight = (40f * density).toInt()
        val pxH = (6f * density).toInt()
        val pxV = (6f * density).toInt()
        button.setPadding(pxH, pxV, pxH, pxV)
        button.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * density
            setColor(Color.parseColor(fillHex))
            setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    private fun styleBox(
        view: View,
        fillHex: String,
        strokeHex: String,
        density: Float,
        radiusDp: Float = 14f
    ) {
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    private fun applySolidBackgroundToAncestors(view: View?, solidColor: Int) {
        var current: View? = view
        while (current != null) {
            current.setBackgroundColor(solidColor)
            current = current.parent as? View
        }
    }

    private fun csvEscape(value: String): String {
        val sanitized = value.replace("\r", " ").replace("\n", " ")
        val escaped = sanitized.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun extractHexBytes(raw: String): String {
        val tokens = Regex("\\b[0-9A-Fa-f]{2}\\b").findAll(raw).map { it.value.uppercase(Locale.US) }.toList()
        return tokens.joinToString(" ")
    }

    private fun extractDataPayloadBytes(command: String, raw: String): List<Int> {
        val tokens = Regex("\\b[0-9A-Fa-f]{2}\\b").findAll(raw).mapNotNull { it.value.toIntOrNull(16) }.toList()
        if (tokens.isEmpty()) return emptyList()

        val cmdClean = command.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (cmdClean.startsWith("22") && cmdClean.length >= 6) {
            val didH = cmdClean.substring(2, 4).toIntOrNull(16)
            val didL = cmdClean.substring(4, 6).toIntOrNull(16)
            for (i in 0 until tokens.size - 2) {
                if (tokens[i] == 0x62 && tokens[i + 1] == didH && tokens[i + 2] == didL) {
                    return tokens.subList(i + 3, tokens.size)
                }
            }
        }
        if (cmdClean.startsWith("01") && cmdClean.length >= 4) {
            val pid = cmdClean.substring(2, 4).toIntOrNull(16)
            for (i in 0 until tokens.size - 1) {
                if (tokens[i] == 0x41 && tokens[i + 1] == pid) {
                    return tokens.subList(i + 2, tokens.size)
                }
            }
        }
        return tokens
    }

    private fun extractDataU16(command: String, raw: String): String {
        val payload = extractDataPayloadBytes(command, raw)
        if (command.uppercase(Locale.US) == "017A" && payload.size >= 3) {
            val hi = payload[1].toByte().toInt()
            val lo = payload[2] and 0xFF
            return ((hi shl 8) or lo).toString()
        }
        if (payload.size >= 2) {
            return (((payload[0] and 0xFF) shl 8) or (payload[1] and 0xFF)).toString()
        }
        if (payload.size == 1) {
            return (payload[0] and 0xFF).toString()
        }
        return ""
    }

    fun decodeDidHumanSummary(command: String, raw: String): String {
        val cmd = command.trim().uppercase(Locale.US)
        val payload = extractDataPayloadBytes(cmd, raw)
        return when (cmd) {
            "223275" -> payload.lastOrNull()?.let { "sadza=${it.coerceIn(0, 100)}%" } ?: ""
            "223276" -> if (payload.size >= 3) {
                val u24 = ((payload[0] and 0xFF) shl 16) or ((payload[1] and 0xFF) shl 8) or (payload[2] and 0xFF)
                "od wymiany=${u24} km"
            } else ""
            "223277" -> if (payload.size >= 3) {
                val u24 = ((payload[0] and 0xFF) shl 16) or ((payload[1] and 0xFF) shl 8) or (payload[2] and 0xFF)
                "od wypalania=${u24} km"
            } else ""
            "22303B" -> if (payload.size >= 2) {
                val u16 = ((payload[0] and 0xFF) shl 8) or (payload[1] and 0xFF)
                val tempC = when {
                    u16 > 1500 -> u16 * 0.1 - 40.0
                    u16 > 950 -> u16 * 0.1
                    else -> u16.toDouble()
                }
                "EGT=${"%.1f".format(Locale.US, tempC)} °C"
            } else ""
            "223047" -> if (payload.size >= 2) {
                val cnt = ((payload[0] and 0xFF) shl 8) or (payload[1] and 0xFF)
                "przerwane=$cnt"
            } else ""
            "017A" -> if (payload.size >= 3) {
                val hi = payload[1].toByte().toInt()
                val lo = payload[2] and 0xFF
                val diffSigned = (hi shl 8) or lo
                "różnica=${diffSigned} (${"%.1f".format(Locale.US, diffSigned * 0.1)} kPa)"
            } else ""
            else -> ""
        }
    }

    fun show(
        context: Context,
        scope: CoroutineScope,
        isConnected: () -> Boolean,
        isDarkTheme: () -> Boolean,
        sendRawCommand: (cmd: String, waitMs: Long) -> String,
        onLog: (String) -> Unit
    ) {
        val dark = isDarkTheme()
        val bgHex = if (dark) "#0B0F17" else "#F3F4F6"
        val cardHex = if (dark) "#131A2A" else "#FFFFFF"
        val strokeHex = if (dark) "#475569" else "#94A3B8"
        val textColor = Color.parseColor(if (dark) "#F9FAFB" else "#111827")
        val subColor = Color.parseColor(if (dark) "#CBD5E1" else "#475569")
        val accentHex = "#2563EB"
        val accentStrokeHex = if (dark) "#60A5FA" else "#1D4ED8"
        val secondaryFillHex = if (dark) "#1E293B" else "#FFFFFF"
        val secondaryStrokeHex = if (dark) "#64748B" else "#94A3B8"

        val density = context.resources.displayMetrics.density
        val pad = (14f * density).toInt()
        val solidBgColor = Color.parseColor(bgHex)

        val scanner = UniversalA20DthScanner(sendRawCommand)
        var selectedProfile = ScanProfile.ALL
        var queueItems = scanner.commandsFor(selectedProfile)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(solidBgColor)
            setPadding(pad, pad, pad, (6f * density).toInt())
        }

        val tvDialogTitle = TextView(context).apply {
            text = "Skaner DID — DPF / EGT / Silnik A20DTH"
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 15.5f
            setPadding(0, 0, 0, (10f * density).toInt())
        }
        root.addView(tvDialogTitle)

        val profileRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            setPadding(0, 0, 0, (8f * density).toInt())
        }

        val btnProfAll = Button(context).apply { text = "Wszystko" }
        val btnProfDpf = Button(context).apply { text = "DPF + EGT" }
        val btnProfEng = Button(context).apply { text = "Silnik" }

        profileRow.addView(btnProfAll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        profileRow.addView(
            btnProfDpf,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5f * density).toInt()
            }
        )
        profileRow.addView(
            btnProfEng,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5f * density).toInt()
            }
        )
        root.addView(profileRow)

        val headerBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (10f * density).toInt(), (12f * density).toInt(), (10f * density).toInt())
            styleBox(this, cardHex, strokeHex, density, 14f)
        }

        val tvStatus = TextView(context).apply {
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 13f
        }
        headerBox.addView(tvStatus)

        val tvProgress = TextView(context).apply {
            setTextColor(subColor)
            textSize = 12f
            setPadding(0, (6f * density).toInt(), 0, (6f * density).toInt())
        }
        headerBox.addView(tvProgress)

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = queueItems.size.coerceAtLeast(1)
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor(if (dark) "#38BDF8" else "#2563EB"))
        }
        headerBox.addView(progressBar)
        root.addView(headerBox)

        val btnRowTop = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            setPadding(0, (10f * density).toInt(), 0, (6f * density).toInt())
        }

        val btnStartStop = Button(context).apply {
            text = "▶ Start skan"
            stylePillButton(this, accentHex, accentStrokeHex, Color.WHITE, density)
        }

        val btnSaveTxt = Button(context).apply {
            text = "💾 TXT"
            stylePillButton(this, secondaryFillHex, secondaryStrokeHex, textColor, density)
        }

        val btnExportCsv = Button(context).apply {
            text = "📊 CSV"
            stylePillButton(this, secondaryFillHex, secondaryStrokeHex, textColor, density)
        }

        btnRowTop.addView(btnStartStop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRowTop.addView(
            btnSaveTxt,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6f * density).toInt()
            }
        )
        btnRowTop.addView(
            btnExportCsv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (6f * density).toInt()
            }
        )
        root.addView(btnRowTop)

        val btnRowBottom = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (10f * density).toInt())
        }

        val btnShareFile = Button(context).apply {
            text = "📤 Udostępnij ostatni raport"
            stylePillButton(this, secondaryFillHex, secondaryStrokeHex, textColor, density)
        }
        btnRowBottom.addView(
            btnShareFile,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(btnRowBottom)

        val hitsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (10f * density).toInt(), (12f * density).toInt(), (10f * density).toInt())
            styleBox(this, cardHex, strokeHex, density, 14f)
        }

        val tvHits = TextView(context).apply {
            setTextColor(textColor)
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
        }
        hitsBox.addView(tvHits)

        val scroll = ScrollView(context).apply {
            setBackgroundColor(solidBgColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (230f * density).toInt()
            )
            addView(hitsBox)
        }
        root.addView(scroll)

        val hits = mutableListOf<UniversalDidHit>()
        var lastSavedTxtFile: File? = null
        var lastSavedCsvFile: File? = null
        var lastSharePayloadText: String? = null
        var scanJob: Job? = null

        fun formatHitLine(hit: UniversalDidHit): String {
            val decoded = decodeDidHumanSummary(hit.command, hit.rawResponse)
            val suffix = if (decoded.isNotBlank()) " [$decoded]" else ""
            return "${hit.command} [${hit.label}] -> ${hit.rawResponse}$suffix"
        }

        fun refreshProfileButtons() {
            val map = listOf(
                btnProfAll to ScanProfile.ALL,
                btnProfDpf to ScanProfile.DPF_EGT,
                btnProfEng to ScanProfile.ENGINE
            )
            map.forEach { (btn, prof) ->
                val active = prof == selectedProfile
                stylePillButton(
                    button = btn,
                    fillHex = if (active) accentHex else secondaryFillHex,
                    strokeHex = if (active) accentStrokeHex else secondaryStrokeHex,
                    textColor = if (active) Color.WHITE else textColor,
                    density = density,
                    textSp = 10.5f
                )
            }
        }

        fun renderPreviewText() {
            val previewLines = queueItems.joinToString("\n") { (cmd, label) ->
                "• $cmd  —  $label"
            }
            tvHits.text = "Podgląd listy (${selectedProfile.shortLabel}, ${queueItems.size} komend):\n" +
                "$previewLines\n\n" +
                "Po podłączeniu ELM327 kliknij „▶ START SKAN”, aby zebrać odpowiedzi z ECU."
        }

        fun syncHeaderPreview() {
            queueItems = scanner.commandsFor(selectedProfile)
            progressBar.max = queueItems.size.coerceAtLeast(1)
            progressBar.progress = 0
            tvProgress.text = "Postęp: 0 / ${queueItems.size} komend · Trafienia: ${hits.size}"
            tvStatus.text = if (isConnected()) {
                "Profil: ${selectedProfile.title}"
            } else {
                "Podgląd bez ELM327 · ${selectedProfile.shortLabel} (${queueItems.size} komend)"
            }
            refreshProfileButtons()
            if (hits.isEmpty()) {
                renderPreviewText()
            }
        }

        fun buildReportText(): String {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            return buildString {
                appendLine("INSIGNIA A20DTH — PEŁNY SKAN DID / PID")
                appendLine("Data: $ts")
                appendLine("Profil: ${selectedProfile.title}")
                appendLine("Trafienia: ${hits.size} / ${queueItems.size}")
                appendLine("Folder: Documents/InsigniaDiag/${DiagPublicStorageHelper.DPF_SCANNER_FOLDER_NAME}")
                appendLine("--------------------------------------------------")
                if (hits.isEmpty()) {
                    appendLine("Lista zaplanowanych komend (${queueItems.size}):")
                    queueItems.forEach { (cmd, label) ->
                        appendLine("  $cmd -> $label")
                    }
                } else {
                    hits.forEach { hit ->
                        appendLine(formatHitLine(hit))
                    }
                }
            }
        }

        fun buildCsvText(): String {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            return buildString {
                appendLine("timestamp,profile,command,label,raw_response,hex_bytes,u16,decoded")
                if (hits.isEmpty()) {
                    queueItems.forEach { (cmd, label) ->
                        appendLine(
                            listOf(
                                csvEscape(ts),
                                csvEscape(selectedProfile.shortLabel),
                                csvEscape(cmd),
                                csvEscape(label),
                                csvEscape("PREVIEW_NO_HIT"),
                                csvEscape(""),
                                csvEscape(""),
                                csvEscape("")
                            ).joinToString(",")
                        )
                    }
                } else {
                    hits.forEach { hit ->
                        val hexBytes = extractHexBytes(hit.rawResponse)
                        val u16 = extractDataU16(hit.command, hit.rawResponse)
                        val decoded = decodeDidHumanSummary(hit.command, hit.rawResponse)
                        appendLine(
                            listOf(
                                csvEscape(ts),
                                csvEscape(selectedProfile.shortLabel),
                                csvEscape(hit.command),
                                csvEscape(hit.label),
                                csvEscape(hit.rawResponse),
                                csvEscape(hexBytes),
                                csvEscape(u16),
                                csvEscape(decoded)
                            ).joinToString(",")
                        )
                    }
                }
            }
        }

        fun saveTxtToFile(): File {
            val dir = DiagPublicStorageHelper.getDpfScannerFolder(context)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "a20dth_scan_${selectedProfile.name.lowercase(Locale.US)}_$stamp.txt")
            val content = buildReportText()
            outFile.writeText(content, Charsets.UTF_8)
            DiagPublicStorageHelper.notifyFileCreated(context, outFile)
            lastSavedTxtFile = outFile
            lastSharePayloadText = content
            return outFile
        }

        fun saveCsvToFile(): File {
            val dir = DiagPublicStorageHelper.getDpfScannerFolder(context)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "a20dth_scan_${selectedProfile.name.lowercase(Locale.US)}_$stamp.csv")
            val content = buildCsvText()
            outFile.writeText(content, Charsets.UTF_8)
            DiagPublicStorageHelper.notifyFileCreated(context, outFile)
            lastSavedCsvFile = outFile
            lastSharePayloadText = content
            return outFile
        }

        fun selectProfile(prof: ScanProfile) {
            if (scanJob?.isActive == true) return
            selectedProfile = prof
            hits.clear()
            syncHeaderPreview()
        }

        btnProfAll.setOnClickListener { selectProfile(ScanProfile.ALL) }
        btnProfDpf.setOnClickListener { selectProfile(ScanProfile.DPF_EGT) }
        btnProfEng.setOnClickListener { selectProfile(ScanProfile.ENGINE) }

        btnSaveTxt.setOnClickListener {
            val file = saveTxtToFile()
            tvStatus.text = "Zapisano TXT: ${file.name} (${DiagPublicStorageHelper.DPF_SCANNER_FOLDER_NAME})"
            onLog("Zapisano raport TXT: ${file.absolutePath}")
        }

        btnExportCsv.setOnClickListener {
            val file = saveCsvToFile()
            tvStatus.text = "Wyeksportowano CSV: ${file.name} (${DiagPublicStorageHelper.DPF_SCANNER_FOLDER_NAME})"
            onLog("Wyeksportowano raport CSV: ${file.absolutePath}")
        }

        btnShareFile.setOnClickListener {
            val payload = lastSharePayloadText ?: run {
                val txt = saveTxtToFile()
                txt.readText(Charsets.UTF_8)
            }
            val title = lastSavedCsvFile?.name ?: lastSavedTxtFile?.name ?: "A20DTH_scan"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "A20DTH Scan (${selectedProfile.shortLabel}) — $title")
                putExtra(Intent.EXTRA_TEXT, payload)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(Intent.createChooser(intent, "Udostępnij raport skanowania"))
            }
        }

        btnStartStop.setOnClickListener {
            if (scanJob?.isActive == true) {
                scanJob?.cancel()
                btnStartStop.text = "▶ Start skan"
                tvStatus.text = "Zatrzymano skanowanie (${hits.size} trafień)."
                return@setOnClickListener
            }

            if (!isConnected()) {
                tvStatus.text = "Brak ELM327 — podgląd listy (${selectedProfile.shortLabel})"
                renderPreviewText()
                onLog("Skaner A20DTH: podgląd ${queueItems.size} komend w profilu ${selectedProfile.shortLabel}.")
                return@setOnClickListener
            }

            hits.clear()
            lastSavedTxtFile = null
            lastSavedCsvFile = null
            lastSharePayloadText = null
            btnStartStop.text = "⏹ Stop"
            tvHits.text = "Skanowanie (${selectedProfile.shortLabel}) w toku..."

            scanJob = scope.launch(Dispatchers.IO) {
                val total = queueItems.size
                withContext(Dispatchers.Main) {
                    progressBar.max = total.coerceAtLeast(1)
                    progressBar.progress = 0
                }

                try {
                    val found = scanner.scan(selectedProfile, stepDelayMs = 55L) { current, totalCount, hit ->
                        withContext(Dispatchers.Main) {
                            progressBar.max = totalCount.coerceAtLeast(1)
                            progressBar.progress = current
                            if (hit != null) {
                                hits.add(hit)
                                tvHits.text = hits.joinToString("\n") { formatHitLine(it) }
                            }
                            tvProgress.text = "Postęp: $current / $totalCount komend · Trafienia: ${hits.size}"
                        }
                    }

                    withContext(Dispatchers.Main) {
                        btnStartStop.text = "▶ Start skan"
                        if (found.isNotEmpty()) {
                            val txtFile = saveTxtToFile()
                            val csvFile = saveCsvToFile()
                            tvStatus.text = "Gotowe (${found.size} trafień) · TXT + CSV w „${DiagPublicStorageHelper.DPF_SCANNER_FOLDER_NAME}”"
                            onLog("Skaner A20DTH zakończony: ${found.size} trafień, zapisano ${txtFile.name} oraz ${csvFile.name}.")
                        } else {
                            tvStatus.text = "Zakończono: brak odpowiedzi z ECU (0 trafień)"
                            onLog("Skaner A20DTH zakończony: 0 trafień.")
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        btnStartStop.text = "▶ Start skan"
                    }
                }
            }
        }

        syncHeaderPreview()

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setNegativeButton("Zamknij") { _, _ ->
                scanJob?.cancel()
            }
            .create()

        dialog.setOnShowListener {
            dialog.window?.let { win ->
                win.setBackgroundDrawable(ColorDrawable(solidBgColor))
                win.decorView.setBackgroundColor(solidBgColor)
            }
            applySolidBackgroundToAncestors(root.parent as? View, solidBgColor)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.let { negBtn ->
                stylePillButton(negBtn, secondaryFillHex, secondaryStrokeHex, textColor, density)
                applySolidBackgroundToAncestors(negBtn.parent as? View, solidBgColor)
            }
        }

        dialog.show()
    }
}
