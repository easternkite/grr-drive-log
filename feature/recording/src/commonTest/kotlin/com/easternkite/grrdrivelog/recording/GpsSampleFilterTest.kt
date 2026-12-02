package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.test.Test
import kotlin.test.assertEquals

class GpsSampleFilterTest {
    private fun filter(
        maxPlausibleSpeedKph: Double = 100.0,
        maxJumpCheckGapMillis: Long = 30_000L,
    ) = GpsSampleFilter(
        maxAccuracyMeters = 50.0,
        maxPlausibleSpeedKph = maxPlausibleSpeedKph,
        maxJumpCheckGapMillis = maxJumpCheckGapMillis,
    )

    private fun sample(offsetMillis: Long, lat: Double, accuracyMeters: Double? = 3.0) = DriveSample(
        offsetMillis = offsetMillis,
        lat = lat,
        lon = 127.0,
        accuracyMeters = accuracyMeters,
    )

    @Test
    fun dropsLowAccuracyAndKeepsMissingAccuracy() {
        val filter = filter()

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY),
            filter.decide(sample(0, 37.5, 80.0), previous = null),
        )
        assertEquals(
            GpsSampleDecision.Keep,
            filter.decide(sample(1_000, 37.5, accuracyMeters = null), previous = null),
        )
        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(2_000, 37.5, 50.0), previous = null))
    }

    @Test
    fun dropsImplausibleJumpAndKeepsFollowingNormalFix() {
        val filter = filter()
        val previous = sample(0, 37.5)

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
            filter.decide(sample(1_000, 37.51), previous),
        )
        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(2_000, 37.5001), previous))
    }

    @Test
    fun keepsJumpAfterLongGap() {
        val filter = filter(maxPlausibleSpeedKph = 100.0)

        assertEquals(GpsSampleDecision.Keep, filter.decide(sample(0, 37.5), previous = null))
        assertEquals(
            GpsSampleDecision.Keep,
            filter.decide(sample(60_000, 37.518), previous = sample(0, 37.5)),
        )
    }

    @Test
    fun reanchorsAfterRepeatedJumps() {
        val filter = filter()
        val previous = sample(0, 37.5)

        for (offset in 1_000L..3_000L step 1_000L) {
            assertEquals(
                GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
                filter.decide(sample(offset, 37.51), previous),
            )
        }
        assertEquals(GpsSampleDecision.Reanchor, filter.decide(sample(4_000, 37.51), previous))
    }

    @Test
    fun resetClearsConsecutiveJumpCount() {
        val filter = filter()
        val previous = sample(0, 37.5)

        assertEquals(
            GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
            filter.decide(sample(1_000, 37.51), previous),
        )
        filter.reset()
        for (offset in 2_000L..4_000L step 1_000L) {
            assertEquals(
                GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP),
                filter.decide(sample(offset, 37.51), previous),
            )
        }
        assertEquals(GpsSampleDecision.Reanchor, filter.decide(sample(5_000, 37.51), previous))
    }
}
