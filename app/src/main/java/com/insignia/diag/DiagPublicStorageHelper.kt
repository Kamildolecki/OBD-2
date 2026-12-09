package com.insignia.diag

import android.content.Context
import android.os.Environment
import java.io.File

object DiagPublicStorageHelper {

    const val DPF_SCANNER_FOLDER_NAME = "logi scanera dpf"
    const val OBD_LOGS_FOLDER_NAME = "logi obd"

    fun getDpfScannerFolder(context: Context): File {
        val docsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val target = File(File(docsRoot, "InsigniaDiag"), DPF_SCANNER_FOLDER_NAME)
        if (!target.exists() && !target.mkdirs()) {
            return context.getExternalFilesDir(null) ?: context.filesDir
        }
        return target
    }

    fun getObdLogsFolder(context: Context): File {
        val docsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val target = File(File(docsRoot, "InsigniaDiag"), OBD_LOGS_FOLDER_NAME)
        if (!target.exists() && !target.mkdirs()) {
            return context.getExternalFilesDir(null) ?: context.filesDir
        }
        return target
    }
}
