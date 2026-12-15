package app.openhikes.core.testing.android

import app.openhikes.core.data.MapCacheRepository
import app.openhikes.core.data.MapCacheUsage
import kotlinx.coroutines.CompletableDeferred

/**
 * Deterministic [MapCacheRepository] fake for Settings ViewModel and shell tests.
 *
 * [cachedBytes] is what a measurement reports. A clear empties it, unless [bytesLeftAfterClear]
 * says some of it stayed behind, and waits for [clearGate] when one is set so a test can observe
 * the section while the clear is still under way. [bytesWithNoEntries] is what an empty cache
 * still takes on disk, as an emptied database keeps its schema.
 */
class FakeMapCacheRepository(var cachedBytes: Long = 0L) : MapCacheRepository {
    var measureCalls = 0
        private set
    var clearCalls = 0
        private set
    var bytesLeftAfterClear = 0L
    var bytesWithNoEntries = 0L
    var clearGate: CompletableDeferred<Unit>? = null

    override suspend fun measure(): MapCacheUsage {
        measureCalls += 1
        return MapCacheUsage(bytes = cachedBytes, hasClearableEntries = cachedBytes > bytesWithNoEntries)
    }

    override suspend fun clear(): MapCacheUsage {
        clearCalls += 1
        clearGate?.await()
        cachedBytes = bytesLeftAfterClear
        return measure()
    }
}
