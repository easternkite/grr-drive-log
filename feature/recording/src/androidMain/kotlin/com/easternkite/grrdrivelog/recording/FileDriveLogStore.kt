package com.easternkite.grrdrivelog.recording

import android.content.Context
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogFile
import com.easternkite.grrdrivelog.core.DriveLogRetention
import com.easternkite.grrdrivelog.core.DriveLogRetentionPlan
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.MotionSample
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.DriveLogWrite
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
) : ChunkedDriveLogStore {
    private val directory: File = File(context.filesDir, "drive-logs")

    private fun fileFor(id: String): File = File(directory, "$id.json")

    private fun chunks(id: String): File {
        require(id.isNotBlank() && '/' !in id && '\\' !in id)
        return File(directory, "$id.parts")
    }

    override suspend fun appendChunk(delta: DriveLog, index: Int): DriveLogWrite = withContext(Dispatchers.IO) {
        val encoded = DriveLogCodec.encodeForStorage(delta)
        check(!encoded.truncated && encoded.samplesDropped == 0) { "Incomplete checkpoint" }
        replace(File(chunks(delta.session.id), "$index.part"), encoded.text)
        DriveLogWrite(repaired = encoded.repaired, repairs = encoded.repairs)
    }

    private fun replay(id: String, count: Int? = null): DriveLog? {
        val dir = chunks(id)
        val size = count ?: dir.listFiles { file -> file.name.endsWith(".part") }?.size ?: return null
        val samples = ArrayList<DriveSample>()
        val motion = ArrayList<MotionSample>()
        var latest: DriveLog? = null
        repeat(size) { index ->
            val part = DriveLogCodec.decode(File(dir, "$index.part").readText())
            check(part.session.id == id)
            samples.addAll(part.samples)
            motion.addAll(part.motion)
            latest = part
        }
        return latest?.copy(samples = samples, motion = motion)
    }

    override suspend fun finishChunks(log: DriveLog, count: Int): DriveLogWrite = withContext(Dispatchers.IO) {
        val prefix = replay(log.session.id, count)
        try {
            saveRecovering(if (prefix == null) log else log.copy(motion = prefix.motion + log.motion))
        } catch (error: java.io.IOException) {
            // A complete export may no longer fit, even when the last few seconds still do.
            // Keep this part open for SessionRecovery. A second close reuses the same index.
            val tail = log.copy(
                session = log.session.copy(endedAtMillis = null, stopCause = null),
                samples = log.samples.drop(prefix?.samples?.size ?: 0),
            )
            try {
                appendChunk(tail, count)
            } catch (tailFailure: java.io.IOException) {
                error.addSuppressed(tailFailure)
            }
            throw error
        }
    }

    override suspend fun list(): List<DriveLogSummary> = withContext(Dispatchers.IO) {
        val files = directory.listFiles().orEmpty()
        val ids = files.mapNotNull {
            when {
                it.isFile && it.extension == "json" -> it.nameWithoutExtension
                it.isDirectory && it.extension == "parts" -> it.nameWithoutExtension
                else -> null
            }
        }.distinct()
        ids.mapNotNull { read(it)?.summary() }.sortedByDescending { it.startedAtMillis }
    }

    override suspend fun read(id: String): DriveLog? = withContext(Dispatchers.IO) {
        val file = fileFor(id)
        runCatching { if (file.isFile) DriveLogCodec.decode(file.readText()) else replay(id) }.getOrNull()
    }

    override suspend fun save(log: DriveLog) = withContext(Dispatchers.IO) {
        writeFile(log.session.id, DriveLogCodec.encode(log))
    }

    /**
     * Writes a live session the way the recorder needs it: repair first, never lose the drive.
     *
     * [DriveLogCodec.encodeForStorage] is the ladder — strict, repaired, shortened, header-only — and it
     * returns text that has already passed the validator. The caller is told what the ladder cost so the
     * black box can say so; nothing here decides that a failed write is acceptable.
     */
    override suspend fun saveRecovering(log: DriveLog): DriveLogWrite = withContext(Dispatchers.IO) {
        val encoded = DriveLogCodec.encodeForStorage(log)
        if (chunks(log.session.id).exists()) {
            check(!encoded.truncated && encoded.samplesDropped == 0) { "Preserving complete checkpoints" }
        }
        writeFile(log.session.id, encoded.text)
        DriveLogWrite(
            repaired = encoded.repaired,
            repairs = encoded.repairs,
            samplesDropped = encoded.samplesDropped,
            truncated = encoded.truncated,
        )
    }

    /** One atomic replace: the temporary file is renamed over the target, so a crash cannot tear a log. */
    private fun writeFile(id: String, text: String) {
        replace(fileFor(id), text)
        chunks(id).deleteRecursively()
    }

    private fun replace(target: File, text: String) {
        target.parentFile!!.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        try {
            temporary.outputStream().use { stream ->
                val writer = stream.bufferedWriter()
                writer.write(text)
                writer.flush()
                stream.fd.sync()
            }
            if (!temporary.renameTo(target)) throw java.io.IOException("Cannot replace ${target.name}")
        } finally {
            temporary.delete()
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        val dir = chunks(id)
        val removed = dir.exists() && dir.deleteRecursively()
        fileFor(id).delete() || removed
    }

    override suspend fun readRaw(id: String): String? = withContext(Dispatchers.IO) {
        val file = fileFor(id)
        if (!file.isFile) return@withContext read(id)?.let { DriveLogCodec.encode(it) }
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
