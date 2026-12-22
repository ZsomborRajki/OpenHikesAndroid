package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.network.OfflineCountryServer
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Reads the server's list of countries into [state] and the copy on disk, one read at a time. A read
 * that is canceled makes way for the next, and leaves the list as it was, not loading.
 */
internal class OfflineCountryListReader(
    private val server: OfflineCountryServer,
    private val store: OfflineCountryStore,
    private val state: MutableStateFlow<OfflineCountriesState>,
    private val taps: OfflineCountryTaps,
    private val ioDispatcher: CoroutineDispatcher
) {
    private val mutex = Mutex()
    private val revisions = AtomicLong()

    /** When the list in [state] was asked for, among the [taps]. The copy on disk is older than all of them. */
    @Volatile
    var askedAt: Long = 0L
        private set

    /** Returns whether the list could be read. */
    suspend fun read(): Boolean = mutex.withLock {
        val before = state.value
        if (before.holdings == OfflineHoldingsState.UNREADABLE) return false
        val asked = taps.next()
        var ended = before.listPhase
        state.update { it.copy(listPhase = OfflineListPhase.LOADING) }
        try {
            val manifest = server.fetchManifest()
            withContext(ioDispatcher) {
                runCatching { store.writeCachedManifest(manifest) }
            }
            ended = OfflineListPhase.LOADED
            state.update { current ->
                current.copy(
                    listPhase = OfflineListPhase.LOADED,
                    catalogRevision = revisions.incrementAndGet(),
                    offered = manifest.readableCountries
                )
            }
            askedAt = asked
        } catch (_: IOException) {
            ended = OfflineListPhase.FAILED
        } catch (_: IllegalArgumentException) {
            ended = OfflineListPhase.FAILED
        } finally {
            state.update { it.copy(listPhase = ended) }
        }
        ended == OfflineListPhase.LOADED
    }
}
