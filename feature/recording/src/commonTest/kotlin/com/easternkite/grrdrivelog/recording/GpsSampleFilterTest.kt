package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.test.Test
import kotlin.test.assertEquals

class GpsSampleFilterTest {
    private fun filter(
        maxPlausibleSpeedKph: Double = 100.0,
        maxJumpCheckGapMillis: Long = 30_000L,
    ) = GpsSampleFilter(
        maxAccuracyMeters = 25.0,
        maxPlausibleSpeedKph = maxPlausibleSpeedKph,
        maxJumpCheckGapMillis = maxJumpCheckGapMillis,
        stationarySpeedKph = 1.8,
        stationaryDriftFloorMeters = 15.0,
    )

    private fun sample(
        offsetMillis: Long,
        lat: Double,
        accuracyMeters: Double? = 3.0,
        speedKph: Double? = null,
        obdSpeedKph: Double? = null,
    ) = DriveSample(
        offsetMillis = offsetMillis,
        lat = lat,
        lon = 127.0,
        speedKph = speedKph,
        accuracyMeters = accuracyMeters,
        obdSpeedKph = obdSpeedKph,
    )

    @Test
    fun dropsUnreportedAndCoarseAccuracy() {
        val filter = filter()

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(0, 37.5, 36.9), previous = null),
        )
        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(1_000, 37.5, accuracyMeters = null), previous = null),
        )
        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(2_000, 37.5, 25.1), previous = null),
        )
        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(3_000, 37.5, 25.0), previous = null))
    }

    @Test
    fun dropsImplausibleJumpAndKeepsFollowingNormalFix() {
        val filter = filter()
        val previous = sample(0, 37.5, speedKph = 40.0)

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
            filter.decide(sample(1_000, 37.51, speedKph = 40.0), previous),
        )
        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(2_000, 37.5001, speedKph = 40.0), previous))
    }

    @Test
    fun holdsJitterInsideTheAccuracyRadiusWhileTheReceiverReportsNoSpeed() {
        val filter = filter()
        val anchor = sample(0, 37.4798181, accuracyMeters = 17.5)

        // The real parked fix: 3.4 m away 10 s later, no speed reported, 18.9 m accuracy.
        assertEquals(
            GpsSampleDecision.Stationary,
            filter.decide(sample(9_651, 37.4798460, accuracyMeters = 18.9), anchor),
        )
    }

    @Test
    fun holdsJitterUnderTheDriftFloorEvenWithTightAccuracy() {
        val filter = filter()
        val anchor = sample(0, 37.5, accuracyMeters = 3.0, speedKph = 0.0)

        // 11 m inside a 3 m accuracy radius: the floor of 15 m still calls it drift.
        assertEquals(GpsSampleDecision.Stationary, filter.decide(sample(1_000, 37.5001, speedKph = 0.0), anchor))
    }

    @Test
    fun obdZeroHoldsTheTrackWhateverTheReceiverSays() {
        val filter = filter()
        val parked = sample(0, 37.5, speedKph = 0.0, obdSpeedKph = 0.0)

        // 44 m away and the receiver even claims 40 km/h, but the engine controller says parked.
        assertEquals(
            GpsSampleDecision.Stationary,
            filter.decide(sample(2_000, 37.5004, speedKph = 40.0, obdSpeedKph = 0.0), parked),
        )
    }

    @Test
    fun keepsMovementOutOfTheParkingSpot() {
        val filter = filter()
        val anchor = sample(0, 37.5, speedKph = 0.0)

        // A slow fix that leaves the drift radius is the car actually pulling away.
        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(10_000, 37.50027, speedKph = 0.0), anchor))
    }

    @Test
    fun keepsNormalDrivingFix() {
        val filter = filter()
        val previous = sample(0, 37.5, speedKph = 40.0)

        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(1_000, 37.50018, speedKph = 40.0), previous))
    }

    @Test
    fun keepsJumpAfterLongGap() {
        val filter = filter(maxPlausibleSpeedKph = 100.0)

        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(0, 37.5, speedKph = 40.0), previous = null))
        assertEquals(
            GpsSampleDecision.Keep,
            filter.decide(sample(60_000, 37.518, speedKph = 40.0), sample(0, 37.5, speedKph = 40.0)),
        )
    }

    @Test
    fun reanchorsAfterRepeatedJumps() {
        val filter = filter()
        val previous = sample(0, 37.5, speedKph = 40.0)

        for (offset in 1_000L..3_000L step 1_000L) {
            assertEquals(
                GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
                filter.decide(sample(offset, 37.51, speedKph = 40.0), previous),
            )
        }
        assertEquals(GpsSampleDecision.Reanchor, filter.decide(sample(4_000, 37.51, speedKph = 40.0), previous))
    }

    @Test
    fun resetClearsConsecutiveJumpCount() {
        val filter = filter()
        val previous = sample(0, 37.5, speedKph = 40.0)

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
            filter.decide(sample(1_000, 37.51, speedKph = 40.0), previous),
        )
        filter.reset()
        for (offset in 2_000L..4_000L step 1_000L) {
            assertEquals(
                GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
                filter.decide(sample(offset, 37.51, speedKph = 40.0), previous),
            )
        }
        assertEquals(GpsSampleDecision.Reanchor, filter.decide(sample(5_000, 37.51, speedKph = 40.0), previous))
    }

    @Test
    fun keepsACoarseFixAsAnApproximateAnchorWhileTheCarMoves() {
        val filter = filter()
        val previous = sample(0, 37.5, speedKph = 60.0)

        // A network fix under a tunnel: 90 m of accuracy at highway speed is a route point, not a hole.
        assertEquals(
            GpsSampleDecision.KeepApprox,
            filter.decide(sample(1_000, 37.5, accuracyMeters = 90.0, speedKph = 60.0), previous),
        )
        // The engine controller's speed is movement too, even when the fix carries no speed of its own.
        assertEquals(
            GpsSampleDecision.KeepApprox,
            filter.decide(sample(1_000, 37.5, accuracyMeters = 90.0, obdSpeedKph = 55.0), previous),
        )
    }

    @Test
    fun dropsACoarseFixBeyondTheBandOrWhileTheCarStands() {
        val filter = filter()

        // 250 m is not a position, whichever provider reported it.
        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(1_000, 37.5, accuracyMeters = 250.0, speedKph = 60.0), sample(0, 37.5, speedKph = 60.0)),
        )
        // A parked car keeps its track: a 90 m tower fix is the receiver being wrong, not a movement.
        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(1_000, 37.5, accuracyMeters = 90.0, speedKph = 0.0), sample(0, 37.5, speedKph = 0.0)),
        )
        // A slow crawl is not enough evidence to trust a coarse fix either.
        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(1_000, 37.5, accuracyMeters = 90.0, speedKph = 4.0), sample(0, 37.5, speedKph = 4.0)),
        )
        // The engine controller reporting zero wins outright, even with a fast GPS speed.
        assertEquals(
            GpsSampleDecision.Stationary,
            filter.decide(
                sample(1_000, 37.5, accuracyMeters = 90.0, speedKph = 30.0, obdSpeedKph = 0.0),
                sample(0, 37.5, speedKph = 30.0),
            ),
        )
    }
}
