package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * One moment, one sentence.
 *
 * The home screen and the foreground notification both render [DriveStatus], and these cases are the
 * ones where they used to disagree — most of all the recording-with-an-unconfirmed-car state, which the
 * notification called `주행 기록 중` and the badge called `연결 확인 중` on 2026-12-13 14:58.
 */
class DriveStatusTest {
    private fun recording(
        carLink: CarLinkEvent = CarLinkEvent(CarLinkStatus.UNKNOWN),
        pendingStopAtMillis: Long? = null,
    ): ControllerState = ControllerState(
        recorder = RecorderSnapshot(
            session = ActiveSession(
                id = "s",
                trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH),
                startedAtMillis = 0L,
                sampleCount = 12,
                distanceMeters = 340.0,
                durationMillis = 65_000L,
                speedKph = 42.0,
                bearingDegrees = 0.0,
                latitude = 37.5,
                longitude = 127.0,
            ),
        ),
        carLink = carLink,
        pendingStopAtMillis = pendingStopAtMillis,
        initialized = true,
    )

    @Test
    fun aConfirmedCarRecordsQuietly() {
        val status = DriveStatusRules.of(recording(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset", confidence = CarLinkConfidence.CONFIRMED)))
        assertEquals(DrivePhase.RECORDING, status.phase)
        assertEquals("주행 기록 중", status.headline)
        assertNull(status.detail)
        assertEquals("GRANDEUR", status.badge)
        assertEquals("RECORDING", status.phaseLabel)
        assertEquals(DriveTone.ACTIVE, status.tone)
    }

    @Test
    fun recordingWithAnUnconfirmedCarSaysBothThingsInOnePlace() {
        // The state the driver saw as the app contradicting itself. Both surfaces now read this object:
        // the shade's title is the card's state word, and the shade's suffix is the card's caption.
        val status = DriveStatusRules.of(recording())
        assertEquals(DrivePhase.RECORDING, status.phase)
        assertEquals("주행 기록 중", status.headline)
        assertEquals("차량 연결 확인 중 · 기록은 계속됩니다", status.detail)
        assertEquals("연결 확인 중", status.badge)
        assertEquals(DriveTone.PENDING, status.tone)
    }

    @Test
    fun theGraceWindowIsItsOwnState() {
        val status = DriveStatusRules.of(recording(CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "classic"), pendingStopAtMillis = 90_000L))
        assertEquals(DrivePhase.STOP_GRACE, status.phase)
        assertEquals("기록 종료 대기", status.headline)
        assertEquals("차량 연결이 끊겨 잠시 후 자동 종료합니다", status.detail)
        assertEquals(DriveTone.WARNING, status.tone)
    }

    @Test
    fun waitingForACarThatHasNotAnswered() {
        val status = DriveStatusRules.of(ControllerState(initialized = true))
        assertEquals(DrivePhase.WAITING_FOR_CAR, status.phase)
        assertEquals("차량 연결 확인 중", status.headline)
        assertEquals("연결 확인 중", status.badge)
    }

    @Test
    fun aPresenceCallbackShowsWhatIsBeingWaitedFor() {
        val status = DriveStatusRules.of(
            ControllerState(
                initialized = true,
                carLink = CarLinkEvent(CarLinkStatus.UNKNOWN, "GRANDEUR", "AA:BB", "presence", confidence = CarLinkConfidence.PRESUMED),
            ),
        )
        assertEquals(DrivePhase.WAITING_FOR_CAR, status.phase)
        assertEquals("차량 신호 감지", status.headline)
        assertEquals("차량 확인 중", status.badge)
    }

    @Test
    fun aGoneCarIsIdleAndSaysSo() {
        val status = DriveStatusRules.of(
            ControllerState(
                initialized = true,
                carLink = CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "classic"),
            ),
        )
        assertEquals(DrivePhase.IDLE, status.phase)
        assertEquals("주행 대기", status.headline)
        assertEquals("차량 연결 없음", status.badge)
        assertEquals("STANDBY", status.phaseLabel)
    }

    @Test
    fun aLinkedCarThatIsNotRecordingIsReady() {
        val status = DriveStatusRules.of(
            ControllerState(
                initialized = true,
                carLink = CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "acl", confidence = CarLinkConfidence.CONFIRMED),
            ),
        )
        assertEquals(DrivePhase.IDLE, status.phase)
        assertEquals("기록 대기", status.headline)
        assertEquals(DriveTone.ACTIVE, status.tone)
    }
}
