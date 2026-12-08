package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.recording.SteeringAngleFilter.Companion.TIER_STEP_DEG
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The values below are consecutive `str` readings of the 2026-12-06 drive log
 * (`grr-drive-20261206T063354-c4a5`), one sample per second, with the speed that sample carried.
 */
class SteeringAngleFilterTest {
    private fun filter() = SteeringAngleFilter()

    private fun SteeringAngleFilter.run(
        readings: List<Pair<Double?, Double>>,
        course: (Int) -> Double? = { null },
    ): List<Double?> =
        readings.mapIndexed { index, (raw, speedKph) ->
            accept(rawDeg = raw, speedKph = speedKph, atMillis = index * 1_000L, courseDeg = course(index))
        }

    @Test
    fun unwrapsAPositiveTierOnAStraightHighway() {
        val filtered = filter().run(
            listOf(
                1.6 to 64.4,
                25.3 to 64.4,
                25.3 to 64.1,
                0.2 to 64.1,
            ),
        )

        // 25.3 is one 256-count tier above 1.6: the LSB came from a frame whose value was near -0.8.
        assertEquals(listOf(1.6, -0.3, -0.3, 0.2), filtered.map { it?.round() })
    }

    @Test
    fun unwrapsANegativeTierOnAStraightHighway() {
        val filtered = filter().run(
            listOf(
                -1.0 to 71.9,
                -25.3 to 71.9,
                -25.3 to 73.5,
                -1.4 to 73.5,
            ),
        )

        assertEquals(listOf(-1.0, 0.3, 0.3, -1.4), filtered.map { it?.round() })
    }

    @Test
    fun foldsTwoTiersAtHighwaySpeed() {
        // 49.8 sits two torn tiers above a straight-ahead wheel (the log's 1446 s stretch).
        val filtered = filter().run(
            listOf(
                -0.4 to 77.9,
                49.8 to 77.8,
                24.8 to 77.8,
            ),
        )

        assertEquals(listOf(-0.4, -1.4, -0.8), filtered.map { it?.round() })
    }

    @Test
    fun keepsATwoTierStepAtCitySpeed() {
        // A sharp turn at 25 km/h can move the wheel 51° in a second; only one torn tier is folded there.
        val filtered = filter().run(
            listOf(
                0.0 to 25.0,
                51.2 to 25.0,
            ),
        )

        assertEquals(listOf(0.0, 51.2), filtered)
    }

    @Test
    fun doesNotLetARealTierEntryBecomeTheNewBaseline() {
        // 1.1 → 24.9 at 21.7 km/h looked like a turn but the next 56 s of straight driving prove it
        // was a torn pair; without folding city-speed readings the baseline would stick a tier away.
        val filtered = filter().run(
            listOf(
                1.1 to 21.7,
                24.9 to 21.7,
                24.5 to 26.8,
                -0.9 to 35.1,
                -0.9 to 38.7,
                -1.4 to 41.8,
            ),
        )

        assertEquals(listOf(1.1, -0.7, -1.1, -0.9, -0.9, -1.4), filtered.map { it?.round() })
    }

    @Test
    fun holdsThroughAOneFrameAdapterMisread() {
        // 78.6 km/h straight: +0.3° → -487.4° → -487.4° → -1.4°.
        val filtered = filter().run(
            listOf(
                0.3 to 78.6,
                -487.4 to 78.6,
                -487.4 to 79.0,
                -1.4 to 78.1,
            ),
        )

        assertEquals(listOf(0.3, 0.3, 0.3, -1.4), filtered.map { it?.round() })
    }

    @Test
    fun keepsARealLowSpeedSwing() {
        // 5–10 km/h parking turn: the wheel sweeps hundreds of degrees between samples.
        val readings = listOf(
            -0.1 to 6.0,
            -156.3 to 6.3,
            -411.4 to 6.8,
            -154.2 to 9.3,
            -284.5 to 6.5,
        )

        assertEquals(readings.map { it.first }, filter().run(readings))
    }

    @Test
    fun keepsATierSizedStepAtParkingSpeed() {
        // -0.6° → 25.5° at 5 km/h is a real quarter turn of the wheel, not torn bytes.
        val filtered = filter().run(
            listOf(
                -0.6 to 5.1,
                25.5 to 5.1,
            ),
        )

        assertEquals(listOf(-0.6, 25.5), filtered)
    }

    @Test
    fun followsASustainedLargeMovementAfterThreeRejections() {
        // A real 100° step at 60 km/h cannot happen between two samples, but it must not be held forever.
        val filtered = filter().run(
            listOf(
                0.0 to 60.0,
                100.0 to 60.0,
                100.0 to 60.0,
                100.0 to 60.0,
                100.0 to 60.0,
            ),
        )

        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 100.0), filtered)
    }

    @Test
    fun trustsTheFirstReadingAfterAnAdapterGap() {
        val filter = filter()
        filter.accept(rawDeg = 0.0, speedKph = 80.0, atMillis = 0L)

        val afterGap = filter.accept(rawDeg = 100.0, speedKph = 80.0, atMillis = 6_000L)

        assertEquals(100.0, afterGap)
    }

    @Test
    fun aMissingReadingKeepsTheTrustedAngle() {
        val filter = filter()
        filter.accept(rawDeg = 0.5, speedKph = 60.0, atMillis = 0L)

        assertNull(filter.accept(rawDeg = null, speedKph = 60.0, atMillis = 1_000L))
        // The next tier step is still measured against that trusted 0.5°.
        assertEquals(-0.1, filter.accept(rawDeg = 25.5, speedKph = 60.0, atMillis = 2_000L)!!.round())
    }

    @Test
    fun resetForgetsThePreviousSession() {
        val filter = filter()
        filter.accept(rawDeg = 0.0, speedKph = 80.0, atMillis = 0L)
        filter.accept(rawDeg = -400.0, speedKph = 80.0, atMillis = 1_000L)

        filter.reset()

        assertEquals(25.3, filter.accept(rawDeg = 25.3, speedKph = 80.0, atMillis = 2_000L))
    }

    @Test
    fun releasesAFoldWhenTheTrustedAngleIsTheStaleOne() {
        // 27° adopted while parking, then a straight 30 km/h stretch: the honest 1.6° readings are one
        // tier below the stale angle and would fold onto it for as long as the drive lasts.
        val readings = listOf(
            27.0 to 30.0,
            27.0 to 30.0,
            1.6 to 30.0,
            1.6 to 30.0,
            1.6 to 30.0,
            1.6 to 30.0,
        )

        val filtered = filter().run(readings) { 90.0 }

        assertEquals(listOf(27.0, 27.0, 27.2, 1.6, 1.6, 1.6), filtered.map { it?.round() })
    }

    @Test
    fun withoutACourseTheStaleAngleStillSticks() {
        // The same readings with no course keep the old behaviour: nothing in the steering channel can
        // tell the stale angle from the torn pair it keeps folding onto.
        val readings = listOf(
            27.0 to 30.0,
            27.0 to 30.0,
            1.6 to 30.0,
            1.6 to 30.0,
            1.6 to 30.0,
        )

        val filtered = filter().run(readings)

        assertEquals(listOf(27.0, 27.0, 27.2, 27.2, 27.2), filtered.map { it?.round() })
    }

    @Test
    fun keepsFoldingATornPairTheCourseSupports() {
        // The wheel holds straight and the reading is a tier high: folding is the whole point, and the
        // course must not release it.
        val readings = listOf(
            0.2 to 79.0,
            25.8 to 79.0,
            25.8 to 79.0,
            0.4 to 79.0,
        )
        val course = listOf(200.0, 200.0, 200.4, 200.6)

        val filtered = filter().run(readings) { course[it] }

        assertEquals(listOf(0.2, 0.2, 0.2, 0.4), filtered.map { it?.round() })
    }

    @Test
    fun followsARealTierSizedMovementTheCourseConfirms() {
        // 26° at 60 km/h turns the car about 10°/s, so the course backs the reading, not the fold.
        val readings = listOf(
            0.2 to 60.0,
            25.8 to 60.0,
            25.8 to 60.0,
            26.0 to 60.0,
        )
        val course = listOf(90.0, 100.4, 110.8, 121.0)

        val filtered = filter().run(readings) { course[it] }

        assertEquals(listOf(0.2, 0.2, 0.2, 26.0), filtered.map { it?.round() })
    }

    @Test
    fun keepsFoldingATornReadingThatArrivesAfterTheGuardHasWarmedUp() {
        // The first four fixes are a real tier-sized turn the course confirms, so the guard releases and
        // its window fills with honest 25.8° readings. The last reading flips two tiers the other way
        // while the car keeps turning right: the earlier readings fit the course, the candidate does not.
        val readings = listOf(
            0.2 to 60.0,
            25.8 to 60.0,
            25.8 to 60.0,
            26.0 to 60.0,
            -25.4 to 60.0,
        )
        val course = listOf(90.0, 100.4, 110.8, 121.0, 131.2)

        val filtered = filter().run(readings) { course[it] }

        assertEquals(listOf(0.2, 0.2, 0.2, 26.0, 25.8), filtered.map { it?.round() })
    }

    @Test
    fun reachesTheCourseEvidenceSpanAtTheHalfSecondCadence() {
        // The recorder samples at 500 ms, where three fixes span only 1500 ms: the guard keeps enough
        // history to cover its 2000 ms instead of abstaining for the whole drive.
        val filter = filter()
        val readings = List(8) { index -> if (index == 0) 27.0 to 30.0 else 1.6 to 30.0 }

        val filtered = readings.mapIndexed { index, (raw, speedKph) ->
            filter.accept(rawDeg = raw, speedKph = speedKph, atMillis = index * 500L, courseDeg = 90.0)
        }

        assertEquals(listOf(27.0, 27.2, 27.2, 27.2, 1.6, 1.6, 1.6, 1.6), filtered.map { it?.round() })
    }

    @Test
    fun tierStepIsOneByteOfTheInt16Answer() {
        assertEquals(25.6, TIER_STEP_DEG)
        assertEquals(256 * 0.1, TIER_STEP_DEG)
    }

    private fun Double.round(): Double = kotlin.math.round(this * 10.0) / 10.0
}
