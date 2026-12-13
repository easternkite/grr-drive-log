package com.easternkite.grrdrivelog.core

/**
 * The windows every stored value has to sit inside, in one place.
 *
 * These numbers used to live as private constants of [DriveLogCodec], which made the contract one the
 * *reader* knew and the *writer* did not: the collector built a sample from whatever the car bus and the
 * receiver reported, and the encoder rejected the whole log if one of those numbers fell outside a
 * window the collector had never seen. On 2026-12-13 that is how a two-hour drive lost everything after
 * 15:16:23 — one value the writer had kept and the reader refused.
 *
 * So the windows are public here, and three parties read them: [DriveLogCodec.validate] (the contract),
 * [DriveSampleSanitizer] (the collector, which brings a value into its window before the sample is kept),
 * and [DriveLogRepair] (the writer, which brings an already-built log into its window before a failed
 * write is retried). A field whose window changes changes it once.
 */
public object DriveLogLimits {
    /** Nothing above the redline of a road car; a larger number is a corrupted PID answer. */
    public const val MAX_RPM: Double = 20_000.0

    /** The fastest a road car reports on `010D`; larger is a torn frame. */
    public const val MAX_OBD_SPEED_KPH: Double = 500.0

    /** A cold start in a Korean winter is about -20 °C; -40 is the sensor's own floor. */
    public const val MIN_COOLANT_C: Double = -40.0

    public const val MAX_COOLANT_C: Double = 250.0

    /** A steering wheel turns about two turns lock to lock, plus the MDPS counter's own slack. */
    public const val MIN_STEERING_DEG: Double = -720.0

    public const val MAX_STEERING_DEG: Double = 720.0

    /** Percentage channels (pedal, throttle, engine load, brake) are reported 0–100. */
    public const val MAX_PERCENT: Double = 100.0

    /** `01A4` reports `0` for neutral or park; see [MAX_GEAR] for the forward gears. */
    public const val MIN_GEAR: Int = 0

    /** The estimator clamps at this value; anything larger in a file is corruption. */
    public const val MAX_G: Double = 2.0

    public const val MIN_LATITUDE: Double = -90.0

    public const val MAX_LATITUDE: Double = 90.0

    public const val MIN_LONGITUDE: Double = -180.0

    public const val MAX_LONGITUDE: Double = 180.0

    /**
     * The fastest a GPS receiver reports while the sample filter is bypassed.
     *
     * The collector's filter already drops a jump beyond `maxPlausibleSpeedKph`; this is the ceiling the
     * *file* accepts, so a sample that reached the recorder by another route cannot poison a log.
     */
    public const val MAX_GPS_SPEED_KPH: Double = MAX_OBD_SPEED_KPH

    /** A bearing is an angle clockwise from north; 360 is north again and is stored as 0. */
    public const val MAX_BEARING_DEGREES: Double = 360.0

    /** The highest forward gear the `01A4` byte can describe in this codec (see [MAX_GEAR]). */
    public const val MAX_FORWARD_GEAR: Int = MAX_GEAR

    /** True when [value] is a number a JSON encoder can write and a reader can use. */
    public fun isFinite(value: Double?): Boolean = value == null || value.isFinite()

    /** Brings [value] into `minimum..maximum`; a non-finite value becomes `null` rather than a bound. */
    public fun clampOrNull(value: Double?, minimum: Double, maximum: Double): Double? = when {
        value == null -> null
        !value.isFinite() -> null
        value < minimum -> minimum
        value > maximum -> maximum
        else -> value
    }
}
