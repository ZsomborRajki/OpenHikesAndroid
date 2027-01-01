package app.openhikes.core.common.watch

/**
 * The last time stamp the phone put on a trail for the watch
 * ([app.openhikes.core.model.WatchTrail.sentAtEpochMillis]), kept on this phone alone: never in a
 * backup, nor carried to another phone.
 */
interface WatchTrailStampStore {
    /**
     * Keeps what [next] makes of the last stamp, 0 before the first, and returns it. Throws
     * [java.io.IOException] when it cannot be read or written.
     */
    suspend fun update(next: (Long) -> Long): Long
}
