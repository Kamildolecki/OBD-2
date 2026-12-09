package com.insignia.diag

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DpfDiscoveryDialog {

    private fun stylePillButton(
        button: Button,
        fillHex: String,
        strokeHex: String,
        textColor: Int,
        density: Float
    ) {
        button.backgroundTintList = null
        button.isAllCaps = true
        button.maxLines = 2
        button.ellipsize = TextUtils.TruncateAt.END
        button.gravity = Gravity.CENTER
        button.setTextColor(textColor)
        button.textSize = 11.5f
        button.setTypeface(button.typeface, Typeface.BOLD)
        button.minHeight = (44f * density).toInt()
        val pxH = (8f * density).toInt()
        val pxV = (8f * density).toInt()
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
        val accentHex = if (dark) "#2563EB" else "#2563EB"
        val accentStrokeHex = if (dark) "#60A5FA" else "#1D4ED8"
        val secondaryFillHex = if (dark) "#1E293B" else "#F1F5F9"
        val secondaryStrokeHex = if (dark) "#64748B" else "#94A3B8"

        val density = context.resources.displayMetrics.density
        val pad = (14f * density).toInt()

        val previewScanner = DpfDiscoveryScanner(sendRawCommand)
        val totalCandidateBatches = previewScanner.buildCandidateBatches().size

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(bgHex))
            setPadding(pad, pad, pad, pad)
        }

        val headerBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (10f * density).toInt(), (12f * density).toInt(), (10f * density).toInt())
            styleBox(this, cardHex, strokeHex, density, 14f)
        }

        val tvStatus = TextView(context).apply {
            text = if (isConnected()) {
                "Gotowy do skanowania DPF / EGT (AT SH 7E0)"
            } else {
                "Tryb diagnostyczny (brak ELM327) — można podejrzeć listę lub testować"
            }
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 13.5f
        }
        headerBox.addView(tvStatus)

        val tvProgress = TextView(context).apply {
            text = "Postęp: 0 / $totalCandidateBatches paczek · Trafienia: 0"
            setTextColor(subColor)
            textSize = 12f
            setPadding(0, (6f * density).toInt(), 0, (6f * density).toInt())
        }
        headerBox.addView(tvProgress)

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = totalCandidateBatches.coerceAtLeast(1)
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor(if (dark) "#38BDF8" else "#2563EB"))
        }
        headerBox.addView(progressBar)
        root.addView(headerBox)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
            setPadding(0, (10f * density).toInt(), 0, (10f * density).toInt())
        }

        val btnStartStop = Button(context).apply {
            text = "▶ Start skan"
            stylePillButton(this, accentHex, accentStrokeHex, Color.WHITE, density)
        }

        val btnSaveTxt = Button(context).apply {
            text = "💾 Zapisz"
            isEnabled = false
            stylePillButton(this, secondaryFillHex, secondaryStrokeHex, textColor, density)
        }

        val btnShareTxt = Button(context).apply {
            text = "📤 Wyślij"
            isEnabled = false
            stylePillButton(this, secondaryFillHex, secondaryStrokeHex, textColor, density)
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
            setPadding((12f * density).toInt(), (10f * density).toInt(), (12f * density).toInt(), (10f * density).toInt())
            styleBox(this, cardHex, strokeHex, density, 14f)
        }

        val tvHits = TextView(context).apply {
            text = "Kolejka paczek Mode 22 gotowa ($totalCandidateBatches paczek).\n" +
                "Po podłączeniu ELM327 kliknij „▶ START SKAN”, aby odpytać ECU."
            setTextColor(textColor)
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
        }
        hitsBox.addView(tvHits)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (240f * density).toInt()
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
                tvStatus.text = "Brak ELM327 — podłącz BT, aby wysłać komendy do ECU"
                tvHits.text = previewScanner.buildCandidateBatches()
                    .take(18)
                    .joinToString("  ·  ") + "\n\n(Podgląd pierwszych 18 z $totalCandidateBatches paczek)"
                onLog("Skaner DID DPF otwarty bez ELM327 — wyświetlono podgląd paczek.")
                return@setOnClickListener
            }

            hits.clear()
            lastSavedFile = null
            btnSaveTxt.isEnabled = false
            stylePillButton(btnSaveTxt, secondaryFillHex, secondaryStrokeHex, textColor, density)
            btnShareTxt.isEnabled = false
            stylePillButton(btnShareTxt, secondaryFillHex, secondaryStrokeHex, textColor, density)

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
                    stylePillButton(btnSaveTxt, accentHex, accentStrokeHex, Color.WHITE, density)
                    btnShareTxt.isEnabled = true
                    stylePillButton(btnShareTxt, secondaryFillHex, secondaryStrokeHex, textColor, density)
                    saveReportToFile()
                }
                onLog("Skaner DPF zakończony: ${found.size} trafień.")
            }
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("Skaner DID — DPF / EGT (A20DTH)")
            .setView(root)
            .setNegativeButton("Zamknij") { _, _ ->
                scanJob?.cancel()
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.let { negBtn ->
                stylePillButton(negBtn, secondaryFillHex, secondaryStrokeHex, textColor, density)
            }
        }

        dialog.show()
    }
}
