package com.easternkite.grrdrivelog.recording

/**
 * The one state a driver is shown, derived once and read everywhere.
 *
 * Before this type the app had three screens of the same moment: the home card read the recorder
 * (`STANDBY` / `RECORDING`), the top-bar badge read the Bluetooth status (`연결 확인 중`), and the
 * foreground notification read the recorder again but wrote its own sentence (`주행 기록 중`). On
 * 2026-12-13 14:58 the phone showed `주행 기록 중` in the shade and `연결 확인 중` plus `STANDBY` in
 * the app, and both were true about different objects — a session that existed, a profile that had
 * never answered. The driver read that as the app disagreeing with itself, which is exactly what it
 * was.
 *
 * [DriveStatus] is the single derivation: [DriveStatusRules.of] turns a [ControllerState] into one
 * phase, one headline, one detail and one badge, and the notification and the home screen both render
 * *these* fields. A future sentence cannot drift between them without being changed in both places,
 * because there is only one place.
 */
public enum class DrivePhase {
    /** Nothing is being recorded and the car is not linked. */
    IDLE,

    /** Waiting for the car to be confirmed; a session may start on its own from here. */
    WAITING_FOR_CAR,

    /** A session is recording. */
    RECORDING,

    /** The car went away and the grace window is running before the session closes. */
    STOP_GRACE,
}

/** What colour family a status line belongs to, so both surfaces tone it the same way. */
public enum class DriveTone {
    /** Recording, or confirmed car link. */
    ACTIVE,

    /** Waiting, or a presumed link: nothing is wrong yet. */
    PENDING,

    /** The car is gone; the grace window is doing its work. */
    WARNING,
}

/** The single derivation of what the driver is being told, wherever they are looking. */
public data class DriveStatus(
    public val phase: DrivePhase,
    public val car: CarLinkStatus,
    public val confidence: CarLinkConfidence,
    public val deviceName: String?,
    /** The one sentence: the notification title and the home card's state word. */
    public val headline: String,
    /** A second line that explains the headline; the notification's suffix and the card's caption. */
    public val detail: String?,
    /** The short label the top-bar badge shows. */
    public val badge: String,
    public val tone: DriveTone,
) {
    /** True while the app is recording, whatever the car is doing. */
    public val isRecording: Boolean
        get() = phase == DrivePhase.RECORDING || phase == DrivePhase.STOP_GRACE

    /** The `RECORDING`/`STANDBY` word the home card shows above the numbers. */
    public val phaseLabel: String
        get() = if (isRecording) "RECORDING" else "STANDBY"
}

/** Derives [DriveStatus] from the controller state; pure, so every combination is unit-testable. */
public object DriveStatusRules {
    public fun of(state: ControllerState): DriveStatus {
        val car = state.carLink.status
        val confidence = state.carLink.confidence
        val deviceName = state.carLink.deviceName
        val recording = state.recorder.isRecording
        val grace = recording && state.pendingStopAtMillis != null

        val phase = when {
            grace -> DrivePhase.STOP_GRACE
            recording -> DrivePhase.RECORDING
            car == CarLinkStatus.CONNECTED -> DrivePhase.IDLE
            car == CarLinkStatus.DISCONNECTED -> DrivePhase.IDLE
            else -> DrivePhase.WAITING_FOR_CAR
        }

        val headline = when (phase) {
            DrivePhase.STOP_GRACE -> "기록 종료 대기"
            DrivePhase.RECORDING -> "주행 기록 중"
            DrivePhase.WAITING_FOR_CAR -> if (confidence == CarLinkConfidence.PRESUMED) {
                "차량 신호 감지"
            } else {
                "차량 연결 확인 중"
            }

            DrivePhase.IDLE -> if (car == CarLinkStatus.CONNECTED) "기록 대기" else "주행 대기"
        }

        val detail = when (phase) {
            DrivePhase.STOP_GRACE -> "차량 연결이 끊겨 잠시 후 자동 종료합니다"
            DrivePhase.RECORDING -> when {
                car == CarLinkStatus.CONNECTED -> null
                car == CarLinkStatus.DISCONNECTED -> "차량 연결 없음 · 기록은 계속됩니다"
                else -> "차량 연결 확인 중 · 기록은 계속됩니다"
            }

            DrivePhase.WAITING_FOR_CAR ->
                if (confidence == CarLinkConfidence.PRESUMED) "차량 연결을 확인하는 중입니다" else null

            DrivePhase.IDLE -> when (car) {
                CarLinkStatus.CONNECTED -> "차량이 연결되어 있습니다"
                CarLinkStatus.DISCONNECTED -> "차량 연결을 기다리는 중입니다"
                CarLinkStatus.UNKNOWN -> null
            }
        }

        val badge = when (car) {
            CarLinkStatus.CONNECTED -> deviceName ?: "차량 연결됨"
            CarLinkStatus.DISCONNECTED -> "차량 연결 없음"
            CarLinkStatus.UNKNOWN -> if (confidence == CarLinkConfidence.PRESUMED) "차량 확인 중" else "연결 확인 중"
        }

        val tone = when {
            phase == DrivePhase.STOP_GRACE -> DriveTone.WARNING
            phase == DrivePhase.RECORDING && car == CarLinkStatus.CONNECTED -> DriveTone.ACTIVE
            phase == DrivePhase.RECORDING -> DriveTone.PENDING
            car == CarLinkStatus.CONNECTED -> DriveTone.ACTIVE
            else -> DriveTone.PENDING
        }

        return DriveStatus(
            phase = phase,
            car = car,
            confidence = confidence,
            deviceName = deviceName,
            headline = headline,
            detail = detail,
            badge = badge,
            tone = tone,
        )
    }
}

/** The single derivation, read by the home screen and by the foreground service. */
public val ControllerState.drive: DriveStatus
    get() = DriveStatusRules.of(this)
