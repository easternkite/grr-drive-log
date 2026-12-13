package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DIAG_EVENT_CAPACITY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiagEventLogTest {
    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    @Test
    fun keepsOnlyTheNewestCapacityLines() {
        val clock = Clock()
        val log = DiagEventLog(capacity = 3, clock = clock)
        repeat(5) { index ->
            clock.now += 1_000
            log.record("line:$index")
        }

        val lines = log.snapshot(startedAtMillis = clock.now)

        assertEquals(3, lines.size)
        assertEquals(listOf("line:2", "line:3", "line:4"), lines.map { it.kind })
    }

    /**
     * The 12/13 shape: the service start and the trigger land seconds before the session, and the file
     * has to carry them. A line before the session keeps offset 0; a line far before it is dropped.
     */
    @Test
    fun keepsTheRunUpToASessionAndDropsOlderLines() {
        val clock = Clock()
        val log = DiagEventLog(clock = clock)
        log.record("fgs:ok")
        clock.now += 5_000
        log.record("session:start")
        clock.now += 60_000
        log.record("gps:reacquire")

        val lines = log.snapshot(startedAtMillis = 1_796_193_005_000L)

        assertEquals(listOf("fgs:ok", "session:start", "gps:reacquire"), lines.map { it.kind })
        assertEquals(listOf(0L, 0L, 60_000L), lines.map { it.offsetMillis })
    }

    @Test
    fun copiesTheBufferSoALaterWriteCannotChangeAPublishedLog() {
        val clock = Clock()
        val log = DiagEventLog(clock = clock)
        log.record("session:start")
        val published = log.snapshot(startedAtMillis = clock.now)
        log.record("gps:reacquire")

        assertEquals(1, published.size)
        assertEquals(2, log.snapshot(startedAtMillis = clock.now).size)
    }

    @Test
    fun truncatesALongDetailInsteadOfGrowingTheFile() {
        val clock = Clock()
        val log = DiagEventLog(clock = clock)
        log.record("main:stall", "x".repeat(1_000))

        val detail = log.snapshot(startedAtMillis = clock.now).single().detail

        assertTrue(detail != null && detail.length < 1_000)
    }

    @Test
    fun defaultCapacityMatchesTheSchemaCeiling() {
        val clock = Clock()
        val log = DiagEventLog(clock = clock)
        repeat(DIAG_EVENT_CAPACITY + 25) { index -> log.record("line:$index") }

        assertEquals(DIAG_EVENT_CAPACITY, log.snapshot(startedAtMillis = clock.now).size)
    }
}
