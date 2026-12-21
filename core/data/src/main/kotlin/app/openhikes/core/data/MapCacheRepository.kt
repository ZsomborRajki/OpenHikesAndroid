package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.storage.RefetchableCache
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What Settings' *Map Cache* row measures and *Clear Map Cache* frees: everything on this device
 * that OpenHikes can fetch again, and nothing else.
 *
 * Main-safe: both calls move to the I/O dispatcher before touching the disk.
 */
interface MapCacheRepository {
    /** What every re-fetchable cache takes on disk now, and whether any holds something to clear. */
    suspend fun measure(): MapCacheUsage

    /**
     * Empties every re-fetchable cache and returns what they take once it is done, measured again
     * rather than assumed to be zero.
     */
    suspend fun clear(): MapCacheUsage
}

/**
 * The map cache's disk use, and whether a clear would remove anything. The two differ: an emptied
 * database keeps its schema's pages, so [bytes] can stay above zero with nothing left to clear.
 */
data class MapCacheUsage(val bytes: Long, val hasClearableEntries: Boolean)

/**
 * [MapCacheRepository] over every [RefetchableCache] bound into the graph: the map's ambient tile
 * cache from `:core:map` and the browsed-tile, square and trail caches from `:core:network`.
 *
 * Downloaded countries, hikes, photos, and recording journals are deliberately not caches here,
 * so no path through this class can reach them. One cache failing to measure or clear never
 * stops the others.
 */
@Singleton
internal class DefaultMapCacheRepository @Inject constructor(
    private val caches: Set<@JvmSuppressWildcards RefetchableCache>,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : MapCacheRepository {
    override suspend fun measure(): MapCacheUsage = withContext(ioDispatcher) {
        val bytes = caches.sumOf { cache ->
            try {
                cache.byteCount()
            } catch (_: IOException) {
                0L
            }
        }
        val hasEntries = caches.any { cache ->
            try {
                cache.hasEntries()
            } catch (_: IOException) {
                false
            }
        }
        MapCacheUsage(bytes = bytes, hasClearableEntries = hasEntries)
    }

    override suspend fun clear(): MapCacheUsage {
        withContext(ioDispatcher) {
            for (cache in caches) {
                try {
                    cache.clear()
                } catch (_: IOException) {
                    // The remeasure below reports what this cache still holds.
                }
            }
        }
        return measure()
    }
}
