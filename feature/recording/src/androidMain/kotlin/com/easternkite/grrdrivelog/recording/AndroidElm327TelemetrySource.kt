package com.easternkite.grrdrivelog.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.easternkite.grrdrivelog.core.Elm327Protocol
import com.easternkite.grrdrivelog.core.Elm327ResponseFramer
import com.easternkite.grrdrivelog.core.HyundaiUdsTelemetry
import com.easternkite.grrdrivelog.core.ObdPid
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
 * [connect] resets the adapter, turns its echo and formatting off, selects ISO 15765-4 CAN and falls
 * back to protocol auto-detection if the selected bus is rejected. Each [poll] writes the standard
 * PID queries in turn and merges the answers; a PID the car does not expose is simply absent.
 *
 * Every conversation is serialized by [operationMutex] because the transport allows one outstanding
 * GATT operation at a time. Notifications are buffered in [incoming] by [readerJob] so a response can
 * never be written before its answer is being collected.
 */
public class AndroidElm327TelemetrySource(
    private val context: Context,
    private val bluetooth: BluetoothPlugin,
    private val scope: CoroutineScope,
) : ObdTelemetrySource {
    private val mutableStatus = MutableStateFlow(ObdStatus())
    override val status: StateFlow<ObdStatus> = mutableStatus.asStateFlow()

    private val framer = Elm327ResponseFramer()
    private val operationMutex = Mutex()

    private var connection: BluetoothConnection? = null
    private var readerJob: Job? = null
    private var incoming: Channel<String> = Channel(Channel.UNLIMITED)
    private var currentTxHeader: String? = null
    private var pollRound: Int = 0
    private var lastCoolantTempC: Double? = null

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
            pollRound = 0
            lastCoolantTempC = null
            mutableStatus.update {
                it.copy(
                    connection = ObdConnectionState.CONNECTED,
                    deviceName = runCatching { link.device.name }.getOrNull() ?: deviceId,
                    adapterIdentity = identity,
                    message = null,
                )
            }
        } catch (error: CancellationException) {
            closeLink()
            throw error
        } catch (error: Exception) {
            closeLink()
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
        var reading = ObdTelemetry()
        var answered = false

        // 1. Standard OBD-II segment: return to functional 7DF only when needed.
        try {
            ensureHeader(UdsProbePlan.STANDARD_HEADER, responder = null)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            markLinkLost(error)
            return null
        }

        val pollCoolant = pollRound % COOLANT_POLL_EVERY_N_ROUNDS == 0
        pollRound += 1
        val pids = if (pollCoolant) STANDARD_ALL_PIDS else STANDARD_FAST_PIDS
        for (pid in pids) {
            val response = try {
                request(pid.command, Elm327Gatt.PID_TIMEOUT_MILLIS)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                markLinkLost(error)
                return null
            }
            val value = response?.let { Elm327Protocol.parsePid(it, pid.command, pid) } ?: continue
            reading = reading.with(pid, value)
            if (pid == ObdPid.COOLANT_TEMP) lastCoolantTempC = value
            answered = true
        }
        if (pollCoolant && reading.coolantTempC == null) {
            lastCoolantTempC = null
        }

        // 2. Live UDS segment: pedal (7E0 -> 7E8), steering (7D4 -> 7DC), brake (7A0 -> 7A8).
        val accelPedalPercent = queryLiveUds(
            header = HyundaiUdsTelemetry.PEDAL_HEADER,
            responder = HyundaiUdsTelemetry.PEDAL_RESPONDER,
            command = HyundaiUdsTelemetry.PEDAL_COMMAND,
            decode = HyundaiUdsTelemetry::acceleratorPercent,
        )
        if (connection == null) return null

        val steeringAngleDeg = queryLiveUds(
            header = HyundaiUdsTelemetry.STEERING_HEADER,
            responder = HyundaiUdsTelemetry.STEERING_RESPONDER,
            command = HyundaiUdsTelemetry.STEERING_COMMAND,
            decode = HyundaiUdsTelemetry::steeringAngleDeg,
        )
        if (connection == null) return null

        val brakePressed = queryLiveUds(
            header = HyundaiUdsTelemetry.BRAKE_HEADER,
            responder = HyundaiUdsTelemetry.BRAKE_RESPONDER,
            command = HyundaiUdsTelemetry.BRAKE_COMMAND,
            decode = HyundaiUdsTelemetry::brakePressed,
        )
        if (connection == null) return null

        if (accelPedalPercent != null || steeringAngleDeg != null || brakePressed != null) {
            answered = true
        }

        val result = if (answered) {
            ObdTelemetry(
                rpm = reading.rpm,
                speedKph = reading.speedKph,
                throttlePct = reading.throttlePct,
                coolantTempC = if (pollCoolant) reading.coolantTempC else lastCoolantTempC,
                engineLoadPct = reading.engineLoadPct,
                steeringAngleDeg = steeringAngleDeg,
                accelPedalPercent = accelPedalPercent,
                brakePressed = brakePressed,
            )
        } else {
            null
        }
        mutableStatus.update {
            it.copy(
                telemetry = result,
                readingAtMillis = if (result != null) System.currentTimeMillis() else 0L,
            )
        }
        return result
    }

    private suspend fun ensureHeader(header: String, responder: String?) {
        if (currentTxHeader == header) return
        request(UdsProbeProtocol.headerSwitchCommand(header), SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        val filterCommand = responder?.let(UdsProbeProtocol::receiveFilterCommand)
            ?: UdsProbeProtocol.AUTO_RECEIVE_ADDRESS_COMMAND
        request(filterCommand, SETUP_TIMEOUT_MILLIS, tolerateTimeout = true)
        currentTxHeader = header
    }

    private suspend fun <T> queryLiveUds(
        header: String,
        responder: String,
        command: String,
        decode: (String) -> T?,
    ): T? {
        val response = try {
            ensureHeader(header, responder)
            request(command, LIVE_UDS_TIMEOUT_MILLIS, tolerateTimeout = true)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            markLinkLost(error)
            return null
        } ?: return null
        return runCatching { decode(response) }.getOrNull()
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
            }
        }
    }

    override suspend fun disconnect() {
        closeLink()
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
        pollRound = 0
        lastCoolantTempC = null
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

    private companion object {
        val STANDARD_FAST_PIDS: List<ObdPid> = listOf(
            ObdPid.ENGINE_RPM,
            ObdPid.VEHICLE_SPEED,
            ObdPid.THROTTLE,
            ObdPid.ENGINE_LOAD,
        )

        val STANDARD_ALL_PIDS: List<ObdPid> = listOf(
            ObdPid.ENGINE_RPM,
            ObdPid.VEHICLE_SPEED,
            ObdPid.THROTTLE,
            ObdPid.ENGINE_LOAD,
            ObdPid.COOLANT_TEMP,
        )

        const val SUPPORTED_PIDS_COMMAND: String = "0100"
        const val SETTLE_MILLIS: Long = 250L
        const val SUBSCRIPTION_SETTLE_MILLIS: Long = 250L
        const val SETUP_TIMEOUT_MILLIS: Long = 1_000L
        const val LIVE_UDS_TIMEOUT_MILLIS: Long = 400L
        const val COOLANT_POLL_EVERY_N_ROUNDS: Int = 10
        const val PROBE_SETTLE_MILLIS: Long = 400L
        const val PROTOCOL_SEARCH_TIMEOUT_MILLIS: Long = 3_000L
        const val MAX_11_BIT_CAN_ID: Long = 0x7FFL
        const val MAX_29_BIT_CAN_ID: Long = 0x1FFFFFFFL
    }
}
