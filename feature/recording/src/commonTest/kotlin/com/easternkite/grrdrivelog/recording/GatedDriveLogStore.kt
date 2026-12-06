package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import kotlinx.coroutines.CompletableDeferred

/**
 * A store whose [save] suspends on [gate], so a test can cancel the caller exactly while the final
 * write is in flight — the shape of a service scope being cancelled during `stopSelf()`.
 */
internal class GatedDriveLogStore : DriveLogStore {
    /** Completes when [save] has been entered and is about to wait on the gate. */
    val entered: CompletableDeferred<Unit> = CompletableDeferred()

    /** Released by the test to let [save] finish writing. */
    val gate: CompletableDeferred<Unit> = CompletableDeferred()

    var savedLog: DriveLog? = null
        private set

    override suspend fun list(): List<DriveLogSummary> = emptyList()

    override suspend fun read(id: String): DriveLog? = savedLog?.takeIf { it.session.id == id }

    override suspend fun save(log: DriveLog) {
        entered.complete(Unit)
        gate.await()
        savedLog = log
    }

    override suspend fun delete(id: String): Boolean = false
}
