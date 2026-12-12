package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The retention rules, driven as a pure function over file metadata.
 *
 * The cases below are the ones a phone in daily use actually reaches: a directory that stays small,
 * one that outgrows its count ceiling, one that outgrows its byte ceiling, a two-year-old track, and a
 * drive that is being written right now.
 */
class DriveLogRetentionTest {
    private val day = 24L * 60L * 60L * 1_000L
    private val now = 1_800_000_000_000L

    private fun file(
        id: String,
        ageDays: Long,
        sizeBytes: Long = 1024L,
        open: Boolean = false,
    ) = DriveLogFile(
        id = id,
        sizeBytes = sizeBytes,
        modifiedAtMillis = now - ageDays * day,
        open = open,
    )

    private val generous = DriveLogRetention(
        keepNewest = 3,
        maxFiles = 10,
        maxTotalBytes = 1_000_000L,
        maxAgeMillis = 365L * day,
        recentlyWrittenMillis = 6L * 60L * 60L * 1_000L,
    )

    @Test
    fun anEmptyDirectoryDeletesNothing() {
        assertEquals(emptyList(), generous.deletions(emptyList(), now))
    }

    @Test
    fun aDirectoryInsideEveryCeilingIsLeftAlone() {
        val files = listOf(file("a", 30), file("b", 20), file("c", 10), file("d", 5))
        assertEquals(emptyList(), generous.deletions(files, now))
    }

    @Test
    fun theCountCeilingDropsOldestFirst() {
        val files = (1..14).map { index -> file("s$index", ageDays = 100L - index.toLong()) }

        val deleted = generous.deletions(files, now)

        // Fourteen files, a ceiling of ten: the four oldest go, and the report reads oldest first.
        assertEquals(listOf("s1", "s2", "s3", "s4"), deleted)
    }

    @Test
    fun theNewestSessionsSurviveEvenWhenTheCeilingIsTiny() {
        val narrow = generous.copy(keepNewest = 5, maxFiles = 2)
        val files = (1..8).map { index -> file("s$index", ageDays = 10L - index.toLong()) }

        // Five sessions are protected, so the ceiling of two can never be met; the three unprotected
        // ones still go, and no protected session does.
        val deleted = narrow.deletions(files, now)

        assertEquals(listOf("s1", "s2", "s3"), deleted)
    }

    @Test
    fun theByteCeilingDropsOldestUntilItFits() {
        val files = (1..6).map { index ->
            file("s$index", ageDays = 10L - index.toLong(), sizeBytes = 400_000L)
        }
        val small = generous.copy(maxFiles = 100, maxTotalBytes = 1_000_000L)

        // 6 x 400 kB = 2.4 MB against a 1 MB ceiling: three have to go, oldest first.
        val deleted = small.deletions(files, now)

        assertEquals(listOf("s1", "s2", "s3"), deleted)
    }

    @Test
    fun aTrackOlderThanTheAgeCeilingIsDroppedEvenInsideTheCountLimit() {
        val files = listOf(file("old", 800), file("middle", 400), file("recent", 2))
        val twoYears = generous.copy(keepNewest = 1, maxAgeMillis = 365L * day)

        // Three files against a ceiling of ten: only the age rule can drop anything, and it drops both
        // tracks past a year — the newest one is protected.
        assertEquals(listOf("old", "middle"), twoYears.deletions(files, now))
    }

    @Test
    fun aLeadingSessionIsNeverDeleted() {
        // A ten-hour drive writes every 15 s; its file is the oldest by modification only if the
        // recorder stalled, but the marker is what protects it either way.
        val files = listOf(
            file("live", ageDays = 30, open = true),
            file("s1", ageDays = 20),
            file("s2", ageDays = 10),
            file("s3", ageDays = 5),
        )
        val narrow = generous.copy(keepNewest = 1, maxFiles = 2)

        val deleted = narrow.deletions(files, now)

        assertTrue("live" !in deleted, "the session the marker points at must survive a pass")
        assertEquals(listOf("s1", "s2"), deleted)
    }

    @Test
    fun aFileWrittenMinutesAgoIsTreatedAsAWriteInProgress() {
        val files = listOf(
            file("justStopped", ageDays = 0, sizeBytes = 10_000_000L),
            file("s1", ageDays = 20),
            file("s2", ageDays = 10),
            file("s3", ageDays = 5),
        )
        // The recent file is the newest, so keepNewest covers it here; the point is the count ceiling
        // trimming around it instead of through it.
        val narrow = generous.copy(keepNewest = 1, maxFiles = 2, maxTotalBytes = 20_000_000L)

        val deleted = narrow.deletions(files, now)

        assertTrue("justStopped" !in deleted)
        assertEquals(listOf("s1", "s2"), deleted)
    }

    @Test
    fun theOrderIsOldestFirstAcrossBothCeilings() {
        val files = (1..6).map { index ->
            file("s$index", ageDays = 6L - index.toLong(), sizeBytes = 600L)
        }
        val policy = generous.copy(keepNewest = 1, maxFiles = 3, maxTotalBytes = 10_000L)

        assertEquals(listOf("s1", "s2", "s3"), policy.deletions(files, now))
    }

    @Test
    fun aDirectoryOverTheSizeCeilingBecauseOfProtectedSessionsStaysOver() {
        val files = listOf(
            file("new1", ageDays = 1, sizeBytes = 5_000_000L),
            file("new2", ageDays = 2, sizeBytes = 5_000_000L),
            file("old", ageDays = 200, sizeBytes = 1_000_000L),
        )
        val policy = generous.copy(keepNewest = 2, maxTotalBytes = 1_000_000L)

        assertEquals(listOf("old"), policy.deletions(files, now))
    }

    @Test
    fun aPlanInsideEveryCeilingIsEmpty() {
        // The ordinary launch: nothing to warn about, so the caller never shows a notice.
        val files = listOf(file("a", 30), file("b", 20))

        val plan = generous.plan(files, now)

        assertTrue(plan.isEmpty)
        assertEquals(0, plan.count)
        assertEquals(0L, plan.bytes)
    }

    @Test
    fun aPlanCarriesTheIdsBytesAndCeilingsTheNoticeQuotes() {
        val files = (1..14).map { index ->
            file("s$index", ageDays = 100L - index.toLong(), sizeBytes = 2_500L)
        }

        val plan = generous.plan(files, now)

        // Same ids and order as the pass would delete, with what those four sessions occupy.
        assertEquals(generous.deletions(files, now), plan.ids)
        assertEquals(listOf("s1", "s2", "s3", "s4"), plan.ids)
        assertEquals(4, plan.count)
        assertEquals(10_000L, plan.bytes)
        assertEquals(10, plan.maxFiles)
        assertEquals(1_000_000L, plan.maxTotalBytes)
        assertEquals(3, plan.keepNewest)
        assertEquals(365L * day, plan.maxAgeMillis)
    }

    @Test
    fun aPlanForAnAgeOnlyDropCountsTheBytesOfThoseSessions() {
        val files = listOf(
            file("old", ageDays = 800, sizeBytes = 1_234L),
            file("recent", ageDays = 2, sizeBytes = 9_999L),
        )
        val policy = generous.copy(keepNewest = 1)

        val plan = policy.plan(files, now)

        assertEquals(listOf("old"), plan.ids)
        assertEquals(1_234L, plan.bytes)
    }

    @Test
    fun theShippedDefaultKeepsTheInternalPolicy() {
        // No screen exposes these numbers, so a release is the only way they change: pin them here so a
        // silent edit to the defaults shows up as a failing test rather than as missing drives.
        val shipped = DriveLogRetention()

        assertEquals(100, shipped.keepNewest)
        assertEquals(500, shipped.maxFiles)
        assertEquals(500L * 1024L * 1024L, shipped.maxTotalBytes)
        assertEquals(730L * day, shipped.maxAgeMillis)
        assertEquals(6L * 60L * 60L * 1_000L, shipped.recentlyWrittenMillis)
    }
}
