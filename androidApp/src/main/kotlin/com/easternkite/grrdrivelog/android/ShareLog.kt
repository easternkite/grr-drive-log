package com.easternkite.grrdrivelog.android

import android.app.Activity
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Writes the log into the cache and hands it to another app through the share sheet. */
object ShareLog {
    fun share(activity: Activity, json: String, sessionId: String) {
        shareFile(
            activity = activity,
            json = json,
            fileName = "grr-drive-$sessionId.json",
            subject = "GRR Drive Log $sessionId",
            chooserTitle = "주행 로그 내보내기",
        )
    }

    fun shareProbe(activity: Activity, json: String, fileName: String) {
        shareFile(
            activity = activity,
            json = json,
            fileName = fileName,
            subject = "GRR Drive Log $fileName",
            chooserTitle = "UDS 프로브 공유",
        )
    }

    /**
     * Hands a ZIP the controller already wrote to another app.
     *
     * The archive sits under `cache/share/`, which is the one directory `res/xml/file_paths.xml`
     * exposes; nothing here copies its bytes a second time, so a backup of a few hundred sessions costs
     * no extra storage.
     */
    fun shareArchive(activity: Activity, archive: File, sessionCount: Int) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", archive)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "GRR Drive Log 보관 백업 ($sessionCount)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, "주행 로그 백업 내보내기"))
    }

    private fun shareFile(
        activity: Activity,
        json: String,
        fileName: String,
        subject: String,
        chooserTitle: String,
    ) {
        val directory = File(activity.cacheDir, "share").apply { mkdirs() }
        val file = File(directory, fileName)
        file.writeText(json)

        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, chooserTitle))
    }
}
