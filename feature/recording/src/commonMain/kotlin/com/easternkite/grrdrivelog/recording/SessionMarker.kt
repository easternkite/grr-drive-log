package com.easternkite.grrdrivelog.recording

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The on-disk proof that a recording session is running.
 *
 * One marker exists at a time, beside the session files. It carries only what a later process needs to
 * close the session the dead one left open: which log, when it started, and the last instant the
 * recorder proved it was alive. The log file itself holds everything else (vehicle, trigger, samples).
 *
 * [heartbeatAtMillis] is refreshed every few seconds, so the marker's age is the bound on how much of
 * the drive the process death cost: everything up to the last 15 s checkpoint is in the log, and the
 * heartbeat says where the recording really stopped.
 */
@Serializable
public data class SessionMarker(
    @SerialName("id") public val id: String,
    @SerialName("startedAtMillis") public val startedAtMillis: Long,
    @SerialName("heartbeatAtMillis") public val heartbeatAtMillis: Long,
)

/** Persists the one live-session marker. Android implementation: a file beside the logs. */
public interface SessionMarkerStore {
    /** The marker of a session that never closed, or `null` when no session is open. */
    public suspend fun read(): SessionMarker?

    /** Writes the marker of a session that just started. */
    public suspend fun write(marker: SessionMarker)

    /** Advances the heartbeat of [id]; a marker for another session is left untouched. */
    public suspend fun touch(id: String, atMillis: Long)

    /** Removes the marker for [id]; a marker of another session is left untouched. */
    public suspend fun clear(id: String)
}

/** Marker store for tests and hosts without a filesystem. */
public class InMemorySessionMarkerStore(
    initial: SessionMarker? = null,
) : SessionMarkerStore {
    private var marker: SessionMarker? = initial

    override suspend fun read(): SessionMarker? = marker

    override suspend fun write(marker: SessionMarker) {
        this.marker = marker
    }

    override suspend fun touch(id: String, atMillis: Long) {
        val current = marker ?: return
        if (current.id != id) return
        marker = current.copy(heartbeatAtMillis = atMillis)
    }

    override suspend fun clear(id: String) {
        if (marker?.id == id) marker = null
    }
}

/** Reads and writes [SessionMarker] values as JSON; unknown keys are ignored for forward compatibility. */
public object SessionMarkerCodec {
    private val json: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    public fun encode(marker: SessionMarker): String = json.encodeToString(SessionMarker.serializer(), marker)

    /** The decoded marker, or `null` when the payload is not a marker this build understands. */
    public fun decode(text: String): SessionMarker? = runCatching {
        json.decodeFromString(SessionMarker.serializer(), text)
    }.getOrNull()
}
