package com.easternkite.grrdrivelog.recording

/**
 * Remembers whether the driver has ever agreed to a retention pass deleting their sessions.
 *
 * The retention policy itself is not a setting — [com.easternkite.grrdrivelog.core.DriveLogRetention]
 * is fixed by the release — but the first pass on an install that has never seen it is the one place
 * the app can destroy something the driver did not agree to lose. A drive is recorded to feed a video
 * channel, the app keeps no backup (`allowBackup="false"` and empty data-extraction rules), and a
 * deleted track cannot be re-recorded. So a pass that would delete anything waits for one
 * acknowledgement, and this store is the one bit that says it happened.
 */
public interface RetentionGuardStore {
    /**
     * When this install last agreed to the policy's deletions, or `null` while the first pass is still
     * held.
     */
    public suspend fun acknowledgedAtMillis(): Long?

    /** Records the agreement so later passes delete without asking again. */
    public suspend fun acknowledge(atMillis: Long)
}

/**
 * A guard store for hosts that remember nothing (tests, previews): the first pass stays held forever,
 * which is the safe direction for a host that cannot persist the answer.
 */
public object NeverAcknowledgedRetentionGuard : RetentionGuardStore {
    override suspend fun acknowledgedAtMillis(): Long? = null

    override suspend fun acknowledge(atMillis: Long): Unit = Unit
}
