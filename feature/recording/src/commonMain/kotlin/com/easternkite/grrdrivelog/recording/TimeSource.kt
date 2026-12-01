package com.easternkite.grrdrivelog.recording

/** Wall-clock source used for session stamps. Injected so tests control time. */
public fun interface TimeSource {
    public fun nowMillis(): Long
}
