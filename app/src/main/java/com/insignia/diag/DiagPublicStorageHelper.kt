package com.insignia.diag

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import java.io.File

object DiagPublicStorageHelper {

    const val ROOT_FOLDER_NAME = "InsigniaDiag"
    const val DPF_SCANNER_FOLDER_NAME = "logi scanera dpf"
    const val OBD_LOGS_FOLDER_NAME = "logi obd"

    fun getDpfScannerFolder(context: Context): File {
        return getOrCreatePublicSubfolder(context, DPF_SCANNER_FOLDER_NAME)
    }

    fun getObdLogsFolder(context: Context): File {
        return getOrCreatePublicSubfolder(context, OBD_LOGS_FOLDER_NAME)
    }

    fun notifyFileCreated(context: Context, file: File) {
        if (!file.exists()) return
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                null,
                null
            )
        }
    }

    private fun getOrCreatePublicSubfolder(context: Context, subFolderName: String): File {
        val docsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val target = File(File(docsRoot, ROOT_FOLDER_NAME), subFolderName)
        if (!target.exists() && !target.mkdirs()) {
            return context.getExternalFilesDir(null) ?: context.filesDir
        }
        return target
    }
}
