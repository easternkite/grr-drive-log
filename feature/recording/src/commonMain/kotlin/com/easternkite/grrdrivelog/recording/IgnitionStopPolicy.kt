package com.easternkite.grrdrivelog.recording

/** Decision emitted by [IgnitionStopPolicy] when observing engine RPM during a recording. */
public enum class IgnitionStopDecision {
    /** Keep recording. */
    NONE,

    /** The engine has been quiet for at least the configured grace window; stop the session. */
    STOP,
}

/**
 * Ends a drive when the engine that was running stops answering or reports zero rpm for
 * [quietMillis], even while the car's head-unit Bluetooth link is still up.
 */
public class IgnitionStopPolicy(
    private val runningRpmThreshold: Double = DEFAULT_RUNNING_RPM_THRESHOLD,
    private val quietMillis: Long = DEFAULT_QUIET_MILLIS,
) {
    private var engineRan: Boolean = false
    private var quietSinceMillis: Long? = null
    private var stopIssued: Boolean = false

    /** True once the engine has been observed running above [runningRpmThreshold] in this session. */
    public val hasRunEngine: Boolean
        get() = engineRan

    /**
     * Evaluates one RPM observation at [nowMillis].
     *
     * Readings above [runningRpmThreshold] arm the policy and clear any quiet timer. Once armed,
     * either `null` (stale/disconnected OBD) or `<= 0.0` RPM starts the quiet timer, emitting
     * [IgnitionStopDecision.STOP] once [quietMillis] have elapsed.
     */
    public fun observe(rpm: Double?, nowMillis: Long): IgnitionStopDecision {
        if (stopIssued) return IgnitionStopDecision.NONE
        if (rpm != null && rpm > runningRpmThreshold) {
            engineRan = true
            quietSinceMillis = null
            return IgnitionStopDecision.NONE
        }
        if (!engineRan) return IgnitionStopDecision.NONE
        if (rpm == null || rpm <= 0.0) {
            val since = quietSinceMillis ?: nowMillis.also { quietSinceMillis = it }
            if (nowMillis - since >= quietMillis) {
                stopIssued = true
                return IgnitionStopDecision.STOP
            }
        }
        return IgnitionStopDecision.NONE
    }

    /** Clears all state for the next recording session. */
    public fun reset() {
        engineRan = false
        quietSinceMillis = null
        stopIssued = false
    }

    public companion object {
        /** RPM above which the engine is considered running (below typical idle ~650-800 RPM). */
        public const val DEFAULT_RUNNING_RPM_THRESHOLD: Double = 200.0

        /** Quiet duration after engine-off before ending the session automatically. */
        public const val DEFAULT_QUIET_MILLIS: Long = 45_000L
    }
}
