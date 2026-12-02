package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import run.thespot.weft.live.LiveActivityPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the home screen renders. */
public data class ControllerState(
    public val recorder: RecorderSnapshot = RecorderSnapshot.Idle,
    public val carLink: CarLinkEvent = CarLinkEvent(CarLinkStatus.UNKNOWN),
    public val settings: RecorderSettings = RecorderSettings(),
    public val sessions: List<DriveLogSummary> = emptyList(),
    public val pendingStopAtMillis: Long? = null,
    public val message: String? = null,
    public val initialized: Boolean = false,
    public val carBluetoothDevices: List<BondedBluetoothDevice> = emptyList(),
    public val carBluetoothPermissionGranted: Boolean = true,
)

/**
 * Single orchestration point between the car link, the trigger policy, and the recorder.
 *
 * The Android app creates one instance per process and forwards Bluetooth events and start/stop
 * commands here; Compose observes [state]. Nothing in this class touches Android, so the automatic
 * start/stop behaviour is covered by host tests with a fake car-link flow and store.
 */
public class DriveSessionController(
    private val recorder: DriveRecorder,
    private val carLink: CarLinkSource,
    private val settingsStore: RecorderSettingsStore,
    private val store: DriveLogStore,
    private val scope: CoroutineScope,
    private val time: TimeSource,
    private val carBluetooth: CarBluetoothDeviceCatalog? = null,
    private val liveActivity: LiveActivityPlugin? = null,
) {
    private val mutableState = MutableStateFlow(ControllerState())
    public val state: StateFlow<ControllerState> = mutableState.asStateFlow()
    private val livePresenter = DriveLiveActivityPresenter(
        liveActivity = liveActivity,
        time = time,
        vehicleName = { mutableState.value.settings.vehicleName },
    )

    private var stopJob: Job? = null
    private var started = false

    /** Loads settings and stored sessions, then subscribes to the car link and recorder. */
    public fun start() {
        if (started) return
        started = true
        scope.launch {
            val loaded = settingsStore.load()
            mutableState.update { it.copy(settings = loaded, sessions = store.list(), initialized = true) }
            launch {
                recorder.snapshot.collect { snapshot ->
                    mutableState.update { it.copy(recorder = snapshot) }
                    livePresenter.onRecorderSnapshot(snapshot)
                }
            }
            launch { carLink.events.collect { event -> onCarLink(event) } }
            refreshCarBluetoothDevices()
        }
    }

    /** Starts a session on the user's command, whatever the car link says. */
    public fun startManual(): Boolean {
        if (recorder.isRecording) return false
        cancelPendingStop()
        return recorder.start(TriggerInfo(TriggerKind.MANUAL))
    }

    /** Ends the active session now. */
    public suspend fun stopRecording(): FinishedSession? {
        cancelPendingStop()
        val finished = recorder.stop()
        if (finished != null) livePresenter.onFinished(finished)
        refreshSessions()
        if (finished != null) {
            mutableState.update {
                it.copy(
                    message = when {
                        finished.saved -> "주행 로그를 저장했습니다 · ${finished.stats.sampleCount}개 지점"
                        finished.discardReason == DiscardReason.TOO_SHORT -> "너무 짧아 저장하지 않았습니다"
                        finished.discardReason == DiscardReason.TOO_LITTLE_MOVEMENT -> "이동 거리가 짧아 저장하지 않았습니다"
                        else -> null
                    },
                )
            }
        }
        return finished
    }

    public suspend fun updateSettings(transform: (RecorderSettings) -> RecorderSettings) {
        val updated = transform(mutableState.value.settings)
        settingsStore.save(updated)
        mutableState.update { it.copy(settings = updated) }
    }

    /** Refreshes the paired-device picker state when a catalog is available. */
    public fun refreshCarBluetoothDevices() {
        val catalog = carBluetooth ?: return
        val devices = catalog.bondedDevices()
        val permissionGranted = catalog.canReadBondedDevices()
        mutableState.update {
            it.copy(
                carBluetoothDevices = devices,
                carBluetoothPermissionGranted = permissionGranted,
            )
        }
    }

    /** Persists the selected car device, then refreshes the platform link and picker state. */
    public suspend fun selectCarBluetoothDevice(device: BondedBluetoothDevice?) {
        updateSettings { current ->
            current.copy(
                selectedCarBluetoothAddress = device?.address,
                selectedCarBluetoothName = device?.name,
                autoStartOnCarBluetooth = if (device == null) current.autoStartOnCarBluetooth else true,
            )
        }
        carBluetooth?.onCarSelectionChanged()
        refreshCarBluetoothDevices()
    }

    public suspend fun refreshSessions() {
        mutableState.update { it.copy(sessions = store.list()) }
    }

    public suspend fun deleteSession(id: String): Boolean {
        val removed = store.delete(id)
        refreshSessions()
        return removed
    }

    /** Raw JSON for sharing, or `null` when the session is gone. */
    public suspend fun exportJson(id: String): String? = store.readRaw(id)

    public fun clearMessage() {
        mutableState.update { it.copy(message = null) }
    }

    private fun onCarLink(event: CarLinkEvent) {
        mutableState.update { it.copy(carLink = event) }
        when (val decision = CarTriggerPolicy { mutableState.value.settings }
            .onCarLink(event, recorder.isRecording, time.nowMillis())) {
            is TriggerDecision.StartSession -> {
                if (recorder.start(TriggerInfo(decision.trigger, decision.deviceName, decision.deviceAddress))) {
                    mutableState.update { it.copy(message = "차량 블루투스 연결로 기록을 시작했습니다") }
                }
            }

            is TriggerDecision.ScheduleStop -> {
                mutableState.update { it.copy(pendingStopAtMillis = decision.atMillis) }
                val delayMillis = (decision.atMillis - time.nowMillis()).coerceAtLeast(0L)
                stopJob?.cancel()
                stopJob = scope.launch {
                    delay(delayMillis)
                    if (recorder.isRecording) {
                        stopRecording()
                    }
                }
            }

            TriggerDecision.CancelScheduledStop -> {
                cancelPendingStop()
                mutableState.update { it.copy(message = "차량 블루투스가 다시 연결되어 종료를 취소했습니다") }
            }

            TriggerDecision.None -> Unit
        }
    }

    private fun cancelPendingStop() {
        stopJob?.cancel()
        stopJob = null
        mutableState.update { it.copy(pendingStopAtMillis = null) }
    }
}
