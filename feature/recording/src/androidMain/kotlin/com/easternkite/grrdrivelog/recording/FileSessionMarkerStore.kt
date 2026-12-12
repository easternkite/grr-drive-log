package com.easternkite.grrdrivelog.recording

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps the live-session marker next to the logs, as `files/drive-logs/.active-session.marker`.
 *
 * One small file is rewritten every few seconds while a session runs, which is why it is not a log: the
 * store lists `*.json` files only, so the marker never appears in the session list, and a checkpoint
 * rewrite never touches it. The write goes through a temporary file and a rename so a process death
 * during the write cannot leave a truncated marker that reads as "no session".
 */
public class FileSessionMarkerStore(
    context: Context,
) : SessionMarkerStore {
    private val directory: File = File(context.filesDir, "drive-logs")
    private val file: File = File(directory, MARKER_FILE_NAME)

    override suspend fun read(): SessionMarker? = withContext(Dispatchers.IO) { readBlocking() }

    override suspend fun write(marker: SessionMarker) = withContext(Dispatchers.IO) {
        writeBlocking(marker)
    }

    override suspend fun touch(id: String, atMillis: Long) = withContext(Dispatchers.IO) {
        val current = readBlocking() ?: return@withContext
        if (current.id != id) return@withContext
        if (current.heartbeatAtMillis >= atMillis) return@withContext
        writeBlocking(current.copy(heartbeatAtMillis = atMillis))
    }

    override suspend fun clear(id: String) = withContext(Dispatchers.IO) {
        val current = readBlocking()
        if (current != null && current.id != id) return@withContext
        file.delete()
    }

    private fun readBlocking(): SessionMarker? {
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        return SessionMarkerCodec.decode(text)
    }

    private fun writeBlocking(marker: SessionMarker) {
        runCatching {
            directory.mkdirs()
            val text = SessionMarkerCodec.encode(marker)
            val temporary = File(directory, "$MARKER_FILE_NAME.tmp")
            temporary.writeText(text)
            if (!temporary.renameTo(file)) {
                file.writeText(text)
                temporary.delete()
            }
        }
    }

    internal companion object {
        /**
         * Name of the marker file beside the logs.
         *
         * `FileDriveLogStore` protects the session this marker names from a retention pass, so the two
         * have to agree on the name: a copy that drifted would leave the open session unprotected and
         * the next pass would delete the drive being recorded. One definition, read by both.
         */
        internal const val MARKER_FILE_NAME: String = ".active-session.marker"
    }
}
