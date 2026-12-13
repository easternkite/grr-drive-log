package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.TriggerKind

/** What the trigger policy wants the controller to do after a car-link change. */
public sealed interface TriggerDecision {
    /** Begin a session now. */
    public data class StartSession(val trigger: TriggerKind, val deviceName: String?, val deviceAddress: String?) : TriggerDecision

    /** End the session if the link stays down until [atMillis]. */
    public data class ScheduleStop(val atMillis: Long) : TriggerDecision

    /** The car came back before the grace period elapsed. */
    public data object CancelScheduledStop : TriggerDecision

    public data object None : TriggerDecision
}

/** Why a finished session was not kept. */
public enum class DiscardReason {
    TOO_SHORT,
    TOO_LITTLE_MOVEMENT,
}

/**
 * Automatic start/stop rules, kept free of coroutines and Android so every branch is unit-testable.
 *
 * Manual sessions are never discarded: the user pressed the button, so the file is kept even if the
 * car stayed in the parking lot. Automatic sessions are discarded because a Bluetooth hand-off on a
 * parked car is a false trigger, not a drive.
 */
public class CarTriggerPolicy(
    private val settings: () -> RecorderSettings,
) {
    public fun onCarLink(event: CarLinkEvent, isRecording: Boolean, nowMillis: Long): TriggerDecision {
        val current = settings()
        if (event.status != CarLinkStatus.UNKNOWN &&
            !current.matchesCarBluetoothDevice(event.deviceAddress, event.deviceName)
        ) {
            return TriggerDecision.None
        }
        return when (event.status) {
            CarLinkStatus.CONNECTED -> when {
                isRecording && current.autoStopOnCarDisconnect -> TriggerDecision.CancelScheduledStop
                // The adapter's link says the car is here, not that a drive began: the ELM327 keeps its
                // Bluetooth link while the car stands in the driveway, and starting a recording from that
                // would make every app launch beside a parked car a false session. A profile, the ACL, the
                // audio route or live adapter data still start one — those are the head unit being used.
                !isRecording && current.autoStartOnCarBluetooth && event.witness != CarWitness.OBD_LINK ->
                    TriggerDecision.StartSession(
                        trigger = TriggerKind.CAR_BLUETOOTH,
                        deviceName = event.deviceName,
                        deviceAddress = event.deviceAddress,
                    )

                else -> TriggerDecision.None
            }

            CarLinkStatus.DISCONNECTED ->
                if (isRecording && current.autoStopOnCarDisconnect) {
                    TriggerDecision.ScheduleStop(nowMillis + current.stopGraceMillis)
                } else {
                    TriggerDecision.None
                }

            CarLinkStatus.UNKNOWN -> TriggerDecision.None
        }
    }

    /**
     * The decision when the grace window has elapsed.
     *
     * [stillConnected] is the platform's re-read of the real link (`null` when it cannot tell): a link
     * that is actually up cancels the stop, because the event that scheduled it was wrong.
     */
    public fun onGraceElapsed(stillConnected: Boolean?): TriggerDecision =
        if (stillConnected == true) TriggerDecision.CancelScheduledStop else TriggerDecision.None

    /**
     * Returns why [stats] from an automatic session should be dropped, or `null` to keep it.
     *
     * A parked OBD or engine test is worth keeping: when the session carried OBD telemetry (or the
     * user turned on [RecorderSettings.saveStationarySessions]) the movement rule is skipped and
     * only a light [RecorderSettings.stationaryMinimumMillis] of recording is required, because the
     * user waited for a diagnostic answer rather than for a drive.
     */
    public fun discardReason(
        trigger: TriggerKind,
        stats: DriveStats,
        hasObdTelemetry: Boolean = false,
        settings: RecorderSettings = settings(),
    ): DiscardReason? {
        // A segment that continues a lost session is never dropped: the drive it belongs to was kept, and
        // discarding the continuation would leave the two files disagreeing about where the car went. Its
        // length rule would also be wrong — the segment starts mid-drive, so "too short" means a phone
        // that died again, which is a fact to keep, not a false trigger to throw away.
        if (trigger == TriggerKind.RESUME) return null
        if (trigger != TriggerKind.CAR_BLUETOOTH) return null
        val keepsStationary = hasObdTelemetry || settings.saveStationarySessions
        if (keepsStationary) {
            return if (stats.durationMillis < settings.stationaryMinimumMillis) DiscardReason.TOO_SHORT else null
        }
        if (stats.durationMillis < settings.discardShorterThanMillis) return DiscardReason.TOO_SHORT
        if (stats.distanceMeters < settings.discardShorterThanMeters) return DiscardReason.TOO_LITTLE_MOVEMENT
        return null
    }
}
