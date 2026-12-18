package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogWrite

/** The recorder can release motion samples only after the chunk is durable. */
public interface ChunkedDriveLogStore : DriveLogStore {
    /** New fixes and motion since the last acknowledgement. Retries reuse the same index. */
    public suspend fun appendChunk(delta: DriveLog, index: Int): DriveLogWrite

    /** Complete GPS track and unacknowledged motion, plus the number of committed chunks. */
    public suspend fun finishChunks(log: DriveLog, count: Int): DriveLogWrite
}
