package com.easternkite.grrdrivelog.recording

internal actual class RecorderLock actual constructor() {
    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor, block)
}
