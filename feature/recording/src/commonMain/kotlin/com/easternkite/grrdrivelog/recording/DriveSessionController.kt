package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.UdsProbeReport
import com.easternkite.grrdrivelog.core.UdsProbeReportCodec
import com.easternkite.grrdrivelog.core.UdsProbeResult
import run.thespot.weft.live.LiveActivityPlugin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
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
    public val obd: ObdStatus = ObdStatus(),
    public val obdDevices: List<ObdAdapterDevice> = emptyList(),
    public val obdScanning: Boolean = false,
    public val obdPermissionGranted: Boolean = true,
    public val udsProbe: UdsProbeState = UdsProbeState(),
)

/** Progress and the last shareable diagnostic report. */
public data class UdsProbeState(
    public val running: Boolean = false,
    public val completed: Int = 0,
    /** Queries the last report counted as positive answers. */
    public val answered: Int = 0,
    public val total: Int = UdsProbePlan.queries.size,
    public val reportJson: String? = null,
    public val reportFileName: String? = null,
) {
    public val hasReport: Boolean get() = reportJson != null
}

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
    private val obd: ObdTelemetrySource? = null,
) {
    private val mutableState = MutableStateFlow(ControllerState())
    public val state: StateFlow<ControllerState> = mutableState.asStateFlow()
    private val livePresenter = DriveLiveActivityPresenter(
        liveActivity = liveActivity,
        time = time,
        vehicleName = { mutableState.value.settings.vehicleName },
    )

    private var stopJob: Job? = null
    private var obdScanJob: Job? = null
    private var obdPollJob: Job? = null
    private var udsProbeJob: Job? = null
    private var resumePollingAfterProbe = false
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
            obd?.let { source ->
                launch { source.status.collect { status -> mutableState.update { it.copy(obd = status) } } }
            }
            refreshCarBluetoothDevices()
            refreshObdPermission()
        }
    }

    /** Starts a session on the user's command, whatever the car link says. */
    public fun startManual(): Boolean {
        if (recorder.isRecording) return false
        cancelPendingStop()
        val started = recorder.start(TriggerInfo(TriggerKind.MANUAL))
        if (started) startObdPolling()
        return started
    }

    /** Ends the active session now. */
    public suspend fun stopRecording(): FinishedSession? {
        cancelPendingStop()
        // The probe owns the adapter link while it runs, and stopping releases that link.
        cancelUdsProbe()
        stopObdPolling()
        val finished = recorder.stop()
        if (finished != null) livePresenter.onFinished(finished)
        // Disconnecting hands the adapter back to other diagnostic apps on the phone.
        obd?.let { source -> runCatching { source.disconnect() } }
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

    /** Re-reads whether the app may scan for BLE peripherals. */
    public fun refreshObdPermission() {
        mutableState.update { it.copy(obdPermissionGranted = obd?.canScan() == true) }
    }

    /**
     * Collects nearby BLE peripherals for a few seconds. Every device is listed, because the
     * advertisement does not always name the vendor service; devices that do advertise `0xFFF0`
     * sort first and carry the picker's OBD badge.
     */
    public fun scanObdAdapters() {
        val source = obd ?: return
        if (!source.canScan()) {
            mutableState.update {
                it.copy(
                    obdPermissionGranted = false,
                    message = "블루투스 권한을 허용하면 OBD-II 어댑터를 찾을 수 있습니다",
                )
            }
            return
        }
        obdScanJob?.cancel()
        mutableState.update {
            it.copy(obdScanning = true, obdDevices = emptyList(), obdPermissionGranted = true)
        }
        obdScanJob = scope.launch {
            val found = linkedMapOf<String, ObdAdapterDevice>()
            try {
                withTimeoutOrNull(OBD_SCAN_DURATION_MILLIS) {
                    source.scan().collect { device ->
                        val known = found[device.id]
                        if (known == null || (device.rssi ?: Int.MIN_VALUE) >= (known.rssi ?: Int.MIN_VALUE)) {
                            found[device.id] = device
                        }
                        mutableState.update { it.copy(obdDevices = found.values.sortedWith(OBD_ADAPTER_ORDER)) }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(message = "OBD-II 어댑터 검색에 실패했습니다") }
            } finally {
                mutableState.update { it.copy(obdScanning = false) }
            }
        }
    }

    /** Persists the picked adapter and connects to it; clearing the pick closes the link. */
    public suspend fun selectObdAdapter(device: ObdAdapterDevice?) {
        cancelUdsProbe()
        updateSettings { current ->
            current.copy(
                selectedObdAdapterAddress = device?.id,
                selectedObdAdapterName = device?.name,
                obdTelemetryEnabled = if (device == null) current.obdTelemetryEnabled else true,
            )
        }
        obdScanJob?.cancel()
        obdScanJob = null
        mutableState.update { it.copy(obdDevices = emptyList(), obdScanning = false) }
        if (device == null) disconnectObdAdapter() else connectObdAdapter()
    }

    /** Opens the selected adapter, configures it, and reads one round so the user sees it works. */
    public suspend fun connectObdAdapter() {
        val source = obd ?: return
        cancelUdsProbe()
        val address = mutableState.value.settings.selectedObdAdapterAddress?.takeIf { it.isNotBlank() }
        if (address == null) {
            mutableState.update { it.copy(message = "OBD-II 어댑터를 먼저 선택하세요") }
            return
        }
        stopObdPolling()
        try {
            source.connect(address)
            val reading = source.poll()
            val identity = source.status.value.adapterIdentity?.takeIf { it.isNotBlank() } ?: "ELM327"
            mutableState.update {
                it.copy(
                    obd = source.status.value,
                    message = if (reading == null) {
                        "$identity 연결됨 · 차량 응답 없음"
                    } else {
                        "$identity 연결됨 · 실시간 데이터 수신 중"
                    },
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.update {
                it.copy(obd = source.status.value, message = "OBD-II 어댑터에 연결하지 못했습니다")
            }
        }
    }

    /** Closes the adapter link and stops polling, so another diagnostic app can take it. */
    public suspend fun disconnectObdAdapter() {
        cancelUdsProbe()
        stopObdPolling()
        val source = obd ?: return
        runCatching { source.disconnect() }
        mutableState.update { it.copy(obd = source.status.value) }
    }

    /** Turns telemetry on or off; turning it off also releases the adapter. */
    public suspend fun setObdTelemetryEnabled(enabled: Boolean) {
        updateSettings { it.copy(obdTelemetryEnabled = enabled) }
        if (!enabled) disconnectObdAdapter()
    }

    /** Runs a read-only ECU probe without changing the active recording. */
    public fun runUdsProbe() {
        val source = obd ?: return
        if (mutableState.value.udsProbe.running || udsProbeJob?.isActive == true) return
        udsProbeJob = scope.launch {
            if (mutableState.value.udsProbe.running) return@launch
            val wasRecording = recorder.isRecording
            val previousProbe = mutableState.value.udsProbe
            var reportCreated = false
            resumePollingAfterProbe = wasRecording
            stopObdPolling()
            try {
                val address = mutableState.value.settings.selectedObdAdapterAddress
                    ?.takeIf(String::isNotBlank)
                if (address == null) {
                    mutableState.update { it.copy(message = "OBD-II 어댑터를 먼저 선택하세요") }
                    return@launch
                }
                if (!source.status.value.isConnected) source.connect(address)

                mutableState.update {
                    it.copy(
                        udsProbe = UdsProbeState(
                            running = true,
                            completed = 0,
                            total = UdsProbePlan.queries.size,
                        ),
                        message = "UDS 프로브를 시작합니다 · 읽기 전용 질의 ${UdsProbePlan.queries.size}건",
                    )
                }
                val results = source.probe(UdsProbePlan.queries) {
                    mutableState.update { current ->
                        current.copy(udsProbe = current.udsProbe.copy(completed = current.udsProbe.completed + 1))
                    }
                }
                val report = UdsProbeReport(
                    createdAtMillis = time.nowMillis(),
                    adapterIdentity = source.status.value.adapterIdentity,
                    vehicleName = mutableState.value.settings.vehicleName,
                    results = results,
                )
                val json = UdsProbeReportCodec.encode(report)
                mutableState.update {
                    it.copy(
                        udsProbe = UdsProbeState(
                            running = false,
                            completed = results.size,
                            answered = report.answeredCount,
                            total = results.size,
                            reportJson = json,
                            reportFileName = UdsProbeReportCodec.fileName(report.createdAtMillis),
                        ),
                        message = "UDS 프로브 완료 · 응답 ${report.answeredCount}건 / ${results.size}건",
                    )
                }
                reportCreated = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.update {
                    it.copy(message = "UDS 프로브가 중단됐습니다 · OBD-II 연결을 확인하세요")
                }
            } finally {
                mutableState.update { current ->
                    current.copy(
                        udsProbe = if (reportCreated) current.udsProbe.copy(running = false)
                        else previousProbe.copy(running = false),
                    )
                }
                if (resumePollingAfterProbe && recorder.isRecording) startObdPolling()
                resumePollingAfterProbe = false
                udsProbeJob = null
            }
        }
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
                    startObdPolling()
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

    /**
     * Connects the selected adapter if needed and polls it for as long as the session runs. A failure
     * only ends polling: the drive keeps recording, because telemetry is a bonus on top of the track.
     */
    private fun startObdPolling() {
        val source = obd ?: return
        val settings = mutableState.value.settings
        if (!settings.obdTelemetryEnabled) return
        val address = settings.selectedObdAdapterAddress?.takeIf { it.isNotBlank() } ?: return
        obdPollJob?.cancel()
        obdPollJob = scope.launch {
            try {
                if (!source.status.value.isConnected) source.connect(address)
                while (recorder.isRecording) {
                    source.poll()
                    delay(settings.obdPollIntervalMillis.coerceAtLeast(MIN_OBD_POLL_INTERVAL_MILLIS))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(obd = source.status.value, message = "OBD-II 데이터 수신이 중단됐습니다 · 주행 기록은 계속됩니다")
                }
            }
        }
    }

    private fun stopObdPolling() {
        obdPollJob?.cancel()
        obdPollJob = null
    }

    /**
     * Stops a running probe before the adapter link is opened, closed or released. The probe must not
     * resume polling on its way out: every caller here is about to own the link itself.
     */
    private fun cancelUdsProbe() {
        resumePollingAfterProbe = false
        val job = udsProbeJob ?: return
        udsProbeJob = null
        job.cancel()
        mutableState.update { it.copy(udsProbe = it.udsProbe.copy(running = false)) }
    }

    private fun cancelPendingStop() {
        stopJob?.cancel()
        stopJob = null
        mutableState.update { it.copy(pendingStopAtMillis = null) }
    }

    private companion object {
        /** How long the adapter picker listens before it stops the scan by itself. */
        const val OBD_SCAN_DURATION_MILLIS: Long = 12_000L

        /** A faster round than this would starve the adapter, which needs time between commands. */
        const val MIN_OBD_POLL_INTERVAL_MILLIS: Long = 300L

        /** Adapters that advertise the vendor service first, then the strongest signal. */
        val OBD_ADAPTER_ORDER: Comparator<ObdAdapterDevice> =
            compareByDescending<ObdAdapterDevice> { it.advertisesElm327Service }
                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                .thenBy { it.name ?: it.id }
    }
}
