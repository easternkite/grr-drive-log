package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The additive motion timeline, the stationary hold flag and the visual sync anchor. */
class DriveLogMotionCodecTest {
    private val start = 1_796_193_000_000L

    private fun log(
        motion: List<MotionSample> = emptyList(),
        anchor: SyncAnchor? = null,
        endedAtMillis: Long? = null,
        samples: List<DriveSample> = listOf(
            DriveSample(offsetMillis = 0, lat = 37.5665, lon = 126.9780, speedKph = 40.0),
            DriveSample(offsetMillis = 1_000, lat = 37.5670, lon = 126.9785, speedKph = 41.0),
        ),
    ): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261202T063000-4f2a",
            startedAtMillis = start,
            endedAtMillis = endedAtMillis,
            syncAnchor = anchor,
        ),
        samples = samples,
        motion = motion,
    )

    @Test
    fun aMotionTimelineRoundTripsWithItsShortKeys() {
        val original = log(
            motion = listOf(
                MotionSample(0, rpm = 780.0, obdSpeedKph = 0.0, lateralG = 0.0, longitudinalG = 0.0),
                MotionSample(180, rpm = 1_200.0, obdSpeedKph = 8.0, steeringAngleDeg = 12.5, accelPedalPercent = 14.0),
                MotionSample(360, rpm = 1_450.0, obdSpeedKph = 14.0, brakePercent = 0.0, lateralG = 0.03, longitudinalG = 0.11),
            ),
        )

        val text = DriveLogCodec.encode(original)
        assertTrue(text.contains("\"motion\":["), text)
        assertTrue(text.contains("\"okph\":8.0"), text)
        assertEquals(original, DriveLogCodec.decode(text))
    }

    @Test
    fun aLogWithoutAMotionTimelineKeepsTheOldShape() {
        val text = DriveLogCodec.encode(log())

        assertTrue(!text.contains("motion"), text)
        assertTrue(!text.contains("syncAnchor"), text)
        assertTrue(DriveLogCodec.decode(text).motion.isEmpty())
    }

    @Test
    fun aHoldEntryKeepsItsFlag() {
        val decoded = DriveLogCodec.decode(
            DriveLogCodec.encode(
                log(motion = listOf(MotionSample(1_000, rpm = 640.0, obdSpeedKph = 0.0, obdHold = true))),
            ),
        )

        assertEquals(true, decoded.motion.single().obdHold)
    }

    @Test
    fun aHoldFlagOnALocationSampleKeepsItsFlag() {
        val decoded = DriveLogCodec.decode(
            DriveLogCodec.encode(
                log(
                    samples = listOf(
                        DriveSample(offsetMillis = 0, lat = 37.5, lon = 127.0, obdSpeedKph = 0.0, obdHold = true),
                    ),
                ),
            ),
        )

        assertEquals(true, decoded.samples.single().obdHold)
    }

    @Test
    fun rejectsAnOutOfOrderMotionTimeline() {
        val error = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(motion = listOf(MotionSample(500), MotionSample(100))))
        }

        assertEquals(DriveLogFormatException.Reason.INVALID_SAMPLE_ORDER, error.reason)
    }

    @Test
    fun rejectsAMotionValueOutsideItsWindow() {
        val error = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(motion = listOf(MotionSample(0, rpm = -1.0))))
        }

        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, error.reason)
    }

    @Test
    fun aBrakeReleaseAnchorRoundTripsInsideTheSessionWindow() {
        val anchor = SyncAnchor(SyncAnchorKind.BRAKE_RELEASE, start + 4_200L)
        val decoded = DriveLogCodec.decode(DriveLogCodec.encode(log(anchor = anchor)))

        assertEquals(anchor, decoded.session.syncAnchor)
        assertEquals(SyncAnchorKind.BRAKE_RELEASE, decoded.session.syncAnchor?.kind)
    }

    @Test
    fun rejectsAnAnchorOutsideTheSessionWindow() {
        val before = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(anchor = SyncAnchor(SyncAnchorKind.BRAKE_RELEASE, start - 1L)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TIME_RANGE, before.reason)

        val after = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(
                log(
                    anchor = SyncAnchor(SyncAnchorKind.BRAKE_RELEASE, start + 3_001L),
                    endedAtMillis = start + 3_000L,
                ),
            )
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TIME_RANGE, after.reason)
    }

    @Test
    fun anOlderLogWithASampleThatHasNoHoldFlagStillLoads() {
        val text = """{"schemaVersion":1,"session":{"id":"x","startedAtMillis":$start},"samples":[{"t":0,"lat":37.5,"lon":127.0}]}"""

        val decoded = DriveLogCodec.decode(text)

        assertNull(decoded.samples.single().obdHold)
        assertTrue(decoded.motion.isEmpty())
    }
}
