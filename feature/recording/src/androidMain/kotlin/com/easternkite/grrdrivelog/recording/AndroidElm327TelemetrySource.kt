package com.easternkite.grrdrivelog.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.easternkite.grrdrivelog.core.Elm327Protocol
import com.easternkite.grrdrivelog.core.GearSelector
import com.easternkite.grrdrivelog.core.Elm327ResponseFramer
import com.easternkite.grrdrivelog.core.HyundaiUdsTelemetry
import com.easternkite.grrdrivelog.core.ObdAdaptivePlanner
import com.easternkite.grrdrivelog.core.ObdPid
import com.easternkite.grrdrivelog.core.ObdPollPlan
import com.easternkite.grrdrivelog.core.ObdPollScheduler
import com.easternkite.grrdrivelog.core.ObdPollTick
import com.easternkite.grrdrivelog.core.ObdSlowPollGuard
import com.easternkite.grrdrivelog.core.ObdSlowPollOutcome
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.UdsProbeProtocol
import com.easternkite.grrdrivelog.core.UdsProbeQuery
import com.easternkite.grrdrivelog.core.UdsProbeResult
import com.easternkite.grrdrivelog.core.udsProbeSteps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import run.thespot.weft.bluetooth.BluetoothConnection
import run.thespot.weft.bluetooth.BluetoothException
import run.thespot.weft.bluetooth.BluetoothFailureReason
import run.thespot.weft.bluetooth.BluetoothPlugin
import run.thespot.weft.bluetooth.BluetoothScanFilter

/**
 * Reads OBD-II PIDs from a BLE ELM327 adapter over Weft's Bluetooth central.
 *
 * The adapter is a serial terminal behind two GATT characteristics: commands are written to
 * `0xFFF2` and answers arrive as notifications on `0xFFF1`, terminated by the `>` prompt. One
 * [connect] resets the adapter, turns its echo and formatting off, applies aggressive adaptive
 * timing and a 100 ms serial timeout, selects ISO 15765-4 CAN and falls back to protocol
 * auto-detection if the selected bus is rejected.
 *
 * Each [poll] runs one round of [ObdPollPlan]: the fast round is composed by [ObdAdaptivePlanner]
 * from the signals that are overdue (brake, steering and speed first, RPM and the pedal as the
 * command budget allows), and every third second a slow tick swaps in coolant, fuel, gear, load,
 * throttle and the transmission selector block (`7E1` `2201A0`, which is what prints `P`/`R`/`N`/`D3`). A round only sends `ATSH` when the controller really changes, so queries that share an
 * engine header cost one switch between them. A PID the car does not expose is simply absent — and
 * after a few silent rounds the planner stops paying for it every round — while the last value of
 * every other signal is carried into the reading so a short round never blanks the HUD. Each answer
 * is published as it arrives, so the needle moves with the round instead of after it.
 *
 * Every conversation is serialized by [operationMutex] because the transport allows one outstanding
 * GATT operation at a time. Notifications are buffered in [incoming] by [readerJob] so a response can
 * never be written before its answer is being collected.
 */
public class AndroidElm327TelemetrySource(
    private val context: Context,
    private val bluetooth: BluetoothPlugin,
    private val scope: CoroutineScope,
    /**
     * One line per link transition, for the session's black box.
     *
     * The adapter is the half of the pipeline that fails silently: a link that stays "connected" and
     * answers nothing produces no exception, so the trace of when it was opened, what it said, and when
     * it went quiet is the only evidence a later investigation has. The host wires this to the recorder's
     * `recordEvent`; a test passes nothing.
     */
    private val onDiag: (kind: String, detail: String?) -> Unit = { _, _ -> },
) : ObdTelemetrySource {
    private val mutableStatus = MutableStateFlow(ObdStatus())
    override val status: StateFlow<ObdStatus> = mutableStatus.asStateFlow()

    private val framer = Elm327ResponseFramer()
    private val operationMutex = Mutex()

    private var connection: BluetoothConnection? = null
    private var readerJob: Job? = null
    private var incoming: Channel<String> = Channel(Channel.UNLIMITED)
    private var currentTxHeader: String? = null
    private var currentResponder: String? = null
    private val pollScheduler = ObdPollScheduler()

    /**
     * Counts rounds that produced no reading at all.
     *
     * A dropped link usually throws and is reconnected by the controller's loop; a link that stays
     * connected and answers nothing throws nothing and is polled forever. This is the only place that
     * third state can be seen, so it is what turns it into a reconnect.
     */
    private val silenceGuard = ObdSilenceGuard()
    /** Composes each fast round from what is overdue; a signal that never answers is backed off. */
    private val planner = ObdAdaptivePlanner()
    /** Keeps the slow tick from re-asking a housekeeping PID the car does not answer. */
    private val slowGuard = ObdSlowPollGuard()
    private var lastFuelLevelPct: Double? = null
    private var lastGear: Int? = null
    private var lastGearSelector: GearSelector? = null
    private var lastCoolantTempC: Double? = null
    @Volatile
    private var reactiveExhaustPolling: Boolean = false
    private var reactiveRound: Int = 0
    private var reactiveMaintenanceStep: Int = 0
    /** Adapter rejected the `010C1` count hint three rounds running, so plain requests are used. */
    private var reactiveHintRejected: Boolean = false
    private var reactiveHintMisses: Int = 0
    private var lastSpeedKph: Double? = null
    private var lastThrottlePct: Double? = null
    private var lastEngineLoadPct: Double? = null
    private var lastSteeringAngleDeg: Double? = null
    private var lastBrakePressed: Boolean? = null
    private var lastBrakePercent: Double? = null
    private var lastAccelPedalPercent: Double? = null
    /** The adapter is in the short ATST of the virtual-exhaust mode. */
    private var reactiveAtstApplied: Boolean = false

    override fun canScan(): Boolean = hasScanPermission() && hasConnectPermission()

    override fun scan(): Flow<ObdAdapterDevice> =
        bluetooth.scan(BluetoothScanFilter()).map { device ->
            ObdAdapterDevice(
                id = device.id,
                name = device.name,
                rssi = device.rssi,
                advertisesElm327Service = device.advertisedServiceUuids.any { uuid ->
                    uuid.equals(Elm327Gatt.SERVICE_UUID, ignoreCase = true)
                },
            )
        }

    override suspend fun connect(deviceId: String) {
        disconnect()
        onDiag("obd:connect", deviceId)
        mutableStatus.update {
            it.copy(
                connection = ObdConnectionState.CONNECTING,
                telemetry = null,
                adapterIdentity = null,
                message = null,
            )
        }
        try {
            val link = bluetooth.connect(deviceId)
            connection = link
            val channel = Channel<String>(Channel.UNLIMITED)
            incoming = channel
            framer.reset()
            readerJob = scope.launch {
                try {
                    link.observe(Elm327Gatt.SERVICE_UUID, Elm327Gatt.NOTIFY_CHARACTERISTIC_UUID)
                        .collect { bytes -> channel.trySend(String(bytes, Charsets.UTF_8)) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    channel.close(error)
                } finally {
                    channel.close()
                }
            }
            // Give the notification subscription time to write its CCCD before the first command, so
            // the adapter's reset answer cannot arrive while nobody is listening.
            delay(SUBSCRIPTION_SETTLE_MILLIS)
            val identity = initialize()
            currentTxHeader = UdsProbePlan.STANDARD_HEADER
            currentResponder = null
            pollScheduler.reset()
            reactiveRound = 0
            reactiveMaintenanceStep = 0
            reactiveHintRejected = false
            reactiveHintMisses = 0
            clearCarriedReadings()
            mutableStatus.update {
                it.copy(
                    connection = ObdConnectionState.CONNECTED,
                    deviceName = runCatching { link.device.name }.getOrNull() ?: deviceId,
                    adapterIdentity = identity,
                    message = null,
                )
            }
            silenceGuard.reset()
            onDiag("obd:connected", identity ?: deviceId)
        } catch (error: CancellationException) {
            closeLink()
            throw error
        } catch (error: Exception) {
            closeLink()
            onDiag("obd:connect_fail", error.message ?: error::class.simpleName)
            mutableStatus.update {
                it.copy(
                    connection = ObdConnectionState.ERROR,
                    telemetry = null,
                    message = error.toKoreanMessage(),
                    readingAtMillis = 0L,
                )
            }
            throw error.toObdException()
        }
    }

    override suspend fun poll(): ObdTelemetry? {
        if (connection == null) return null
        val reading = if (reactiveExhaustPolling) pollReactiveRound() else pollLiveRound()
        // A round that answered nothing is not an error the round itself can raise. Two bounds (rounds
        // and time) must pass before the link is called dead, so a car whose buses are briefly asleep is
        // not torn down for it; then the link is closed on purpose and the controller's existing backoff
        // re-opens it, which is the reconnect that never happened on the 12/13 drive.
        val now = System.currentTimeMillis()
        when (silenceGuard.observe(answered = reading != null, atMillis = now)) {
            ObdSilenceVerdict.LINK_LOST -> {
                onDiag(
                    "obd:silent_lost",
                    "no answer for ${silenceGuard.silentMillis(now)} ms in " +
                        "${silenceGuard.consecutiveSilentRounds} rounds",
                )
                markLinkLost(ObdException(ObdFailureReason.NO_RESPONSE, "The adapter stopped answering."))
                silenceGuard.reset()
            }

            ObdSilenceVerdict.ALIVE, ObdSilenceVerdict.SILENT -> Unit
        }
        return reading
    }

    override fun setReactiveExhaustPolling(enabled: Boolean) {
        if (reactiveExhaustPolling == enabled) return
        reactiveExhaustPolling = enabled
        reactiveRound = 0
        reactiveMaintenanceStep = 0
        reactiveHintRejected = false
        reactiveHintMisses = 0
    }

    /**
     * One low-latency round for the virtual exhaust.
     *
     * The adapter stays pinned to the engine controller (`7E0`, answered from `7E8`) and reads RPM
     * every round with the throttle only every [REACTIVE_THROTTLE_EVERY_ROUNDS] rounds, so following
     * the pedal pays one short request instead of two. The trailing digit of `010C1`/`01111` is
     * ELM327's one-response count hint; the decoder is handed the exact string that was sent, so
     * [Elm327Protocol.parsePid] matches the `41 <pid>` answer as usual. Every
     * [REACTIVE_MAINTENANCE_EVERY_ROUNDS] rounds a single maintenance signal (speed, steering, pedal,
     * brake, load) is read in turn, and every field this round did not read repeats the last value, so
     * a 1 Hz drive sample keeps steering, brake and speed. While this mode is on, the adapter answers
     * with an 80 ms serial timeout instead of the 200 ms default, which trims the pause after every
     * missed request to the synth.
     */
    private suspend fun pollReactiveRound(): ObdTelemetry? {
        val maintenanceStep = if (reactiveRound % REACTIVE_MAINTENANCE_EVERY_ROUNDS == 0) {
            reactiveMaintenanceStep % REACTIVE_MAINTENANCE_STEPS
        } else {
            NO_MAINTENANCE_STEP
        }
        val includeThrottle = reactiveRound % REACTIVE_THROTTLE_EVERY_ROUNDS == 0
        reactiveRound = (reactiveRound + 1) % REACTIVE_ROUND_WRAP
        if (maintenanceStep != NO_MAINTENANCE_STEP) reactiveMaintenanceStep += 1

        var reading = ObdTelemetry()
        var answered = false
        try {
            ensureReactiveAtst()
            ensureHeader(HyundaiUdsTelemetry.PEDAL_HEADER, HyundaiUdsTelemetry.PEDAL_RESPONDER)
            val engineQueries = when {
                reactiveHintRejected && includeThrottle -> REACTIVE_ENGINE_QUERIES_PLAIN
                reactiveHintRejected -> REACTIVE_ENGINE_RPM_PLAIN
                includeThrottle -> REACTIVE_ENGINE_QUERIES
                else -> REACTIVE_ENGINE_RPM_ONLY
            }
            for (query in engineQueries) {
                val value = readPid(command = query.command, pid = query.pid) ?: continue
                reading = reading.with(query.pid, value)
                answered = true
            }
            if (!reactiveHintRejected) {
                // An adapter that does not understand the count hint would leave the synth stuck on
                // the last RPM, so fall back to the plain request after three unanswered rounds.
                reactiveHintMisses = if (reading.rpm == null) reactiveHintMisses + 1 else 0
                if (reactiveHintMisses >= HINT_MISS_LIMIT) {
                    reactiveHintRejected = true
                    reactiveHintMisses = 0
                }
            }
            when (maintenanceStep) {
                MAINTENANCE_SPEED -> {
                    ensureHeader(UdsProbePlan.STANDARD_HEADER, responder = null)
                    readPid(pid = ObdPid.VEHICLE_SPEED)?.let { value ->
                        lastSpeedKph = value
                        answered = true
                    }
                }

                MAINTENANCE_STEERING -> {
                    ensureHeader(HyundaiUdsTelemetry.STEERING_HEADER, HyundaiUdsTelemetry.STEERING_RESPONDER)
                    readUds(HyundaiUdsTelemetry.STEERING_COMMAND, HyundaiUdsTelemetry::steeringAngleDeg)
                        ?.let { value ->
                            lastSteeringAngleDeg = value
                            answered = true
                        }
                }

                MAINTENANCE_PEDAL -> {
                    ensureHeader(HyundaiUdsTelemetry.PEDAL_HEADER, HyundaiUdsTelemetry.PEDAL_RESPONDER)
                    readUds(HyundaiUdsTelemetry.PEDAL_COMMAND, HyundaiUdsTelemetry::acceleratorPercent)
                        ?.let { value ->
                            lastAccelPedalPercent = value
                            answered = true
                        }
                }

                MAINTENANCE_BRAKE -> {
                    ensureHeader(
                        HyundaiUdsTelemetry.BRAKE_STATUS_HEADER,
                        HyundaiUdsTelemetry.BRAKE_STATUS_RESPONDER,
                    )
                    readUds(HyundaiUdsTelemetry.BRAKE_STATUS_COMMAND, HyundaiUdsTelemetry::brakeReading)
                        ?.let { brake ->
                            lastBrakePressed = brake.pressed
                            lastBrakePercent = brake.pressurePercent
                            answered = true
                        }
                }

                MAINTENANCE_LOAD -> {
                    ensureHeader(HyundaiUdsTelemetry.PEDAL_HEADER, HyundaiUdsTelemetry.PEDAL_RESPONDER)
                    readPid(pid = ObdPid.ENGINE_LOAD)?.let { value ->
                        lastEngineLoadPct = value
                        answered = true
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            markLinkLost(error)
            return null
        }

        if (!answered) {
            // Nothing answered this round: keep the last reading while it is still fresh, and drop it
            // only when the adapter never produced a signal at all.
            if (!hasCarriedReading()) {
                mutableStatus.update { it.copy(telemetry = null, readingAtMillis = 0L) }
            }
            return null
        }
        val result = carriedReading().copy(
            rpm = reading.rpm,
            speedKph = reading.speedKph ?: lastSpeedKph,
            throttlePct = reading.throttlePct ?: lastThrottlePct,
            engineLoadPct = reading.engineLoadPct ?: lastEngineLoadPct,
            coolantTempC = lastCoolantTempC,
            steeringAngleDeg = lastSteeringAngleDeg,
            accelPedalPercent = lastAccelPedalPercent,
            brakePressed = lastBrakePressed,
            brakePercent = lastBrakePercent,
        )
        rememberReading(result)
        mutableStatus.update {
            it.copy(
                telemetry = result,
                readingAtMillis = System.currentTimeMillis(),
            )
        }
        return result
    }

    /** Reads one mode `01` PID, optionally with [command] carrying ELM327's response-count hint. */
    private suspend fun readPid(command: String = "", pid: ObdPid): Double? {
        val sentCommand = command.ifEmpty { pid.command }
        val response = request(sentCommand, REACTIVE_PID_TIMEOUT_MILLIS) ?: return null
        return Elm327Protocol.parsePid(response, sentCommand, pid)
    }

    /** Reads one live Hyundai UDS query and decodes it with [decode]. */
    private suspend fun <T> readUds(command: String, decode: (String) -> T?): T? {
        val response = request(command, LIVE_UDS_TIMEOUT_MILLIS) ?: return null
        return runCatching { decode(response) }.getOrNull()
    }

    /** The last values the adapter produced, so a round that skipped a signal does not blank it. */
    private fun carriedReading(): ObdTelemetry = ObdTelemetry(
        speedKph = lastSpeedKph,
        throttlePct = lastThrottlePct,
        coolantTempC = lastCoolantTempC,
        engineLoadPct = lastEngineLoadPct,
        steeringAngleDeg = lastSteeringAngleDeg,
        brakePressed = lastBrakePressed,
        brakePercent = lastBrakePercent,
        accelPedalPercent = lastAccelPedalPercent,
        fuelLevelPct = lastFuelLevelPct,
        gear = lastGear,
        gearSelector = lastGearSelector,
    )

    private fun hasCarriedReading(): Boolean = lastSpeedKph != null ||
        lastThrottlePct != null || lastSteeringAngleDeg != null || lastBrakePressed != null ||
        lastBrakePercent != null || lastAccelPedalPercent != null || lastEngineLoadPct != null ||
        lastFuelLevelPct != null || lastGear != null || lastGearSelector != null

    private fun rememberReading(telemetry: ObdTelemetry) {
        telemetry.speedKph?.let { lastSpeedKph = it }
        telemetry.throttlePct?.let { lastThrottlePct = it }
        telemetry.coolantTempC?.let { lastCoolantTempC = it }
        telemetry.engineLoadPct?.let { lastEngineLoadPct = it }
        telemetry.steeringAngleDeg?.let { lastSteeringAngleDeg = it }
        telemetry.brakePressed?.let { lastBrakePressed = it }
        telemetry.brakePercent?.let { lastBrakePercent = it }
        telemetry.accelPedalPercent?.let { lastAccelPedalPercent = it }
        telemetry.fuelLevelPct?.let { lastFuelLevelPct = it }
        telemetry.gear?.let { lastGear = it }
        telemetry.gearSelector?.let { lastGearSelector = it }
    }

    private fun clearCarriedReadings() {
        lastSpeedKph = null
        lastThrottlePct = null
        lastCoolantTempC = null
        lastEngineLoadPct = null
        lastSteeringAngleDeg = null
        lastBrakePressed = null
        lastBrakePercent = null
        lastAccelPedalPercent = null
        lastFuelLevelPct = null
        lastGear = null
        lastGearSelector = null
    }

    private suspend fun pollLiveRound(): ObdTelemetry? {
        val nowMillis = System.currentTimeMillis()
        val tick = pollScheduler.tick(nowMillis)
        // The fast round is composed from what is overdue inside a command budget, so the round stays
        // short enough for the HUD to feel it; the slow tick keeps its fixed housekeeping list.
        val fast = tick == ObdPollTick.FAST
        val requests = when (tick) {
            ObdPollTick.FAST -> planner.round(nowMillis, currentTxHeader, currentResponder)
            // Housekeeping PIDs that went unanswered wait out their backoff instead of costing the
            // round a serial timeout every three seconds (`01A4` on this car never answers).
            ObdPollTick.SLOW -> slowGuard.requests(nowMillis)
        }
        var fresh = ObdTelemetry()
        var answered = false

        try {
            restoreLiveSerialTimeout()
            for (step in ObdPollPlan.steps(requests, currentTxHeader, currentResponder)) {
                step.setup.forEach { command ->
                    request(command, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
                }
                if (step.setup.isNotEmpty()) {
                    currentTxHeader = step.request.header
                    currentResponder = step.request.responder
                }
                val response = request(step.request.wireCommand, LIVE_PID_TIMEOUT_MILLIS)
                val value = response?.let { answer -> ObdPollPlan.decode(step.request, answer) }
                val observedAtMillis = System.currentTimeMillis()
                if (fast) {
                    // A timeout counts as a miss too: the planner only backs a signal off when the
                    // round tells it the query went unanswered, whether or not a line came back.
                    planner.observe(step.request, answered = value != null, atMillis = observedAtMillis)
                } else {
                    slowGuard.observe(
                        step.request,
                        ObdSlowPollOutcome.of(step.request.command, response, answered = value != null),
                        atMillis = observedAtMillis,
                    )
                }
                if (value == null) continue
                fresh = fresh.merge(value)
                answered = true
                // Publish as each answer lands instead of at the end of the round: a value that came
                // back in the first commands is already worth showing, and waiting for the whole round
                // is exactly the half-beat the HUD was slow by.
                mutableStatus.update {
                    it.copy(
                        telemetry = carriedReading().merge(fresh),
                        readingAtMillis = System.currentTimeMillis(),
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            markLinkLost(error)
            return null
        }

        if (!answered) {
            // Nothing answered this round: keep the last reading while it is still fresh, and drop it
            // only when the adapter never produced a signal at all.
            if (!hasCarriedReading()) {
                mutableStatus.update { it.copy(telemetry = null, readingAtMillis = 0L) }
            }
            return null
        }
        val result = carriedReading().merge(fresh)
        rememberReading(result)
        mutableStatus.update {
            it.copy(
                telemetry = result,
                readingAtMillis = System.currentTimeMillis(),
            )
        }
        return result
    }

    /**
     * Addresses the adapter to [header] and its answer address [responder].
     *
     * The header and filter are tracked together: a switch of either costs its own command, while a
     * repeat of both costs nothing. `ATSH` is only sent when the header actually changes, which is
     * the whole point of grouping a round by controller.
     */
    private suspend fun ensureHeader(header: String, responder: String?) {
        if (currentTxHeader == header && currentResponder == responder) return
        if (currentTxHeader != header) {
            request(UdsProbeProtocol.headerSwitchCommand(header), SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        }
        request(ObdPollPlan.receiveFilterCommand(responder), SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        currentTxHeader = header
        currentResponder = responder
    }

    /**
     * Applies the short serial timeout of the virtual-exhaust mode once per connection.
     *
     * `ATST 14` is 20 × 4 ms = 80 ms against the live poller's 100 ms: long enough for a multi-frame
     * ABS answer to start, short enough that a missed request no longer stalls the synth.
     * [pollLiveRound] restores the live timeout when the mode ends.
     */
    private suspend fun ensureReactiveAtst() {
        if (reactiveAtstApplied) return
        request(FAST_SERIAL_TIMEOUT_COMMAND, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        reactiveAtstApplied = true
    }

    /** Returns the adapter to the live poll timeout after the reactive mode ends. */
    private suspend fun restoreLiveSerialTimeout() {
        if (!reactiveAtstApplied) return
        reactiveAtstApplied = false
        request(LIVE_SERIAL_TIMEOUT_COMMAND, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
    }

    override suspend fun probe(
        queries: List<UdsProbeQuery>,
        queryTimeoutMillis: Long,
        onResult: (UdsProbeResult) -> Unit,
    ): List<UdsProbeResult> {
        requireReadOnlyQueries(queries)
        return operationMutex.withLock {
            val results = mutableListOf<UdsProbeResult>()
            var restoreWalkCompleted = false
            try {
                // The controller cancels the poll job just before this call, and its last command can
                // still be travelling back over BLE. Wait it out and drop it, so the first probe
                // answer cannot be mistaken for the setup command's.
                delay(PROBE_SETTLE_MILLIS)
                discardPendingInput()
                // The walk deserves the adapter's full ECU wait; live polling runs the short one.
                requestLocked(PROBE_SERIAL_TIMEOUT_COMMAND, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
                udsProbeSteps(queries).forEach { step ->
                    val query = step.query
                    if (query == null) {
                        requestLocked(step.command, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
                    } else {
                        val startedAtMillis = System.currentTimeMillis()
                        val response = requestLocked(
                            command = query.command,
                            timeoutMillis = queryTimeoutMillis,
                            tolerateTimeout = true,
                        )
                        val elapsedMs = (System.currentTimeMillis() - startedAtMillis).coerceAtLeast(0L)
                        val answer = UdsProbeProtocol.answer(response ?: "", query.command)
                        val result = UdsProbeResult(
                            header = query.header,
                            command = query.command,
                            rawResponse = response ?: "",
                            isPositiveResponse = answer.isPositive,
                            elapsedMs = elapsedMs,
                            respondentHeader = answer.respondentHeader,
                            negativeResponseCode = answer.negativeResponseCode,
                        )
                        results += result
                        onResult(result)
                    }
                }
                restoreWalkCompleted = true
                results
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A dropped link used to leave the status at CONNECTED with a closed channel, so a
                // retry skipped connect() and failed forever. Report the loss like a poll failure.
                markLinkLost(error)
                throw error
            } finally {
                var restoreFailed = false
                if (!restoreWalkCompleted) {
                    withContext(NonCancellable) {
                        UdsProbeProtocol.restoreCommands.forEach { command ->
                            try {
                                requestLocked(command, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
                            } catch (_: Exception) {
                                restoreFailed = true
                                // The link may already be gone; still attempt the remaining restore commands.
                            }
                        }
                    }
                }
                // The probe always runs its restore walk back to 7DF; sync tracked header state.
                currentTxHeader = if (connection != null && !restoreFailed) UdsProbePlan.STANDARD_HEADER else null
                currentResponder = null
                // Hand the adapter back to live polling with the short timeout it runs with.
                if (!restoreFailed) {
                    withContext(NonCancellable) {
                        runCatching { requestLocked(LIVE_SERIAL_TIMEOUT_COMMAND, SETUP_TIMEOUT_MILLIS) }
                    }
                }
            }
        }
    }

    override suspend fun disconnect() {
        closeLink()
        onDiag("obd:disconnect", null)
        mutableStatus.update {
            it.copy(
                connection = ObdConnectionState.DISCONNECTED,
                telemetry = null,
                adapterIdentity = null,
                message = null,
                readingAtMillis = 0L,
            )
        }
    }

    private suspend fun initialize(): String? {
        // The adapter reboots on reset, so its identification can be late or missing entirely.
        val resetResponse = request("ATZ", Elm327Gatt.RESET_TIMEOUT_MILLIS, tolerateTimeout = true)
        delay(SETTLE_MILLIS)
        Elm327Protocol.initCommands.drop(1).forEach { command ->
            request(command, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        }
        val identity = resetResponse?.let(Elm327Protocol::parseAdapterIdentity)

        // A car that does not answer on the chosen 500 kbit/s CAN bus still needs auto-detection.
        val supported = request(SUPPORTED_PIDS_COMMAND, PROTOCOL_SEARCH_TIMEOUT_MILLIS, tolerateTimeout = true)
        if (supported == null || supported.isBlank()) {
            request(Elm327Protocol.AUTO_PROTOCOL_COMMAND, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
            delay(SETTLE_MILLIS)
            request(SUPPORTED_PIDS_COMMAND, PROTOCOL_SEARCH_TIMEOUT_MILLIS, tolerateTimeout = true)
        }
        return identity
    }

    /**
     * Writes one command and waits for its prompt. Returns `null` when the adapter did not answer in
     * time; a closed link surfaces as an [ObdException] so [poll] can report it once.
     */
    private suspend fun request(
        command: String,
        timeoutMillis: Long,
        tolerateTimeout: Boolean = true,
    ): String? = operationMutex.withLock {
        requestLocked(command, timeoutMillis, tolerateTimeout)
    }

    /** Writes one command while the caller holds [operationMutex]. */
    internal suspend fun requestLocked(
        command: String,
        timeoutMillis: Long,
        tolerateTimeout: Boolean = true,
    ): String? {
        val link = connection ?: throw ObdException(
            ObdFailureReason.NO_DEVICE_SELECTED,
            "No OBD-II adapter is connected.",
        )
        discardPendingInput()
        val payload = "$command\r".toByteArray(Charsets.US_ASCII)
        try {
            writeCommand(link, payload)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw ObdException(ObdFailureReason.CONNECTION_FAILED, "The adapter write failed.", error)
        }

        val response = try {
            withTimeoutOrNull(timeoutMillis) {
                var answer: String? = null
                while (answer == null) {
                    val chunk = incoming.receive()
                    answer = framer.feed(chunk).firstOrNull()
                }
                answer
            }
        } catch (error: ClosedReceiveChannelException) {
            throw ObdException(ObdFailureReason.CONNECTION_FAILED, "The adapter link closed.", error)
        }
        if (response == null && !tolerateTimeout) {
            throw ObdException(ObdFailureReason.NO_RESPONSE, "The adapter did not answer $command.")
        }
        return response
    }

    /**
     * Writes one command, acknowledging it when the adapter supports that. Cheap adapters expose only
     * write-without-response on `0xFFF2`, and their answers still arrive as notifications.
     */
    private suspend fun writeCommand(link: BluetoothConnection, payload: ByteArray) {
        try {
            link.write(
                Elm327Gatt.SERVICE_UUID,
                Elm327Gatt.WRITE_CHARACTERISTIC_UUID,
                payload,
                withResponse = true,
            )
        } catch (error: BluetoothException) {
            if (error.reason != BluetoothFailureReason.OPERATION_NOT_SUPPORTED) throw error
            link.write(
                Elm327Gatt.SERVICE_UUID,
                Elm327Gatt.WRITE_CHARACTERISTIC_UUID,
                payload,
                withResponse = false,
            )
        }
    }

    private fun discardPendingInput() {
        framer.reset()
        while (incoming.tryReceive().getOrNull() != null) {
            // A late answer to an earlier command must not be read as the answer to this one.
        }
    }

    private fun requireReadOnlyQueries(queries: List<UdsProbeQuery>) {
        queries.forEach { query ->
            val headerLengthIsValid = query.header.length == 3 || query.header.length == 8
            val headerValue = query.header.toLongOrNull(16)
            val headerIsHex = headerLengthIsValid && query.header.all { it.isHexDigit() } &&
                headerValue != null && when (query.header.length) {
                    3 -> headerValue <= MAX_11_BIT_CAN_ID
                    8 -> headerValue <= MAX_29_BIT_CAN_ID
                    else -> false
                }
            val commandIsReadOnlyHex = query.command.length >= 4 && query.command.length % 2 == 0 &&
                query.command.all { it.isHexDigit() } &&
                UdsProbeProtocol.expectedPositiveService(query.command) != null
            require(headerIsHex && commandIsReadOnlyHex) {
                "Probe accepts valid CAN headers and read-only mode 01, 21 and 22 requests only."
            }
        }
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || uppercaseChar() in 'A'..'F'

    private suspend fun markLinkLost(error: Exception) {
        closeLink()
        silenceGuard.reset()
        onDiag("obd:lost", error.message ?: error::class.simpleName)
        mutableStatus.update {
            it.copy(
                connection = ObdConnectionState.ERROR,
                telemetry = null,
                message = error.toKoreanMessage(),
                readingAtMillis = 0L,
            )
        }
    }

    /** Cancels the reader and closes the GATT link; the stack's own failure is not worth reporting. */
    private suspend fun closeLink() {
        val link = connection
        connection = null
        currentTxHeader = null
        currentResponder = null
        pollScheduler.reset()
        planner.reset()
        slowGuard.reset()
        reactiveRound = 0
        reactiveMaintenanceStep = 0
        reactiveAtstApplied = false
        clearCarriedReadings()
        readerJob?.cancel()
        readerJob = null
        incoming.close()
        incoming = Channel(Channel.UNLIMITED)
        framer.reset()
        if (link != null) {
            try {
                link.disconnect()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The stack may already have dropped the device; there is nothing left to close.
            }
        }
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun Exception.toObdException(): ObdException = when (this) {
        is ObdException -> this
        is BluetoothException -> ObdException(
            reason = when (reason) {
                run.thespot.weft.bluetooth.BluetoothFailureReason.PERMISSION_REQUIRED ->
                    ObdFailureReason.PERMISSION_REQUIRED
                run.thespot.weft.bluetooth.BluetoothFailureReason.BLUETOOTH_UNAVAILABLE,
                run.thespot.weft.bluetooth.BluetoothFailureReason.BLUETOOTH_DISABLED,
                run.thespot.weft.bluetooth.BluetoothFailureReason.PLATFORM_NOT_INITIALIZED,
                -> ObdFailureReason.BLUETOOTH_UNAVAILABLE
                else -> ObdFailureReason.CONNECTION_FAILED
            },
            message = message ?: "The Bluetooth adapter could not be opened.",
            cause = this,
        )
        else -> ObdException(ObdFailureReason.CONNECTION_FAILED, message ?: "The OBD-II link failed.", this)
    }

    private fun Exception.toKoreanMessage(): String = when (this) {
        is ObdException -> when (reason) {
            ObdFailureReason.PERMISSION_REQUIRED -> "블루투스 권한이 필요합니다"
            ObdFailureReason.BLUETOOTH_UNAVAILABLE -> "블루투스를 켠 뒤 다시 시도하세요"
            ObdFailureReason.NO_DEVICE_SELECTED -> "OBD-II 어댑터를 먼저 선택하세요"
            ObdFailureReason.NO_RESPONSE -> "어댑터가 응답하지 않습니다"
            ObdFailureReason.CONNECTION_FAILED -> "OBD-II 어댑터에 연결하지 못했습니다"
            ObdFailureReason.PLATFORM_NOT_INITIALIZED -> "블루투스가 준비되지 않았습니다"
        }
        is BluetoothException -> "OBD-II 어댑터에 연결하지 못했습니다"
        else -> "OBD-II 어댑터 연결 오류"
    }

    /** One mode `01` request whose command text may carry ELM327's response-count hint. */
    private data class ReactivePid(
        val command: String,
        val pid: ObdPid,
    )

    private companion object {
        /**
         * Engine signals the virtual exhaust follows, with ELM327's one-response count hint so the
         * adapter stops reading after the engine controller's single answer.
         */
        val REACTIVE_ENGINE_QUERIES: List<ReactivePid> = listOf(
            ReactivePid("010C1", ObdPid.ENGINE_RPM),
            ReactivePid("01111", ObdPid.THROTTLE),
        )

        /** Same engine signals without the count hint, for an adapter that rejects it. */
        val REACTIVE_ENGINE_QUERIES_PLAIN: List<ReactivePid> = listOf(
            ReactivePid(ObdPid.ENGINE_RPM.command, ObdPid.ENGINE_RPM),
            ReactivePid(ObdPid.THROTTLE.command, ObdPid.THROTTLE),
        )

        /** RPM alone, the fastest round the adapter can give the synth. */
        val REACTIVE_ENGINE_RPM_ONLY: List<ReactivePid> = listOf(
            ReactivePid("010C1", ObdPid.ENGINE_RPM),
        )

        /** RPM alone without the count hint. */
        val REACTIVE_ENGINE_RPM_PLAIN: List<ReactivePid> = listOf(
            ReactivePid(ObdPid.ENGINE_RPM.command, ObdPid.ENGINE_RPM),
        )

        const val HINT_MISS_LIMIT: Int = 3

        const val NO_MAINTENANCE_STEP: Int = -1
        const val MAINTENANCE_SPEED: Int = 0
        const val MAINTENANCE_STEERING: Int = 1
        const val MAINTENANCE_PEDAL: Int = 2
        const val MAINTENANCE_BRAKE: Int = 3
        const val MAINTENANCE_LOAD: Int = 4
        const val REACTIVE_MAINTENANCE_STEPS: Int = 5

        /**
         * One maintenance signal rides along every fourth reactive round, so RPM is refreshed at
         * least every ~120 ms while steering, brake, pedal, speed and load each refresh within ~2 s.
         */
        const val REACTIVE_MAINTENANCE_EVERY_ROUNDS: Int = 4
        const val REACTIVE_ROUND_WRAP: Int = 100_000

        /** Throttle is only the synth's gain input, so it rides every third RPM round. */
        const val REACTIVE_THROTTLE_EVERY_ROUNDS: Int = 3

        /** Millisecond budget for one mode `01` request inside a reactive round. */
        const val REACTIVE_PID_TIMEOUT_MILLIS: Long = 300L

        /** Millisecond budget for one live UDS query in the reactive cadence. */
        const val LIVE_UDS_TIMEOUT_MILLIS: Long = 400L

        /** Millisecond budget for one query of a live tick; the adapter's own ATST bounds the wait. */
        const val LIVE_PID_TIMEOUT_MILLIS: Long = 300L

        /** Adapter serial timeout for the reactive mode: 20 × 4 ms. */
        const val FAST_SERIAL_TIMEOUT_COMMAND: String = "ATST 14"

        /** Adapter serial timeout for live polling: 25 × 4 ms, applied at connect and after a probe. */
        const val LIVE_SERIAL_TIMEOUT_COMMAND: String = "ATST 19"

        /** Adapter default serial timeout: 50 × 4 ms, which a probe's slow controllers need. */
        const val PROBE_SERIAL_TIMEOUT_COMMAND: String = "ATST 32"

        const val SUPPORTED_PIDS_COMMAND: String = "0100"
        const val SETTLE_MILLIS: Long = 250L
        const val SUBSCRIPTION_SETTLE_MILLIS: Long = 250L
        const val SETUP_TIMEOUT_MILLIS: Long = 1_000L
        const val PROBE_SETTLE_MILLIS: Long = 400L
        const val PROTOCOL_SEARCH_TIMEOUT_MILLIS: Long = 3_000L
        const val MAX_11_BIT_CAN_ID: Long = 0x7FFL
        const val MAX_29_BIT_CAN_ID: Long = 0x1FFFFFFFL
    }
}
