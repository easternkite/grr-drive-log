package com.easternkite.grrdrivelog.recording

import android.content.Context
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogFile
import com.easternkite.grrdrivelog.core.DriveLogRetention
import com.easternkite.grrdrivelog.core.DriveLogRetentionPlan
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.summary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Stores one JSON file per session under `files/drive-logs/<id>.json`.
 *
 * Writes go through a temporary file and an atomic rename so a crash mid-write cannot leave a
 * half-written log in the export list. Files are the source of truth: the session list is rebuilt by
 * reading them, which also means a log copied into the directory by hand (for example with `adb
 * push`) shows up in the app.
 *
 * The directory is also the place [enforceRetention] prunes: it reads file metadata only (never a
 * body), so a pass costs nothing next to the checkpoint writes it runs beside.
 */
public class FileDriveLogStore(
    context: Context,
    private val retention: DriveLogRetention = DriveLogRetention(),
) : DriveLogStore {
    private val directory: File = File(context.filesDir, "drive-logs")

    private fun fileFor(id: String): File = File(directory, "$id.json")

    override suspend fun list(): List<DriveLogSummary> = withContext(Dispatchers.IO) {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: emptyArray()
        files.mapNotNull { file ->
            runCatching { DriveLogCodec.decode(file.readText()) }.getOrNull()
        }.sortedByDescending { it.session.startedAtMillis }
            .map { it.summary() }
    }

    override suspend fun read(id: String): DriveLog? = withContext(Dispatchers.IO) {
        val file = fileFor(id)
        if (!file.isFile) return@withContext null
        runCatching { DriveLogCodec.decode(file.readText()) }.getOrNull()
    }

    override suspend fun save(log: DriveLog) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val text = DriveLogCodec.encode(log)
        val target = fileFor(log.session.id)
        val temporary = File(directory, "${log.session.id}.json.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(target)) {
            target.writeText(text)
            temporary.delete()
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        fileFor(id).delete()
    }

    override suspend fun readRaw(id: String): String? = withContext(Dispatchers.IO) {
        val file = fileFor(id)
        if (!file.isFile) return@withContext null
        // Validate before handing the payload to another app.
        runCatching { DriveLogCodec.decode(file.readText()) }.getOrNull()?.let { DriveLogCodec.encode(it) }
    }

    /**
     * Deletes the sessions [retention] no longer keeps and returns their ids, oldest first.
     *
     * The live session is read from the marker beside the logs, so a drive that is still being written
     * is never a candidate even if it is longer than the policy's recent-write window. A marker that is
     * missing or unreadable simply leaves the recent-write window as the only guard.
     */
    override suspend fun enforceRetention(nowMillis: Long): List<String> = withContext(Dispatchers.IO) {
        val stored = entries()
        if (stored.isEmpty()) return@withContext emptyList()
        retention.deletions(stored, nowMillis).filter { id -> fileFor(id).delete() }
    }

    override suspend fun pendingRetention(nowMillis: Long): DriveLogRetentionPlan = withContext(Dispatchers.IO) {
        val stored = entries()
        if (stored.isEmpty()) return@withContext DriveLogRetentionPlan()
        retention.plan(stored, nowMillis)
    }

    /**
     * Zips the stored JSON files, byte for byte, into one archive.
     *
     * The files are copied rather than decoded and re-encoded: the archive is a backup of what the
     * recorder wrote, and a body this build cannot decode is exactly the one a driver must not lose.
     */
    override suspend fun exportArchive(destinationPath: String, ids: List<String>?): Int =
        withContext(Dispatchers.IO) {
            val targets = (ids ?: idsInDirectory())
                .map { id -> fileFor(id) }
                .filter { file -> file.isFile }
            if (targets.isEmpty()) return@withContext 0
            val target = File(destinationPath)
            target.parentFile?.mkdirs()
            var written = 0
            ZipOutputStream(target.outputStream().buffered()).use { archive ->
                for (file in targets) {
                    archive.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { input -> input.copyTo(archive) }
                    archive.closeEntry()
                    written++
                }
            }
            written
        }

    /** One metadata entry per stored session; the pass and the plan read the same list. */
    private fun entries(): List<DriveLogFile> {
        val files = directory.listFiles { file ->
            file.isFile && file.name.endsWith(".json")
        } ?: return emptyList()
        if (files.isEmpty()) return emptyList()
        val openId = readMarkerId()
        return files.map { file ->
            val id = file.name.removeSuffix(".json")
            DriveLogFile(
                id = id,
                sizeBytes = file.length(),
                modifiedAtMillis = file.lastModified(),
                open = id == openId,
            )
        }
    }

    private fun idsInDirectory(): List<String> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.map { file -> file.name.removeSuffix(".json") }
            .orEmpty()

    /** The id of the session a live recorder owns, or `null` when no marker points at one. */
    private fun readMarkerId(): String? {
        val marker = File(directory, MARKER_FILE_NAME)
        if (!marker.isFile) return null
        val text = runCatching { marker.readText() }.getOrNull() ?: return null
        return runCatching { SessionMarkerCodec.decode(text)?.id }.getOrNull()
    }

    private companion object {
        /**
         * The live-session marker `FileSessionMarkerStore` keeps beside the logs.
         *
         * Read from its one definition rather than repeated: this file is the only reader that decides
         * whether a session is protected from a pass, and a name that drifted from the writer's would
         * quietly protect nothing.
         */
        const val MARKER_FILE_NAME: String = FileSessionMarkerStore.MARKER_FILE_NAME
    }
}
