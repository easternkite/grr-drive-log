package com.easternkite.grrdrivelog.recording

/**
 * Mutual exclusion for the recorder state that the GPS collector, the checkpoint loop and [stop]
 * share.
 *
 * The recorder's critical sections are not suspendable (a fix is decided and appended while the
 * coroutine is already running), and `commonMain` cannot name `@Synchronized` or a JVM monitor, so
 * the platform source set supplies the lock and the recorder only asks for a non-suspend critical
 * section.
 */
internal expect class RecorderLock() {
    /** Runs [block] while holding the monitor and returns its result. */
    fun <T> withLock(block: () -> T): T
}
