package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.ObdTelemetry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MotionTimelineTest {
    private val start = 1_796_193_000_000L

    private fun reading(
        offsetMillis: Long,
        rpm: Double? = 800.0,
        speedKph: Double? = 0.0,
        steeringAngleDeg: Double? = null,
        accelPedalPercent: Double? = null,
        brakePercent: Double? = null,
    ) = TimedObdTelemetry(
        telemetry = ObdTelemetry(
            rpm = rpm,
            speedKph = speedKph,
            steeringAngleDeg = steeringAngleDeg,
            accelPedalPercent = accelPedalPercent,
            brakePercent = brakePercent,
        ),
        atMillis = start + offsetMillis,
    )

    @Test
    fun oneEntryPerReadingAtTheReadingsOwnInstant() {
        val timeline = MotionTimeline()

        assertTrue(timeline.record(reading(0, rpm = 780.0), start))
        assertTrue(timeline.record(reading(180, rpm = 1_450.0, speedKph = 12.0), start))

        assertEquals(listOf(0L, 180L), timeline.snapshot().map { it.offsetMillis })
        assertEquals(1_450.0, timeline.snapshot().last().rpm)
        assertEquals(12.0, timeline.snapshot().last().obdSpeedKph)
    }

    @Test
    fun aRepeatedAnswerIsNotRecordedTwice() {
        val timeline = MotionTimeline()
        val first = reading(100, rpm = 900.0)

        assertTrue(timeline.record(first, start))
        assertFalse(timeline.record(first, start), "the same answer must not stretch the timeline")
        assertFalse(timeline.record(reading(50, rpm = 950.0), start), "an older answer is dropped")

        assertEquals(1, timeline.size)
    }

    @Test
    fun theLateralAndLongitudinalLoadAreDerivedPerReading() {
        val timeline = MotionTimeline()
        timeline.record(reading(0, speedKph = 40.0, steeringAngleDeg = 60.0), start)
        timeline.record(reading(200, speedKph = 30.0, steeringAngleDeg = 60.0), start)

        val entries = timeline.snapshot()
        val first = entries[0]
        assertTrue((first.lateralG ?: 0.0) > 0.0, "a right turn reads positive: ${first.lateralG}")
        assertEquals(0.0, first.longitudinalG ?: 0.0)
        val second = entries[1]
        assertTrue((second.longitudinalG ?: 0.0) < 0.0, "slowing reads negative: ${second.longitudinalG}")
    }

    @Test
    fun aStationaryHoldRepeatsTheLastIdleRpmWithZeroSpeedAndPedal() {
        val timeline = MotionTimeline()
        timeline.record(reading(0, rpm = 640.0, speedKph = 0.0, accelPedalPercent = 4.0), start)

        assertTrue(timeline.hold(1_000))
        val hold = timeline.snapshot().last()
        assertEquals(1_000L, hold.offsetMillis)
        assertEquals(640.0, hold.rpm)
        assertEquals(0.0, hold.obdSpeedKph)
        assertEquals(0.0, hold.accelPedalPercent)
        assertEquals(true, hold.obdHold)
        // The timeline keeps reporting the stopped car, so the recorder keeps holding.
        assertEquals(0.0, timeline.lastSpeedKph())
    }

    @Test
    fun aHoldWithoutAMeasuredIdleRpmDoesNotInventOne() {
        val timeline = MotionTimeline()

        assertTrue(timeline.hold(500))

        assertNull(timeline.snapshot().single().rpm)
        assertEquals(true, timeline.snapshot().single().obdHold)
    }

    @Test
    fun theIdleRpmComesFromAStationaryReadingNotAMovingOne() {
        val timeline = MotionTimeline()
        timeline.record(reading(0, rpm = 2_300.0, speedKph = 60.0), start)
        timeline.record(reading(300, rpm = 700.0, speedKph = 0.4), start)
        timeline.record(reading(600, rpm = 2_500.0, speedKph = 70.0), start)

        assertEquals(700.0, timeline.idleRpm())
    }

    @Test
    fun resetForgetsTheSession() {
        val timeline = MotionTimeline()
        timeline.record(reading(0), start)
        timeline.hold(1_000)

        timeline.reset()

        assertEquals(0, timeline.size)
        assertNull(timeline.lastEntryOffset())
        assertNull(timeline.idleRpm())
    }

    @Test
    fun theTimelineStopsAtItsCapWithoutLosingTheEarlierEntries() {
        val timeline = MotionTimeline(maxEntries = 2)
        timeline.record(reading(0), start)
        timeline.record(reading(100), start)

        assertFalse(timeline.record(reading(200), start))
        assertEquals(listOf(0L, 100L), timeline.snapshot().map { it.offsetMillis })
    }
}
