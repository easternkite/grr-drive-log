package com.easternkite.grrdrivelog.core

/** Persistent home for recorded sessions. Implementations own their storage format. */
public interface DriveLogStore {
    /** Every stored session, newest first. */
    public suspend fun list(): List<DriveLogSummary>

    /** The full log for [id], or `null` when no such session is stored. */
    public suspend fun read(id: String): DriveLog?

    /** Creates or replaces the session with the log's own id. */
    public suspend fun save(log: DriveLog)

    /** Removes [id]; returns whether a stored session was removed. */
    public suspend fun delete(id: String): Boolean

    /** The raw JSON for [id], used for sharing without re-encoding. */
    public suspend fun readRaw(id: String): String? {
        val log = read(id) ?: return null
        return DriveLogCodec.encode(log)
    }

    /**
     * Drops the sessions [DriveLogRetention] no longer keeps, and returns the ids it deleted, oldest
     * first.
     *
     * Called after a stop and once per launch; a store with no ceiling (the in-memory one, tests)
     * keeps everything and returns nothing, which is why this has a default body.
     */
    public suspend fun enforceRetention(nowMillis: Long): List<String> = emptyList()
}

/** In-memory store for tests, previews, and the first launch before storage is wired. */
public class InMemoryDriveLogStore : DriveLogStore {
    private val logs: MutableMap<String, DriveLog> = linkedMapOf()

    override suspend fun list(): List<DriveLogSummary> =
        logs.values.sortedByDescending { it.session.startedAtMillis }.map { it.summary() }

    override suspend fun read(id: String): DriveLog? = logs[id]

    override suspend fun save(log: DriveLog) {
        logs[log.session.id] = log
    }

    override suspend fun delete(id: String): Boolean = logs.remove(id) != null

    override suspend fun readRaw(id: String): String? = logs[id]?.let(DriveLogCodec::encode)
}
