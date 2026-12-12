package com.easternkite.grrdrivelog.core

/**
 * One session file as the retention policy sees it: metadata only, never a decoded log.
 *
 * A pass over the directory runs after every stop and once per launch, and it must stay cheap on a
 * phone that is still recording the next drive, so the policy is decided from the file system alone.
 */
public data class DriveLogFile(
    public val id: String,
    /** File length in bytes. */
    public val sizeBytes: Long,
    /**
     * Last write. For a closed session that is its final stop; for one still being written it is the
     * newest 15 s checkpoint, which is why a recently written file is treated as in progress.
     */
    public val modifiedAtMillis: Long,
    /** True while a live recorder owns the file (the session marker points at it). */
    public val open: Boolean = false,
)

/**
 * What one retention pass would delete, in the terms the driver has to judge it by.
 *
 * The policy is fixed by the app, so the only thing a driver can be shown before a pass is what the
 * pass is about to cost: how many sessions, how many bytes, and the ceilings that decided it. A plan
 * with no [ids] is the ordinary case and means the directory is inside every ceiling.
 */
public data class DriveLogRetentionPlan(
    /** Ids the pass would delete, oldest first, exactly as [DriveLogRetention.deletions] orders them. */
    public val ids: List<String> = emptyList(),
    /** Bytes those sessions occupy together, counted from the file metadata the pass already read. */
    public val bytes: Long = 0L,
    /** Count ceiling the plan was computed against, for the notice that quotes it. */
    public val maxFiles: Int = DriveLogRetention.DEFAULT_MAX_FILES,
    /** Byte ceiling the plan was computed against, in bytes. */
    public val maxTotalBytes: Long = DriveLogRetention.DEFAULT_MAX_TOTAL_BYTES,
    /** How many newest sessions the policy protects whatever else it does. */
    public val keepNewest: Int = DriveLogRetention.DEFAULT_KEEP_NEWEST,
    /** Age past which the policy drops a session whatever the size of the directory, in millis. */
    public val maxAgeMillis: Long = DriveLogRetention.DEFAULT_MAX_AGE_MILLIS,
) {
    /** How many sessions the pass would delete. */
    public val count: Int get() = ids.size

    /** True when the directory is inside every ceiling and a pass would delete nothing. */
    public val isEmpty: Boolean get() = ids.isEmpty()
}

/**
 * How many drive logs the app keeps, and which ones it drops.
 *
 * Nothing used to prune `files/drive-logs/`: a session keeps its samples and its 5–10 Hz `motion`
 * timeline (roughly 1–2 MB per driving hour) forever, and a phone that records a commute every day
 * reaches a gigabyte within a year. The limits below are deliberately generous for that reason — the
 * drives feed a video channel, and a drive deleted today cannot be re-recorded — so the policy drops a
 * session only when the directory really outgrows them, oldest first, and never one of the
 * [keepNewest] newest.
 *
 * Four rules, applied in this order:
 *
 * 1. The newest [keepNewest] sessions are kept whatever else says otherwise. They are the drives a
 *    recent video or an investigation is most likely to need.
 * 2. A file a live recorder still owns ([DriveLogFile.open]) and a file written within
 *    [recentlyWrittenMillis] are kept. Deleting a checkpoint the recorder is about to rewrite would
 *    lose the drive that is happening right now.
 * 3. A session modified longer ago than [maxAgeMillis] is dropped, even if the directory is small:
 *    two-year-old tracks are a backup and privacy question, not a recording.
 * 4. The rest is trimmed oldest first until the directory holds at most [maxFiles] files and
 *    [maxTotalBytes] bytes. The newest protected sessions still count toward both ceilings, so a
 *    directory that is over the size limit only because of them stays over it.
 */
public data class DriveLogRetention(
    public val keepNewest: Int = DEFAULT_KEEP_NEWEST,
    public val maxFiles: Int = DEFAULT_MAX_FILES,
    public val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    public val maxAgeMillis: Long = DEFAULT_MAX_AGE_MILLIS,
    public val recentlyWrittenMillis: Long = DEFAULT_RECENTLY_WRITTEN_MILLIS,
) {
    /**
     * What a pass would delete for [files] at [nowMillis], without deleting anything.
     *
     * The same [deletions] list, with the bytes those sessions occupy and the ceilings that decided it,
     * so a caller can show the driver what a pass is about to cost before it runs. Nothing here reads a
     * file body: the numbers come from the metadata the policy already needs.
     */
    public fun plan(files: List<DriveLogFile>, nowMillis: Long): DriveLogRetentionPlan {
        val ids = deletions(files, nowMillis)
        if (ids.isEmpty()) {
            return DriveLogRetentionPlan(
                maxFiles = maxFiles,
                maxTotalBytes = maxTotalBytes,
                keepNewest = keepNewest,
                maxAgeMillis = maxAgeMillis,
            )
        }
        val byId = files.associateBy { file -> file.id }
        return DriveLogRetentionPlan(
            ids = ids,
            bytes = ids.sumOf { id -> byId[id]?.sizeBytes?.coerceAtLeast(0L) ?: 0L },
            maxFiles = maxFiles,
            maxTotalBytes = maxTotalBytes,
            keepNewest = keepNewest,
            maxAgeMillis = maxAgeMillis,
        )
    }

    /**
     * The ids to delete for [files] at [nowMillis], oldest first.
     *
     * The order is what the caller reports after a pass, so the log or the snackbar reads "dropped the
     * oldest 3 drives" rather than a set.
     */
    public fun deletions(files: List<DriveLogFile>, nowMillis: Long): List<String> {
        if (files.isEmpty()) return emptyList()
        val newestFirst = files.sortedWith(
            compareByDescending<DriveLogFile> { file -> file.modifiedAtMillis }.thenBy { file -> file.id },
        )
        val protectedIds = newestFirst
            .take(keepNewest.coerceAtLeast(0))
            .mapTo(mutableSetOf()) { file -> file.id }
        newestFirst
            .filter { file -> file.open || nowMillis - file.modifiedAtMillis <= recentlyWrittenMillis }
            .forEach { file -> protectedIds += file.id }

        // Oldest first, so every ceiling below trims in the order a driver would expect.
        val candidates = newestFirst
            .filter { file -> file.id !in protectedIds }
            .asReversed()
        val doomed = mutableSetOf<String>()

        candidates
            .filter { file -> nowMillis - file.modifiedAtMillis > maxAgeMillis }
            .forEach { file -> doomed += file.id }

        var kept = files.filter { file -> file.id !in doomed }
        val countCeiling = maxFiles.coerceAtLeast(0)
        for (file in candidates) {
            if (kept.size <= countCeiling) break
            if (file.id in doomed) continue
            doomed += file.id
            kept = kept.filter { entry -> entry.id != file.id }
        }

        var keptBytes = kept.sumOf { file -> file.sizeBytes.coerceAtLeast(0L) }
        val byteCeiling = maxTotalBytes.coerceAtLeast(0L)
        for (file in candidates) {
            if (keptBytes <= byteCeiling) break
            if (file.id in doomed) continue
            doomed += file.id
            keptBytes -= file.sizeBytes.coerceAtLeast(0L)
        }

        return candidates.filter { file -> file.id in doomed }.map { file -> file.id }
    }

    public companion object {
        /**
         * The newest sessions no rule may drop: about a month of a daily commute, which is the window
         * a video edit or a "what did the car do last week" question works in.
         */
        public const val DEFAULT_KEEP_NEWEST: Int = 100

        /** Ceiling on the number of session files. */
        public const val DEFAULT_MAX_FILES: Int = 500

        /**
         * Ceiling on the bytes the session files occupy together (500 MiB).
         *
         * A fixed internal policy rather than a setting: the app exposes no retention control, so this
         * number is changed by a release, not by the driver. At the 1–2 MB a driving hour occupies, 500
         * MiB is roughly 250–500 driving hours — a year of daily commutes — while keeping the app's
         * share of a 32 GB phone's storage reasonable even with the newest sessions protected.
         */
        public const val DEFAULT_MAX_TOTAL_BYTES: Long = 500L * 1024L * 1024L

        /** Age past which a session is dropped (two years). */
        public const val DEFAULT_MAX_AGE_MILLIS: Long = 730L * 24L * 60L * 60L * 1_000L

        /**
         * A file written this recently is a drive in progress or one just ended: six hours, the same
         * bound the session wake lock holds, so a single long drive is covered even if the marker
         * could not be read.
         */
        public const val DEFAULT_RECENTLY_WRITTEN_MILLIS: Long = 6L * 60L * 60L * 1_000L
    }
}
