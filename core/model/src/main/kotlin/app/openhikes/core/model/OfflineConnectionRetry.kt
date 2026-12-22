package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Where a country download stands in trying again by itself after a connection error or a `5xx`
 * answer. Persisted in `pending.json` when a try is planned, so the count goes on where it stood
 * after the process died, the phone restarted, or the app was updated. The wait itself is kept by
 * WorkManager.
 *
 * [count] tries have been planned since the download had [sinceBytes] on disk, the last of them
 * [delayMillis] after its error.
 */
@Serializable
data class OfflineConnectionRetry(val count: Int, val sinceBytes: Long, val delayMillis: Long) {
    companion object {
        /** Tries in a row before the download fails: after 30 seconds, then 1, 2, 4 and 8 minutes. */
        const val MAX_RETRIES = 5
        const val FIRST_DELAY_MILLIS = 30_000L

        /**
         * Bytes that must have come down since the count began for it to begin again, so a download
         * of several gigabytes outlives more than [MAX_RETRIES] resets in a night. Fewer do not
         * count, or a server that cuts every connection after a few bytes would be asked for ever.
         * What is on disk only grows during a download, so its tries are bounded: at most
         * [MAX_RETRIES] for each of these steps in its size, and [MAX_RETRIES] more.
         */
        const val PROGRESS_BYTES = 64L * 1024L * 1024L

        /** The longest wait a server may ask for and still get another try by itself. */
        const val MAX_SERVER_WAIT_MILLIS = 6L * 60L * 60L * 1_000L

        /**
         * The try to plan after an error that left [writtenBytes] on disk, no sooner than the
         * [serverWaitMillis] the server asked for, or `null` when the download fails instead.
         * [previous] is the last one planned for the same download.
         */
        fun next(
            previous: OfflineConnectionRetry?,
            writtenBytes: Long,
            serverWaitMillis: Long? = null
        ): OfflineConnectionRetry? {
            val current = previous?.takeIf { writtenBytes - it.sinceBytes < PROGRESS_BYTES }
            val count = (current?.count ?: 0) + 1
            val serverWait = serverWaitMillis ?: 0L
            return if (count > MAX_RETRIES || serverWait > MAX_SERVER_WAIT_MILLIS) {
                null
            } else {
                OfflineConnectionRetry(
                    count = count,
                    sinceBytes = current?.sinceBytes ?: writtenBytes,
                    delayMillis = maxOf(FIRST_DELAY_MILLIS shl (count - 1), serverWait)
                )
            }
        }
    }
}
