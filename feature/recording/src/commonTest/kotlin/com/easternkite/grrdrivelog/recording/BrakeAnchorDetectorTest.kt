package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.SyncAnchorKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrakeAnchorDetectorTest {
    private val start = 1_796_193_000_000L

    @Test
    fun aDeliberatePressAndReleaseWhileStoppedIsTheAnchor() {
        val detector = BrakeAnchorDetector()

        assertNull(detector.observe(brakePressed = false, brakePercent = 0.0, speedKph = 0.0, atMillis = start + 1_000, startedAtMillis = start))
        assertNull(detector.observe(brakePressed = true, brakePercent = 100.0, speedKph = 0.0, atMillis = start + 1_200, startedAtMillis = start))
        assertNull(detector.observe(brakePressed = true, brakePercent = 100.0, speedKph = 0.0, atMillis = start + 1_600, startedAtMillis = start))

        val anchor = detector.observe(brakePressed = false, brakePercent = 0.0, speedKph = 0.0, atMillis = start + 1_900, startedAtMillis = start)

        assertEquals(SyncAnchorKind.BRAKE_RELEASE, anchor?.kind)
        assertEquals(start + 1_900, anchor?.atMillis)
        // Once marked, the session keeps that one anchor: a later stop is just traffic.
        assertNull(detector.observe(brakePressed = true, brakePercent = 100.0, speedKph = 0.0, atMillis = start + 2_000, startedAtMillis = start))
        assertNull(detector.observe(brakePressed = false, brakePercent = 0.0, speedKph = 0.0, atMillis = start + 3_000, startedAtMillis = start))
    }

    @Test
    fun aTapTooShortToBeDeliberateIsNotAnAnchor() {
        val detector = BrakeAnchorDetector()

        detector.observe(true, 100.0, 0.0, start + 1_000, start)
        assertNull(detector.observe(false, 0.0, 0.0, start + 1_100, start))
    }

    @Test
    fun thePedalPercentStandsInWhenTheSwitchIsMissing() {
        val detector = BrakeAnchorDetector()

        detector.observe(brakePressed = null, brakePercent = 60.0, speedKph = 0.0, atMillis = start + 1_000, startedAtMillis = start)
        val anchor = detector.observe(brakePressed = null, brakePercent = 0.0, speedKph = 0.0, atMillis = start + 2_000, startedAtMillis = start)

        assertEquals(start + 2_000, anchor?.atMillis)
    }

    @Test
    fun aReadingWithoutEitherBrakeChannelChangesNothing() {
        val detector = BrakeAnchorDetector()

        assertNull(detector.observe(null, null, 0.0, start + 1_000, start))
        assertNull(detector.observe(null, null, 0.0, start + 2_000, start))
    }

    @Test
    fun theCarMovingClosesTheWindowForGood() {
        val detector = BrakeAnchorDetector()
        detector.observe(true, 100.0, 0.0, start + 1_000, start)
        detector.observe(true, 100.0, 20.0, start + 1_200, start)

        assertNull(detector.observe(false, 0.0, 20.0, start + 1_400, start))
    }

    @Test
    fun aPressAfterTheArmWindowIsNotAnAnchor() {
        val detector = BrakeAnchorDetector(armWindowMillis = 10_000L)
        val late = start + 60_000

        detector.observe(true, 100.0, 0.0, late, start)
        assertNull(detector.observe(false, 0.0, 0.0, late + 1_000, start))
    }

    @Test
    fun resetAllowsTheNextSessionToMarkAgain() {
        val detector = BrakeAnchorDetector()
        detector.observe(true, 100.0, 0.0, start + 1_000, start)
        detector.observe(false, 0.0, 0.0, start + 2_000, start)

        detector.reset()
        detector.observe(true, 100.0, 0.0, start + 10_000, start + 9_000)
        val anchor = detector.observe(false, 0.0, 0.0, start + 11_000, start + 9_000)

        assertEquals(start + 11_000, anchor?.atMillis)
    }
}
