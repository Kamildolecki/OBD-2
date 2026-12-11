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
        return runCatching {
            val docsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            if (!docsRoot.exists() && !docsRoot.mkdirs()) {
                return@runCatching fallbackFolder(context, subFolderName)
            }
            val target = File(File(docsRoot, ROOT_FOLDER_NAME), subFolderName)
            if (!target.exists() && !target.mkdirs()) {
                return@runCatching fallbackFolder(context, subFolderName)
            }
            target
        }.getOrElse {
            fallbackFolder(context, subFolderName)
        }
    }

    private fun fallbackFolder(context: Context, subFolderName: String): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: context.getExternalFilesDir(null)
            ?: context.filesDir
        val target = File(File(base, ROOT_FOLDER_NAME), subFolderName)
        if (!target.exists()) target.mkdirs()
        return target
    }
}
