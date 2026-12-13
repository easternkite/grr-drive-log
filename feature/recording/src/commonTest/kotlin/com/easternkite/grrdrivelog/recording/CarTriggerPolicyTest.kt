package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CarTriggerPolicyTest {
    private val settings = RecorderSettings(
        autoStartOnCarBluetooth = true,
        autoStopOnCarDisconnect = true,
        stopGraceMillis = 45_000L,
        discardShorterThanMillis = 90_000L,
        discardShorterThanMeters = 500.0,
        selectedCarBluetoothAddress = "AA:BB",
        selectedCarBluetoothName = "GRANDEUR",
    )
    private val policy = CarTriggerPolicy { settings }

    private fun event(
        status: CarLinkStatus,
        name: String? = "GRANDEUR",
        address: String? = "AA:BB",
    ) = CarLinkEvent(status = status, deviceName = name, deviceAddress = address, source = "headset")

    @Test
    fun connectedCarStartsSessionWhenIdle() {
        val decision = policy.onCarLink(event(CarLinkStatus.CONNECTED), isRecording = false, nowMillis = 1_000L)
        val start = assertIs<TriggerDecision.StartSession>(decision)
        assertEquals(TriggerKind.CAR_BLUETOOTH, start.trigger)
        assertEquals("GRANDEUR", start.deviceName)
    }

    @Test
    fun connectedCarDoesNotStartTwice() {
        assertEquals(
            TriggerDecision.CancelScheduledStop,
            policy.onCarLink(event(CarLinkStatus.CONNECTED), isRecording = true, nowMillis = 1_000L),
        )
    }

    @Test
    fun unrelatedDeviceNeitherStartsNorSchedulesAStop() {
        assertEquals(
            TriggerDecision.None,
            policy.onCarLink(event(CarLinkStatus.CONNECTED, address = "AA:CC"), isRecording = false, nowMillis = 1_000L),
        )
        assertEquals(
            TriggerDecision.None,
            policy.onCarLink(event(CarLinkStatus.DISCONNECTED, address = "AA:CC"), isRecording = true, nowMillis = 1_000L),
        )
    }

    @Test
    fun noCarSelectionNeverStartsAutomatically() {
        val unselectedPolicy = CarTriggerPolicy { RecorderSettings() }
        assertEquals(
            TriggerDecision.None,
            unselectedPolicy.onCarLink(event(CarLinkStatus.CONNECTED), isRecording = false, nowMillis = 1_000L),
        )
    }

    @Test
    fun nameOnlySelectionMatchesCaseInsensitively() {
        val nameOnlyPolicy = CarTriggerPolicy {
            settings.copy(selectedCarBluetoothAddress = null, selectedCarBluetoothName = "Grandeur")
        }
        val decision = nameOnlyPolicy.onCarLink(
            event(CarLinkStatus.CONNECTED, name = "gRaNdEuR"),
            isRecording = false,
            nowMillis = 1_000L,
        )
        assertIs<TriggerDecision.StartSession>(decision)
    }

    @Test
    fun autoStartOffKeepsManualOnly() {
        val manualPolicy = CarTriggerPolicy { settings.copy(autoStartOnCarBluetooth = false) }
        assertEquals(
            TriggerDecision.None,
            manualPolicy.onCarLink(event(CarLinkStatus.CONNECTED), isRecording = false, nowMillis = 1_000L),
        )
    }

    @Test
    fun disconnectSchedulesStopAfterGrace() {
        val decision = policy.onCarLink(event(CarLinkStatus.DISCONNECTED), isRecording = true, nowMillis = 10_000L)
        val stop = assertIs<TriggerDecision.ScheduleStop>(decision)
        assertEquals(55_000L, stop.atMillis)
    }

    @Test
    fun disconnectDoesNothingWhenNotRecording() {
        assertEquals(
            TriggerDecision.None,
            policy.onCarLink(event(CarLinkStatus.DISCONNECTED), isRecording = false, nowMillis = 10_000L),
        )
    }

    @Test
    fun unknownStatusIsIgnored() {
        assertEquals(
            TriggerDecision.None,
            policy.onCarLink(event(CarLinkStatus.UNKNOWN), isRecording = true, nowMillis = 0L),
        )
    }

    @Test
    fun automaticSessionIsDiscardedWhenTooShortOrStationary() {
        val short = DriveStats(sampleCount = 4, durationMillis = 30_000L, distanceMeters = 2_000.0, maxSpeedKph = 40.0, averageSpeedKph = 20.0, movingDurationMillis = 30_000L)
        assertEquals(DiscardReason.TOO_SHORT, policy.discardReason(TriggerKind.CAR_BLUETOOTH, short))

        val parked = DriveStats(sampleCount = 200, durationMillis = 600_000L, distanceMeters = 120.0, maxSpeedKph = 3.0, averageSpeedKph = 0.7, movingDurationMillis = 0L)
        assertEquals(DiscardReason.TOO_LITTLE_MOVEMENT, policy.discardReason(TriggerKind.CAR_BLUETOOTH, parked))

        val realDrive = DriveStats(sampleCount = 400, durationMillis = 900_000L, distanceMeters = 12_000.0, maxSpeedKph = 92.0, averageSpeedKph = 48.0, movingDurationMillis = 800_000L)
        assertNull(policy.discardReason(TriggerKind.CAR_BLUETOOTH, realDrive))
    }

    @Test
    fun parkedSessionWithObdTelemetryIsKeptForAFewSeconds() {
        val parked = DriveStats(sampleCount = 40, durationMillis = 600_000L, distanceMeters = 0.0, maxSpeedKph = 0.0, averageSpeedKph = 0.0, movingDurationMillis = 0L)

        assertEquals(
            DiscardReason.TOO_LITTLE_MOVEMENT,
            policy.discardReason(TriggerKind.CAR_BLUETOOTH, parked),
        )
        assertNull(policy.discardReason(TriggerKind.CAR_BLUETOOTH, parked, hasObdTelemetry = true))
        assertEquals(
            DiscardReason.TOO_SHORT,
            policy.discardReason(TriggerKind.CAR_BLUETOOTH, parked.copy(durationMillis = 2_000L), hasObdTelemetry = true),
        )
    }

    @Test
    fun stationarySaveToggleKeepsAParkedSession() {
        val parkedPolicy = CarTriggerPolicy { settings.copy(saveStationarySessions = true) }
        val parked = DriveStats(sampleCount = 12, durationMillis = 8_000L, distanceMeters = 0.0, maxSpeedKph = 0.0, averageSpeedKph = 0.0, movingDurationMillis = 0L)

        assertNull(parkedPolicy.discardReason(TriggerKind.CAR_BLUETOOTH, parked))
        assertEquals(
            DiscardReason.TOO_SHORT,
            parkedPolicy.discardReason(TriggerKind.CAR_BLUETOOTH, parked.copy(durationMillis = 1_000L)),
        )
    }

    @Test
    fun manualSessionIsNeverDiscarded() {
        val empty = DriveStats.EMPTY
        assertNull(policy.discardReason(TriggerKind.MANUAL, empty))
    }

    @Test
    fun graceIsConfigurable() {
        val quick = CarTriggerPolicy { settings.copy(stopGraceMillis = 0L) }
        val decision = quick.onCarLink(event(CarLinkStatus.DISCONNECTED), isRecording = true, nowMillis = 7_000L)
        assertTrue(decision is TriggerDecision.ScheduleStop)
        assertEquals(7_000L, (decision as TriggerDecision.ScheduleStop).atMillis)
    }

    @Test
    fun aBellatelyConnectedCarCancelsTheGraceStop() {
        // The re-read of the real link is what saves a drive the events said had ended.
        assertEquals(TriggerDecision.CancelScheduledStop, policy.onGraceElapsed(stillConnected = true))
        // A host that cannot tell (a fake, or a refused profile query) leaves the stop to the events.
        assertEquals(TriggerDecision.None, policy.onGraceElapsed(stillConnected = null))
        assertEquals(TriggerDecision.None, policy.onGraceElapsed(stillConnected = false))
    }

    @Test
    fun theAdapterLinkAloneDoesNotStartADrive() {
        // The adapter stays linked while the car stands in the driveway; a session that began from that
        // would be a recording of a parked car every time the app opened beside it.
        val linked = event(CarLinkStatus.CONNECTED).copy(source = "obd_link", witness = CarWitness.OBD_LINK)

        assertEquals(
            TriggerDecision.None,
            policy.onCarLink(linked, isRecording = false, nowMillis = 1_000L),
        )
    }

    @Test
    fun theAdapterAnswerStillStartsADrive() {
        val answered = event(CarLinkStatus.CONNECTED).copy(source = "obd", witness = CarWitness.OBD)

        assertIs<TriggerDecision.StartSession>(policy.onCarLink(answered, isRecording = false, nowMillis = 1_000L))
    }

    @Test
    fun theAdapterLinkStillCancelsAGraceStop() {
        val linked = event(CarLinkStatus.CONNECTED).copy(source = "obd_link", witness = CarWitness.OBD_LINK)

        assertEquals(
            TriggerDecision.CancelScheduledStop,
            policy.onCarLink(linked, isRecording = true, nowMillis = 1_000L),
        )
    }
}
