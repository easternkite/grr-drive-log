package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Distance and heading across a coarse (`apx`) fix, on the sampled timeline the HUD renders from.
 *
 * The recorder keeps a coarse fix so a tunnel does not tear the route, but its accuracy is tens to
 * hundreds of metres: the node renderer measures a leg only between trusted fixes, so an approximate
 * point never adds distance and never supplies a bearing. The card reads the same log through
 * [OverlayTimelineSampler], which is where these rules live on the app side — before v0.2.24 it
 * accumulated every leg, so a tunnel added kilometres the car never drove and the progress bar jumped.
 */
class OverlayTimelineSamplerApproxTest {
    private fun log(vararg samples: DriveSample): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261211T090000-4c1d",
            startedAtMillis = 1_796_947_200_000L,
            endedAtMillis = 1_796_947_200_000L + (samples.lastOrNull()?.offsetMillis ?: 0L),
            vehicle = VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.MANUAL),
        ),
        samples = samples.toList(),
    )

    @Test
    fun aCoarseFixNeverAddsDistance() {
        // North along 127.0 in two equal legs, with a tunnel fix placed 4 km east in between.
        val a = DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000)
        val b = DriveSample(offsetMillis = 1_000L, lat = 37.5100, lon = 127.0000)
        val tunnel = DriveSample(offsetMillis = 2_000L, lat = 37.5100, lon = 127.0500, approx = true)
        val c = DriveSample(offsetMillis = 3_000L, lat = 37.5200, lon = 127.0000)

        val sampler = OverlayTimelineSampler(log(a, b, tunnel, c))

        // A coarse sample repeats the last trusted total instead of measuring a leg to itself.
        assertEquals(sampler.cumulativeMeters[1], sampler.cumulativeMeters[2], absoluteTolerance = 1e-9)
        // The trusted legs are still measured, including the one that spans the gap.
        val expected = haversineMeters(a.lat, a.lon, b.lat, b.lon) +
            haversineMeters(b.lat, b.lon, c.lat, c.lon)
        assertEquals(expected, sampler.cumulativeMeters[3], absoluteTolerance = 1e-6)
    }

    @Test
    fun aCoarseFixFreezesProgress() {
        val a = DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000)
        val b = DriveSample(offsetMillis = 1_000L, lat = 37.5100, lon = 127.0000)
        val tunnel = DriveSample(offsetMillis = 2_000L, lat = 37.5100, lon = 127.0500, approx = true)
        val c = DriveSample(offsetMillis = 3_000L, lat = 37.5200, lon = 127.0000)

        val sampler = OverlayTimelineSampler(log(a, b, tunnel, c))

        // Nothing else is claimed: the fraction of the route covered is the trusted distance covered,
        // so the bar holds while the car is in the tunnel instead of leaping to a guessed position.
        assertEquals(0f, sampler.sampleAt(0L).progress, absoluteTolerance = 1e-6f)
        assertEquals(0.5f, sampler.sampleAt(1_000L).progress, absoluteTolerance = 1e-6f)
        assertEquals(0.5f, sampler.sampleAt(2_000L).progress, absoluteTolerance = 1e-6f)
        assertEquals(1f, sampler.sampleAt(3_000L).progress, absoluteTolerance = 1e-6f)
    }

    @Test
    fun aCoarseFixHoldsTheLastBearing() {
        // Due east, a coarse fix placed far to the north-east, then east again. No sample carries a
        // reported bearing, so every one of them is derived — and the coarse one must not derive.
        val a = DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000)
        val b = DriveSample(offsetMillis = 1_000L, lat = 37.5000, lon = 127.0100)
        val tunnel = DriveSample(offsetMillis = 2_000L, lat = 37.5600, lon = 127.1000, approx = true)
        val c = DriveSample(offsetMillis = 3_000L, lat = 37.5000, lon = 127.0300)

        val sampler = OverlayTimelineSampler(log(a, b, tunnel, c))

        val atB = sampler.sampleAt(1_000L)
        // A due-east great-circle leg is a hair under 90° (the target sits on the same parallel), so
        // the assertion is about where the heading came from, not about its third digit.
        assertEquals(90.0, atB.headingDegrees!!, absoluteTolerance = 0.05)
        val atTunnel = sampler.sampleAt(2_000L)
        assertEquals(90.0, atTunnel.headingDegrees!!, absoluteTolerance = 0.05)
        // The last trusted fix behind the tunnel is still a leg the car really drove.
        val atC = sampler.sampleAt(3_000L)
        assertEquals(90.0, atC.headingDegrees!!, absoluteTolerance = 0.05)
    }

    @Test
    fun aLogWithoutCoarseFixesMeasuresEveryLeg() {
        // The regression guard for the ordinary log: `apx` is absent from nearly every recording, and
        // the change must not move a single metre of the distance it always reported.
        val a = DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000)
        val b = DriveSample(offsetMillis = 1_000L, lat = 37.5100, lon = 127.0000)
        val c = DriveSample(offsetMillis = 2_000L, lat = 37.5200, lon = 127.0100)

        val sampler = OverlayTimelineSampler(log(a, b, c))

        assertEquals(haversineMeters(a.lat, a.lon, b.lat, b.lon), sampler.cumulativeMeters[1], 1e-9)
        val total = haversineMeters(a.lat, a.lon, b.lat, b.lon) + haversineMeters(b.lat, b.lon, c.lat, c.lon)
        assertEquals(total, sampler.cumulativeMeters[2], 1e-9)
        assertTrue(sampler.sampleAt(1_500L).progress in 0f..1f)
    }
}
