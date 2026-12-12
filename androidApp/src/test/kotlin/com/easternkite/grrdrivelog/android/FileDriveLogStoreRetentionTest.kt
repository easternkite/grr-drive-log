package com.easternkite.grrdrivelog.android

import android.content.Context
import com.easternkite.grrdrivelog.core.DriveLogRetention
import com.easternkite.grrdrivelog.recording.FileDriveLogStore
import com.easternkite.grrdrivelog.recording.SessionMarker
import com.easternkite.grrdrivelog.recording.SessionMarkerCodec
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The one place the retention policy is applied to files, and the one place a backup leaves the phone.
 *
 * `DriveLogRetentionTest` pins the policy (which ids a pass means to delete) against pure metadata;
 * this file pins the layer under it, which is the one that deletes: marker protection, which files are
 * candidates at all, what a failed delete reports, and what a ZIP contains. Before this file neither
 * had a line of test — the pass could have deleted the drive being recorded, or a backup could have
 * been empty, and every suite would still have been green.
 *
 * Robolectric's `filesDir` is a real directory, which is what the store needs: it lists and deletes real
 * files and reads their metadata, and a fake `Context` that hands back a `File` per id would test a
 * different implementation than the one that ships. The plain [android.app.Application] is used rather
 * than `GrrApplication` on purpose: this test is about the directory, not the composition root, and
 * starting the app graph would only add Koin and a running controller to a test that touches files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FileDriveLogStoreRetentionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val directory: File get() = File(context.filesDir, "drive-logs")

    /** A fixed "now"; every timestamp below is relative to it, so age rules are exact. */
    private val now: Long = 1_796_947_200_000L

    @Before
    fun clean() {
        directory.deleteRecursively()
    }

    @After
    fun tearDown() {
        directory.setWritable(true)
        directory.deleteRecursively()
    }

    /**
     * The policy the file-level tests use: nothing has a ceiling of its own, so each test states the
     * one rule it is about. `keepNewest = 0` means the newest rule protects nobody, which is what
     * makes "the marker survived" a statement about the marker and not about a recent file.
     */
    private fun policy(
        keepNewest: Int = 0,
        maxFiles: Int = 0,
        maxTotalBytes: Long = Long.MAX_VALUE,
        maxAgeMillis: Long = Long.MAX_VALUE,
        recentlyWrittenMillis: Long = 0L,
    ): DriveLogRetention = DriveLogRetention(
        keepNewest = keepNewest,
        maxFiles = maxFiles,
        maxTotalBytes = maxTotalBytes,
        maxAgeMillis = maxAgeMillis,
        recentlyWrittenMillis = recentlyWrittenMillis,
    )

    private fun store(retention: DriveLogRetention): FileDriveLogStore = FileDriveLogStore(context, retention)

    /**
     * Writes one stored session. The pass reads file metadata only, so the body is filler of a known
     * length — it is never decoded, and [FileDriveLogStore.exportArchive] copies it byte for byte.
     */
    private fun writeLog(id: String, modifiedAtMillis: Long, sizeBytes: Int = 64) {
        directory.mkdirs()
        val file = File(directory, "$id.json")
        file.writeText("x".repeat(sizeBytes))
        assertTrue("could not set the mtime of ${file.name}", file.setLastModified(modifiedAtMillis))
    }

    private fun writeMarker(id: String, atMillis: Long) {
        directory.mkdirs()
        File(directory, MARKER_FILE_NAME).writeText(
            SessionMarkerCodec.encode(
                SessionMarker(id = id, startedAtMillis = atMillis, heartbeatAtMillis = atMillis),
            ),
        )
    }

    @Test
    fun theOpenSessionMarkerSurvivesAPass() = runBlocking {
        // The live session is the newest file and the only one the marker names. A pass that deleted
        // it would take the drive in progress with it.
        writeLog("open", now - 9 * HOUR)
        writeLog("a", now - 10 * HOUR)
        writeLog("b", now - 11 * HOUR)
        writeLog("c", now - 12 * HOUR)
        writeMarker("open", now - 9 * HOUR)

        val deleted = store(policy(maxFiles = 1)).enforceRetention(now)

        assertEquals(listOf("c", "b", "a"), deleted)
        assertTrue("the open session was deleted", File(directory, "open.json").isFile)
        assertTrue("the marker itself is not a candidate", File(directory, MARKER_FILE_NAME).isFile)
    }

    @Test
    fun aMarkerThatNamesAGoneSessionProtectsNothing() = runBlocking {
        // The marker outlived its file (a hand-copied or half-cleared directory): no id matches, so
        // the recent-write window is the only guard left and every old session goes.
        writeLog("a", now - 10 * HOUR)
        writeLog("b", now - 11 * HOUR)
        writeMarker("gone", now - 10 * HOUR)

        assertEquals(listOf("b", "a"), store(policy()).enforceRetention(now))
    }

    @Test
    fun onlyJsonFilesAreCandidates() = runBlocking {
        // The temporary file of a write in flight, a text file someone dropped in, and a directory that
        // happens to end in `.json`: none of them is a stored session, and a pass must never touch
        // them — the `.tmp` is the recorder's own file being renamed this second.
        writeLog("keep", now - 10 * HOUR)
        val temporary = File(directory, "draft.json.tmp").apply { writeText("half a log") }
        val text = File(directory, "notes.txt").apply { writeText("not a session") }
        val directoryEntry = File(directory, "dir.json").apply { mkdirs() }

        val deleted = store(policy(maxAgeMillis = 1L)).enforceRetention(now)

        assertEquals(listOf("keep"), deleted)
        assertTrue("a write in flight was deleted", temporary.isFile)
        assertTrue("a non-json file was deleted", text.isFile)
        assertTrue("a directory was deleted", directoryEntry.isDirectory)
    }

    @Test
    fun aFailedDeleteIsNotReported() = runBlocking {
        // A pass returns what it deleted, so a locked file is not counted as gone: reporting it would
        // tell the driver a limit was honoured while the bytes are still on the phone. Run on Linux
        // as a normal user, `unlink` needs write permission on the directory itself.
        writeLog("locked", now - 10 * HOUR)
        val subject = store(policy())

        directory.setWritable(false)
        val deleted = try {
            subject.enforceRetention(now)
        } finally {
            directory.setWritable(true)
        }

        // A privileged runner (root) ignores the permission, and then there is nothing to assert.
        assumeTrue("the file system let the delete through", File(directory, "locked.json").isFile)
        assertTrue("a failed delete was reported as done: $deleted", deleted.isEmpty())
        // The plan still sees it, so the next launch does not think the directory is clean.
        assertEquals(listOf("locked"), subject.pendingRetention(now).ids)
    }

    @Test
    fun aMissingDirectoryDeletesNothing() = runBlocking {
        // First launch: nothing has ever been saved. The pass must not create the directory, and every
        // read answers "nothing stored" instead of throwing.
        assertFalse(directory.exists())
        val subject = store(policy())

        assertTrue(subject.enforceRetention(now).isEmpty())
        assertTrue(subject.pendingRetention(now).isEmpty)
        assertTrue(subject.list().isEmpty())
        assertNull(subject.read("anything"))
        assertFalse("a read created the directory", directory.exists())
    }

    @Test
    fun aCorruptMarkerStillPrunes() = runBlocking {
        // A half-written marker is the shape a crash leaves. It cannot name a session, so it protects
        // nothing — and it must not stop the pass either.
        writeLog("a", now - 10 * HOUR)
        writeLog("b", now - 11 * HOUR)
        directory.mkdirs()
        File(directory, MARKER_FILE_NAME).writeText("{\"id\": \"unterminated")

        assertEquals(listOf("b", "a"), store(policy()).enforceRetention(now))
        assertTrue("a corrupt marker was deleted", File(directory, MARKER_FILE_NAME).isFile)
    }

    @Test
    fun thePlanAndThePassSeeTheSameDirectory() = runBlocking {
        // The notice shown before the driver agrees is built from `pendingRetention`; the pass that runs
        // afterwards deletes what `enforceRetention` finds. They have to agree, or the driver is asked
        // about one set of drives and a different set disappears.
        writeLog("a", now - 10 * HOUR, sizeBytes = 128)
        writeLog("b", now - 20 * HOUR, sizeBytes = 256)
        writeMarker("open", now - HOUR)
        val subject = store(policy())

        val plan = subject.pendingRetention(now)
        assertEquals(listOf("b", "a"), plan.ids)
        assertEquals(384L, plan.bytes)
        assertEquals(plan.ids, subject.enforceRetention(now))
    }

    @Test
    fun archiveHoldsTheRawJsonByteForByte() = runBlocking {
        // The archive is a backup of what the recorder wrote. A body this build cannot decode is
        // exactly the one the driver must not lose, so the bytes are copied, never re-encoded.
        directory.mkdirs()
        val raw = "{\"session\":{\"id\":\"a\"},\"samples\":[{\"t\":0,\"lat\":"
        File(directory, "a.json").writeText(raw)
        val destination = File(context.cacheDir, "nested/backup.zip")
        destination.delete()

        val written = store(policy()).exportArchive(destination.path, listOf("a"))

        assertEquals(1, written)
        val entries = unzip(destination)
        assertEquals(listOf("a.json"), entries.keys.toList())
        assertEquals(raw, entries.getValue("a.json").toString(Charsets.UTF_8))
    }

    @Test
    fun aNullIdListArchivesEverySession() = runBlocking {
        // With no held pass the app exports the whole directory, which is the driver's only copy: the
        // sessions are excluded from cloud backup and device transfer.
        writeLog("a", now - HOUR)
        writeLog("b", now - 2 * HOUR)
        File(directory, "notes.txt").writeText("not a session")
        val destination = File(context.cacheDir, "all.zip")

        val written = store(policy()).exportArchive(destination.path, null)

        assertEquals(2, written)
        assertEquals(setOf("a.json", "b.json"), unzip(destination).keys)
    }

    @Test
    fun unknownIdsAreSkippedAndCounted() = runBlocking {
        writeLog("a", now - HOUR)
        val destination = File(context.cacheDir, "held.zip")

        val written = store(policy()).exportArchive(destination.path, listOf("a", "ghost"))

        assertEquals("only the ids that exist are counted", 1, written)
        assertEquals(setOf("a.json"), unzip(destination).keys)
    }

    @Test
    fun anEmptyTargetWritesNoFile() = runBlocking {
        // Nothing to archive must not leave a zero-entry ZIP behind: the share sheet would offer an
        // empty file, and the driver would believe the backup exists.
        val destination = File(context.cacheDir, "empty.zip")
        destination.delete()
        val subject = store(policy())

        assertEquals(0, subject.exportArchive(destination.path, null))
        assertFalse("an empty directory produced an archive", destination.exists())

        writeLog("a", now - HOUR)
        assertEquals(0, subject.exportArchive(destination.path, listOf("ghost")))
        assertFalse("an unknown id produced an archive", destination.exists())
    }

    private fun unzip(archive: File): Map<String, ByteArray> {
        assertTrue("archive missing: ${archive.path}", archive.isFile)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(archive.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val bytes = ByteArrayOutputStream()
                input.copyTo(bytes)
                entries[entry.name] = bytes.toByteArray()
            }
        }
        return entries
    }

    private companion object {
        const val HOUR: Long = 60L * 60L * 1_000L

        /** Kept as a literal here on purpose: the store's own constant is private. */
        const val MARKER_FILE_NAME: String = ".active-session.marker"
    }
}
