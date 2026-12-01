package com.easternkite.grrdrivelog.core

import kotlinx.serialization.json.Json

/** Reads and writes the versioned drive-log JSON that the app shares and the overlay renders. */
public object DriveLogCodec {
    /** Wire format: compact keys, no nulls the overlay would have to special-case, stable field order. */
    public val json: Json = Json {
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    public fun encode(log: DriveLog): String {
        validate(log)
        return json.encodeToString(DriveLog.serializer(), log)
    }

    /** Decodes and fully validates [text]; throws [DriveLogFormatException] with the rejection reason. */
    public fun decode(text: String): DriveLog {
        val log = try {
            json.decodeFromString(DriveLog.serializer(), text)
        } catch (error: Exception) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_JSON,
                message = "Drive log is not valid JSON for schema $DRIVE_LOG_SCHEMA_VERSION: ${error.message}",
            )
        }
        validate(log)
        return log
    }

    /** Checks every invariant the app and the overlay rely on. */
    public fun validate(log: DriveLog) {
        if (log.schemaVersion != DRIVE_LOG_SCHEMA_VERSION) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.UNSUPPORTED_SCHEMA,
                message = "Unsupported drive log schema ${log.schemaVersion}; expected $DRIVE_LOG_SCHEMA_VERSION",
            )
        }
        if (log.session.id.isBlank()) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.EMPTY_SESSION_ID,
                message = "Session id must not be blank",
            )
        }
        val ended = log.session.endedAtMillis
        if (ended != null && ended < log.session.startedAtMillis) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                message = "Session ends before it starts: ${log.session.startedAtMillis} > $ended",
            )
        }
        var previousOffset = Long.MIN_VALUE
        log.samples.forEachIndexed { index, sample ->
            if (sample.offsetMillis < 0L || sample.offsetMillis < previousOffset) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_SAMPLE_ORDER,
                    message = "Sample $index has offset ${sample.offsetMillis} after $previousOffset",
                )
            }
            previousOffset = sample.offsetMillis
            if (!sample.lat.isFinite() || sample.lat !in -90.0..90.0) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_COORDINATE,
                    message = "Sample $index has latitude ${sample.lat}",
                )
            }
            if (!sample.lon.isFinite() || sample.lon !in -180.0..180.0) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_COORDINATE,
                    message = "Sample $index has longitude ${sample.lon}",
                )
            }
            val speed = sample.speedKph
            if (speed != null && (!speed.isFinite() || speed < 0.0)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_SPEED,
                    message = "Sample $index has speed $speed",
                )
            }
            val bearing = sample.bearingDegrees
            if (bearing != null && (!bearing.isFinite() || bearing < 0.0 || bearing >= 360.0)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_BEARING,
                    message = "Sample $index has bearing $bearing",
                )
            }
        }
    }
}
