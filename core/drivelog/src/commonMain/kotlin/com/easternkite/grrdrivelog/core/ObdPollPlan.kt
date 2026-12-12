package com.easternkite.grrdrivelog.core

/** A signal the live poller follows, which decides where a query goes and how its answer is read. */
public enum class ObdPollSignal {
    /** MDPS steering wheel angle (`7D4` `220101`). */
    STEERING,

    /** ABS brake switch and hydraulic pressure (`7D1` `22C101`). */
    BRAKE,

    /** Accelerator pedal position (`7E0` `014A`). */
    ACCEL_PEDAL,

    /** Engine speed (`010C`), read from the engine controller so it shares a header with the pedal. */
    RPM,

    /** Vehicle speed (`010D`). */
    SPEED,

    /** Coolant temperature (`0105`), slow tick. */
    COOLANT_TEMP,

    /** Fuel level (`012F`), slow tick. */
    FUEL_LEVEL,

    /** Transmission actual gear (`01A4`), slow tick. */
    GEAR,

    /**
     * Transmission selector position and gear from the TCM block (`7E1` `2201A0`), slow tick. The
     * `01A4` PID above is refused by the reference car, so this is the query that fills the gear chip
     * with `P`, `R`, `N`, `D1`–`D8` and `M1`–`M8`.
     */
    GEAR_SELECTOR,

    /** Calculated engine load (`0104`), slow tick: a gauge value, not a driver input. */
    ENGINE_LOAD,

    /** Throttle position (`0111`), slow tick; the pedal query carries the fast signal. */
    THROTTLE,
}

/**
 * One live query: the controller it is addressed to, the command text, and the signal it carries.
 *
 * [responses] is ELM327's response-count hint for a mode `01` request (`010C` + `1` → `010C1`), which
 * lets the adapter stop scanning the bus once the engine controller has answered. A UDS `21`/`22`
 * request must leave it `null`.
 */
public data class ObdPollRequest(
    public val header: String,
    public val responder: String?,
    public val command: String,
    public val signal: ObdPollSignal,
    public val pid: ObdPid? = null,
    public val responses: Int? = null,
) {
    /** Command text exactly as written to the adapter, count hint included. */
    public val wireCommand: String
        get() = responses?.let { Elm327Protocol.withResponseCount(command, it) } ?: command
}

/**
 * One query together with the address commands that must precede it.
 *
 * [setup] is empty while the previous query already addressed the same controller, which is what
 * keeps a round of queries that share an ECU header from paying `ATSH`/`ATCRA` twice.
 */
public class ObdPollStep(
    public val request: ObdPollRequest,
    public val setup: List<String>,
)

/**
 * The live poll plan of a Grandeur IG on one ELM327 adapter: the fast tick the driver feels, and the
 * slow tick of values that cannot change faster than a tank or a coolant loop.
 *
 * Fast tick (every poll round): steering, brake, pedal, RPM and speed. The five queries sit in three
 * header groups — `7D4` (MDPS), `7D1` (ABS) and `7E0` (engine, which answers `010C`/`010D`/`014A`) —
 * so a round is five requests and six address commands instead of a header switch pair per query.
 * Standard PIDs are written to the engine's physical header rather than the `7DF` broadcast, so they
 * ride along with the pedal query and need no group of their own.
 *
 * Slow tick ([ObdPollScheduler] cadence, 3 s): coolant, fuel, gear, engine load and throttle on the
 * `7DF` broadcast. These are the values that used to interrupt the fast signals: a missing `012F`,
 * `0104` or `01A4` answer costs the full serial timeout, and paying that once every three seconds is
 * what keeps the driver-facing round short.
 *
 * The transmission selector block (`7E1` `2201A0`) closes the slow tick because it is the only
 * physical-header query there: it rides one `ATSH`/`ATCRA` pair behind the broadcast group instead of
 * splitting the four `7DF` queries into two groups of their own. Its answer is the transmission
 * controller's whole 47-byte block, so [ObdSlowPollGuard] backs it off like any other slow query when
 * the controller stays silent.
 */
public object ObdPollPlan {
    /** Header every controller on the car answers a broadcast request from. */
    public const val BROADCAST_HEADER: String = "7DF"

    private const val ENGINE_HEADER: String = HyundaiUdsTelemetry.PEDAL_HEADER

    /** The five signals the HUD, the overlay and the virtual exhaust follow every round. */
    public val fast: List<ObdPollRequest> = listOf(
        ObdPollRequest(
            header = HyundaiUdsTelemetry.STEERING_HEADER,
            responder = HyundaiUdsTelemetry.STEERING_RESPONDER,
            command = HyundaiUdsTelemetry.STEERING_COMMAND,
            signal = ObdPollSignal.STEERING,
        ),
        ObdPollRequest(
            header = HyundaiUdsTelemetry.BRAKE_STATUS_HEADER,
            responder = HyundaiUdsTelemetry.BRAKE_STATUS_RESPONDER,
            command = HyundaiUdsTelemetry.BRAKE_STATUS_COMMAND,
            signal = ObdPollSignal.BRAKE,
        ),
        ObdPollRequest(
            header = ENGINE_HEADER,
            responder = HyundaiUdsTelemetry.PEDAL_RESPONDER,
            command = ObdPid.ENGINE_RPM.command,
            signal = ObdPollSignal.RPM,
            pid = ObdPid.ENGINE_RPM,
            responses = 1,
        ),
        ObdPollRequest(
            header = ENGINE_HEADER,
            responder = HyundaiUdsTelemetry.PEDAL_RESPONDER,
            command = ObdPid.VEHICLE_SPEED.command,
            signal = ObdPollSignal.SPEED,
            pid = ObdPid.VEHICLE_SPEED,
            responses = 1,
        ),
        ObdPollRequest(
            header = ENGINE_HEADER,
            responder = HyundaiUdsTelemetry.PEDAL_RESPONDER,
            command = HyundaiUdsTelemetry.PEDAL_COMMAND,
            signal = ObdPollSignal.ACCEL_PEDAL,
            responses = 1,
        ),
    )

    /** Values polled every slow tick (3 s): a tank, a coolant loop and a gearbox move that slowly. */
    public val slow: List<ObdPollRequest> = listOf(
        ObdPollRequest(
            header = BROADCAST_HEADER,
            responder = null,
            command = ObdPid.COOLANT_TEMP.command,
            signal = ObdPollSignal.COOLANT_TEMP,
            pid = ObdPid.COOLANT_TEMP,
            responses = 1,
        ),
        ObdPollRequest(
            header = BROADCAST_HEADER,
            responder = null,
            command = ObdPid.FUEL_LEVEL.command,
            signal = ObdPollSignal.FUEL_LEVEL,
            pid = ObdPid.FUEL_LEVEL,
            responses = 1,
        ),
        ObdPollRequest(
            header = BROADCAST_HEADER,
            responder = null,
            command = ObdPid.GEAR.command,
            signal = ObdPollSignal.GEAR,
            pid = ObdPid.GEAR,
            responses = 1,
        ),
        ObdPollRequest(
            header = BROADCAST_HEADER,
            responder = null,
            command = ObdPid.ENGINE_LOAD.command,
            signal = ObdPollSignal.ENGINE_LOAD,
            pid = ObdPid.ENGINE_LOAD,
            responses = 1,
        ),
        ObdPollRequest(
            header = BROADCAST_HEADER,
            responder = null,
            command = ObdPid.THROTTLE.command,
            signal = ObdPollSignal.THROTTLE,
            pid = ObdPid.THROTTLE,
            responses = 1,
        ),
        ObdPollRequest(
            header = HyundaiUdsTelemetry.SELECTOR_HEADER,
            responder = HyundaiUdsTelemetry.SELECTOR_RESPONDER,
            command = HyundaiUdsTelemetry.SELECTOR_COMMAND,
            signal = ObdPollSignal.GEAR_SELECTOR,
        ),
    )

    /**
     * The live request that carries [signal], for the adaptive planner and the sources that compose
     * their own round; `null` for a housekeeping signal, which the slow tick owns.
     */
    public fun fastSignal(signal: ObdPollSignal): ObdPollRequest? =
        fast.firstOrNull { it.signal == signal }

    /**
     * Expands [requests] into the exact command order the adapter sees, given the header and receive
     * filter it is already addressed to.
     *
     * A group change sends `ATSH <header>` and the matching receive filter (`ATCRA <responder>`, or
     * `ATAR` for the broadcast header). A responder change inside one header sends only the filter.
     * Consecutive queries of the same controller therefore cost one request each.
     */
    public fun steps(
        requests: List<ObdPollRequest>,
        currentHeader: String? = null,
        currentResponder: String? = null,
    ): List<ObdPollStep> {
        var header = currentHeader
        var responder = currentResponder
        val steps = ArrayList<ObdPollStep>(requests.size)
        requests.forEach { request ->
            val setup = ArrayList<String>(2)
            if (header != request.header) {
                setup += UdsProbeProtocol.headerSwitchCommand(request.header)
                setup += receiveFilterCommand(request.responder)
                header = request.header
                responder = request.responder
            } else if (responder != request.responder) {
                setup += receiveFilterCommand(request.responder)
                responder = request.responder
            }
            steps += ObdPollStep(request, setup)
        }
        return steps
    }

    /**
     * Reads one answer into the telemetry fields it carries, or `null` when the adapter reported no
     * data, rejected the request, or the answer did not decode.
     */
    public fun decode(request: ObdPollRequest, response: String): ObdTelemetry? = when (request.signal) {
        ObdPollSignal.STEERING -> HyundaiUdsTelemetry.steeringAngleDeg(response)
            ?.let { angle -> ObdTelemetry(steeringAngleDeg = angle) }

        ObdPollSignal.BRAKE -> HyundaiUdsTelemetry.brakeReading(response)
            ?.let { brake -> ObdTelemetry(brakePressed = brake.pressed, brakePercent = brake.pressurePercent) }

        ObdPollSignal.ACCEL_PEDAL -> HyundaiUdsTelemetry.acceleratorPercent(response)
            ?.let { percent -> ObdTelemetry(accelPedalPercent = percent) }

        ObdPollSignal.GEAR_SELECTOR -> HyundaiUdsTelemetry.gearSelector(response)
            ?.let { selector -> ObdTelemetry(gearSelector = selector) }

        ObdPollSignal.RPM,
        ObdPollSignal.SPEED,
        ObdPollSignal.COOLANT_TEMP,
        ObdPollSignal.FUEL_LEVEL,
        ObdPollSignal.GEAR,
        ObdPollSignal.ENGINE_LOAD,
        ObdPollSignal.THROTTLE,
        -> {
            val pid = request.pid
            val value = pid?.let { Elm327Protocol.parsePid(response, request.wireCommand, it) }
            if (pid == null || value == null) null else ObdTelemetry().with(pid, value)
        }
    }

    /**
     * The receive-filter command that pairs with [responder]: a physical answer address, or the
     * adapter's automatic range for a broadcast request.
     */
    public fun receiveFilterCommand(responder: String?): String =
        responder?.let(UdsProbeProtocol::receiveFilterCommand) ?: UdsProbeProtocol.AUTO_RECEIVE_ADDRESS_COMMAND
}

/** Which plan a round runs: the five driver signals, or the slow housekeeping values. */
public enum class ObdPollTick {
    /** Steering, brake, pedal, RPM and speed. */
    FAST,

    /** Coolant, fuel and gear. */
    SLOW,
}

/**
 * Chooses the plan of each poll round from wall-clock time, so the slow values are read on a fixed
 * cadence no matter how long a fast round took.
 *
 * The first round after [reset] is always [ObdPollTick.FAST]; the first slow round follows one
 * [slowIntervalMillis] later, so a connection shows RPM immediately and coolant within three
 * seconds.
 */
public class ObdPollScheduler(
    public val slowIntervalMillis: Long = DEFAULT_SLOW_INTERVAL_MILLIS,
) {
    private var nextSlowAtMillis: Long? = null

    /** Returns the plan for the round that starts at [nowMillis] and advances the cadence. */
    public fun tick(nowMillis: Long): ObdPollTick {
        val slowAt = nextSlowAtMillis
        if (slowAt == null || nowMillis < slowAt) {
            if (slowAt == null) nextSlowAtMillis = nowMillis + slowIntervalMillis
            return ObdPollTick.FAST
        }
        nextSlowAtMillis = nowMillis + slowIntervalMillis
        return ObdPollTick.SLOW
    }

    /** Restarts the cadence, for example on reconnect. */
    public fun reset() {
        nextSlowAtMillis = null
    }

    public companion object {
        /** Housekeeping cadence: fast enough for a coolant gauge, slow enough to stay out of the way. */
        public const val DEFAULT_SLOW_INTERVAL_MILLIS: Long = 3_000L

        /** The brief's slow window is 2–5 s; these are its bounds. */
        public const val MIN_SLOW_INTERVAL_MILLIS: Long = 2_000L
        public const val MAX_SLOW_INTERVAL_MILLIS: Long = 5_000L
    }
}
