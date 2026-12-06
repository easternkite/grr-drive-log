package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GForceTest {
    @Test
    fun firstSampleHasNoLongitudinalLoadButKeepsTheBaseline() {
        val estimator = GForceEstimator()
        val first = estimator.sample(speedKph = 50.0, steeringAngleDeg = 0.0, atMillis = 1_000L)
        assertNull(first.longitudinalG)
        assertEquals(0.0, assertNotNull(first.lateralG), absoluteTolerance = 1e-6)
    }

    @Test
    fun acceleratingFromRestReadsAPositiveLongitudinalLoad() {
        val estimator = GForceEstimator()
        estimator.sample(speedKph = 0.0, steeringAngleDeg = 0.0, atMillis = 1_000L)
        // 0 → 36 km/h (10 m/s) in one second is about 1.02 g.
        val second = estimator.sample(speedKph = 36.0, steeringAngleDeg = 0.0, atMillis = 2_000L)
        val longitudinal = assertNotNull(second.longitudinalG)
        assertEquals(1.02, longitudinal, absoluteTolerance = 0.02)
    }

    @Test
    fun brakingFromSixtyReadsANegativeLongitudinalLoad() {
        val estimator = GForceEstimator()
        estimator.sample(speedKph = 60.0, steeringAngleDeg = 0.0, atMillis = 1_000L)
        // 60 → 30 km/h in one second is about -0.85 g.
        val second = estimator.sample(speedKph = 30.0, steeringAngleDeg = 0.0, atMillis = 2_000L)
        val longitudinal = assertNotNull(second.longitudinalG)
        assertEquals(-0.85, longitudinal, absoluteTolerance = 0.03)
    }

    @Test
    fun aGapLongerThanThreeSecondsDropsTheLongitudinalLoad() {
        val estimator = GForceEstimator()
        estimator.sample(speedKph = 10.0, steeringAngleDeg = 0.0, atMillis = 1_000L)
        val second = estimator.sample(speedKph = 60.0, steeringAngleDeg = null, atMillis = 9_000L)
        assertNull(second.longitudinalG)
        assertNull(second.lateralG)
    }

    @Test
    fun aRightTurnAtSixtyKphWithNinetyDegreesOfLockReadsAboutOneG() {
        val lateral = assertNotNull(
            lateralGFromSteering(speedKph = 60.0, steeringAngleDeg = 90.0),
        )
        assertEquals(1.08, lateral, absoluteTolerance = 0.05)
        val left = assertNotNull(lateralGFromSteering(speedKph = 60.0, steeringAngleDeg = -90.0))
        assertEquals(-lateral, left, absoluteTolerance = 1e-9)
    }

    @Test
    fun aSlowTurnProducesLittleLoadAndAParkedCarNone() {
        val slow = assertNotNull(lateralGFromSteering(speedKph = 20.0, steeringAngleDeg = 90.0))
        assertEquals(0.12, slow, absoluteTolerance = 0.02)
        val parked = assertNotNull(lateralGFromSteering(speedKph = 0.0, steeringAngleDeg = 200.0))
        assertEquals(0.0, parked, absoluteTolerance = 1e-9)
        assertNull(lateralGFromSteering(speedKph = null, steeringAngleDeg = 30.0))
        assertNull(lateralGFromSteering(speedKph = 50.0, steeringAngleDeg = null))
    }

    @Test
    fun loadTransferIsClampedToTheEstimatorRange() {
        val estimator = GForceEstimator()
        estimator.sample(speedKph = 0.0, steeringAngleDeg = 0.0, atMillis = 1_000L)
        val launch = estimator.sample(speedKph = 200.0, steeringAngleDeg = 0.0, atMillis = 1_500L)
        val longitudinal = assertNotNull(launch.longitudinalG)
        assertEquals(GForceEstimator.MAX_G, longitudinal, absoluteTolerance = 1e-9)

        val tight = assertNotNull(lateralGFromSteering(speedKph = 120.0, steeringAngleDeg = 180.0))
        assertEquals(GForceEstimator.MAX_G, tight, absoluteTolerance = 1e-9)
    }
}
