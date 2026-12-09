package com.insignia.diag

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DpfDiscoveryDialog {

    fun show(
        context: Context,
        scope: CoroutineScope,
        isConnected: () -> Boolean,
        isDarkTheme: () -> Boolean,
        sendRawCommand: (cmd: String, waitMs: Long) -> String,
        onLog: (String) -> Unit
    ) {
        val dark = isDarkTheme()
        val bgColor = Color.parseColor(if (dark) "#0F172A" else "#F8FAFC")
        val cardColor = Color.parseColor(if (dark) "#1E293B" else "#FFFFFF")
        val textColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val subColor = Color.parseColor(if (dark) "#CBD5E1" else "#475569")
        val accentColor = Color.parseColor(if (dark) "#38BDF8" else "#2563EB")

        val density = context.resources.displayMetrics.density
        val pad = (14f * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            setPadding(pad, pad, pad, pad)
        }

        val tvStatus = TextView(context).apply {
            text = if (isConnected()) {
                "Gotowy do skanowania DPF/EGT (AT SH 7E0)"
            } else {
                "Brak połączenia ELM327 — połącz BT przed startem"
            }
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 14f
        }
        root.addView(tvStatus)

        val tvProgress = TextView(context).apply {
            text = "Postęp: 0 / 0 paczek · Trafienia: 0"
            setTextColor(subColor)
            textSize = 12f
            setPadding(0, (6f * density).toInt(), 0, (6f * density).toInt())
        }
        root.addView(tvProgress)

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(accentColor)
        }
        root.addView(progressBar)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10f * density).toInt(), 0, (10f * density).toInt())
        }

        val btnStartStop = Button(context).apply {
            text = "▶ Start skan"
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(accentColor)
        }

        val btnSaveTxt = Button(context).apply {
            text = "💾 Zapisz .txt"
            isEnabled = false
            setTextColor(textColor)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (dark) "#334155" else "#E2E8F0")
            )
        }

        val btnShareTxt = Button(context).apply {
            text = "📤 Udostępnij"
            isEnabled = false
            setTextColor(textColor)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (dark) "#334155" else "#E2E8F0")
            )
        }

        btnRow.addView(btnStartStop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(btnSaveTxt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = (6f * density).toInt()
        })
        btnRow.addView(btnShareTxt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = (6f * density).toInt()
        })
        root.addView(btnRow)

        val hitsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardColor)
            setPadding((10f * density).toInt(), (10f * density).toInt(), (10f * density).toInt(), (10f * density).toInt())
        }

        val tvHits = TextView(context).apply {
            text = "Tutaj pojawią się wykryte paczki DID (62... / 7E8...)"
            setTextColor(textColor)
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
        }
        hitsBox.addView(tvHits)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (260f * density).toInt()
            )
            addView(hitsBox)
        }
        root.addView(scroll)

        val hits = mutableListOf<DpfDiscoveryHit>()
        var lastSavedFile: File? = null
        var scanJob: Job? = null

        fun buildReportText(): String {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            return buildString {
                appendLine("INSIGNIA A20DTH — DPF DISCOVERY SCAN")
                appendLine("Data: $ts")
                appendLine("Trafienia: ${hits.size}")
                appendLine("--------------------------------------------------")
                hits.forEach { hit ->
                    appendLine("${hit.command} => ${hit.rawResponse.replace("\n", " | ")}")
                }
            }
        }

        fun saveReportToFile(): File? {
            if (hits.isEmpty()) return null
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "dpf_scan_$stamp.txt")
            outFile.writeText(buildReportText(), Charsets.UTF_8)
            lastSavedFile = outFile
            return outFile
        }

        btnSaveTxt.setOnClickListener {
            val file = saveReportToFile()
            if (file != null) {
                tvStatus.text = "Zapisano: ${file.name}"
                onLog("Zapisano wyniki skanowania DPF: ${file.absolutePath}")
            }
        }

        btnShareTxt.setOnClickListener {
            val file = lastSavedFile ?: saveReportToFile() ?: return@setOnClickListener
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "DPF Scan — Insignia A20DTH")
                putExtra(Intent.EXTRA_TEXT, buildReportText())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(Intent.createChooser(intent, "Udostępnij wyniki skanu DPF"))
            }
        }

        btnStartStop.setOnClickListener {
            if (scanJob?.isActive == true) {
                scanJob?.cancel()
                btnStartStop.text = "▶ Start skan"
                tvStatus.text = "Zatrzymano skanowanie DPF."
                return@setOnClickListener
            }

            if (!isConnected()) {
                tvStatus.text = "Brak połączenia ELM327!"
                onLog("Nie można uruchomić skanera DPF — brak połączenia ELM327.")
                return@setOnClickListener
            }

            hits.clear()
            lastSavedFile = null
            btnSaveTxt.isEnabled = false
            btnShareTxt.isEnabled = false
            btnStartStop.text = "⏹ Stop"
            tvHits.text = "Skanowanie w toku..."

            val scanner = DpfDiscoveryScanner(sendRawCommand)
            scanJob = scope.launch {
                val totalBatches = scanner.buildCandidateBatches().size
                progressBar.max = totalBatches.coerceAtLeast(1)
                progressBar.progress = 0

                val found = scanner.scan(stepDelayMs = 60L) { current, total, hit ->
                    progressBar.max = total.coerceAtLeast(1)
                    progressBar.progress = current
                    if (hit != null) {
                        hits.add(hit)
                        tvHits.text = hits.joinToString("\n") {
                            "${it.command} -> ${it.rawResponse.replace("\n", " ")}"
                        }
                    }
                    tvProgress.text = "Postęp: $current / $total paczek · Trafienia: ${hits.size}"
                }

                btnStartStop.text = "▶ Start skan"
                tvStatus.text = "Zakończono (${found.size} trafień)"
                if (found.isNotEmpty()) {
                    btnSaveTxt.isEnabled = true
                    btnShareTxt.isEnabled = true
                    saveReportToFile()
                }
                onLog("Skaner DPF zakończony: ${found.size} trafień.")
            }
        }

        AlertDialog.Builder(context)
            .setTitle("Skaner DID — DPF / EGT (A20DTH)")
            .setView(root)
            .setNegativeButton("Zamknij") { _, _ ->
                scanJob?.cancel()
            }
            .show()
    }
}
