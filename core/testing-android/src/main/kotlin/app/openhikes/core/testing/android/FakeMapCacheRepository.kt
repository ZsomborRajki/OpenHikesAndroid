package app.openhikes.core.testing.android

import app.openhikes.core.data.MapCacheRepository
import kotlinx.coroutines.CompletableDeferred

/**
 * Deterministic [MapCacheRepository] fake for Settings ViewModel and shell tests.
 *
 * [cachedBytes] is what a measurement reports. A clear empties it, unless [bytesLeftAfterClear]
 * says some of it stayed behind, and waits for [clearGate] when one is set so a test can observe
 * the section while the clear is still under way.
 */
class FakeMapCacheRepository(var cachedBytes: Long = 0L) : MapCacheRepository {
    var measureCalls = 0
        private set
    var clearCalls = 0
        private set
    var bytesLeftAfterClear = 0L
    var clearGate: CompletableDeferred<Unit>? = null

    override suspend fun measureBytes(): Long {
        measureCalls += 1
        return cachedBytes
    }

    override suspend fun clear(): Long {
        clearCalls += 1
        clearGate?.await()
        cachedBytes = bytesLeftAfterClear
        return measureBytes()
    }
}
