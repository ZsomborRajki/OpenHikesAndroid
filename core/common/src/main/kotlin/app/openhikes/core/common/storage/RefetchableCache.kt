package app.openhikes.core.common.storage

/**
 * A store on this device that holds only what OpenHikes can fetch again: map tiles the map drew,
 * and the elevation, routing, place, and trail squares fetched for the area on screen.
 *
 * Settings' *Map Cache* row is the sum of every bound cache, and *Clear Map Cache* empties every
 * one. That is the whole reason this seam is narrow: nothing that cannot be fetched again (a
 * downloaded country, a hike, a photo, a recording journal, a draft) may ever be bound as one.
 *
 * Implementations may block on disk. Callers run them on an injected I/O dispatcher.
 */
interface RefetchableCache {
    /** Bytes the cache takes on disk now. */
    suspend fun byteCount(): Long

    /**
     * Whether a clear would remove anything. Not the same as a positive [byteCount]: a database
     * emptied of every entry still takes its schema's pages on disk. Defaults to a positive count
     * for a store that is nothing but its entries.
     */
    suspend fun hasEntries(): Boolean = byteCount() > 0L

    /** Removes everything the cache holds. What remains is fetched again when it is next needed. */
    suspend fun clear()
}
