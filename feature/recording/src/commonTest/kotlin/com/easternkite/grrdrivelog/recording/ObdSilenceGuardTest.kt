package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertEquals

class ObdSilenceGuardTest {
    @Test
    fun aReadingClearsTheSilence() {
        val guard = ObdSilenceGuard(linkLostAfterSilentRounds = 3, linkLostAfterMillis = 10_000L)

        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 0L))
        assertEquals(ObdSilenceVerdict.ALIVE, guard.observe(answered = true, atMillis = 1_000L))
        assertEquals(0, guard.consecutiveSilentRounds)
    }

    /** Both bounds are required: enough rounds, and long enough. */
    @Test
    fun aShortBurstOfSilenceIsNotADeadLink() {
        val guard = ObdSilenceGuard(linkLostAfterSilentRounds = 3, linkLostAfterMillis = 10_000L)

        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 0L))
        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 300L))
        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 600L))
        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 900L))
    }

    @Test
    fun roundsAndTimeTogetherCallTheLinkDead() {
        val guard = ObdSilenceGuard(linkLostAfterSilentRounds = 3, linkLostAfterMillis = 10_000L)

        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 0L))
        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 5_000L))
        assertEquals(ObdSilenceVerdict.LINK_LOST, guard.observe(answered = false, atMillis = 11_000L))
        assertEquals(11_000L, guard.silentMillis(atMillis = 11_000L))
    }

    /** The 12/13 shape: a slow poll cadence must not need dozens of rounds to notice. */
    @Test
    fun timeAloneIsEnoughOnceTheRoundsAreCounted() {
        val guard = ObdSilenceGuard()

        var verdict = ObdSilenceVerdict.SILENT
        repeat(6) { index -> verdict = guard.observe(answered = false, atMillis = index * 4_000L) }

        assertEquals(ObdSilenceVerdict.LINK_LOST, verdict)
    }

    @Test
    fun resetForgetsTheStretch() {
        val guard = ObdSilenceGuard(linkLostAfterSilentRounds = 1, linkLostAfterMillis = 10_000L)

        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 1L))
        assertEquals(1, guard.consecutiveSilentRounds)
        guard.reset()

        assertEquals(0, guard.consecutiveSilentRounds)
        assertEquals(0L, guard.silentMillis(atMillis = 5L))
        // A fresh stretch starts its clock again, so an old silence cannot leak into it.
        assertEquals(ObdSilenceVerdict.SILENT, guard.observe(answered = false, atMillis = 12_000L))
    }
}
