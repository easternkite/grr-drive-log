package com.easternkite.grrdrivelog.android

import android.app.Activity
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Writes the log into the cache and hands it to another app through the share sheet. */
object ShareLog {
    fun share(activity: Activity, json: String, sessionId: String) {
        val directory = File(activity.cacheDir, "share").apply { mkdirs() }
        val file = File(directory, "grr-drive-$sessionId.json")
        file.writeText(json)

        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "GRR Drive Log $sessionId")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, "주행 로그 내보내기"))
    }
}
