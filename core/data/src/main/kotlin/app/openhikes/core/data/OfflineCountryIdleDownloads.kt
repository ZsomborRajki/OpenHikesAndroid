package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.network.TileNetworkPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update

/**
 * Finds the downloads that say they are downloading while WorkManager has yet to start their first
 * run, or the next one after a slice. A run watches the network itself, but these have none to see
 * Wi-Fi go, and would say so until it is back.
 *
 * Android's network is observed only while there is such a download.
 */
internal class OfflineCountryIdleDownloads(
    private val state: Flow<OfflineCountriesState>,
    private val tileNetworkPolicy: TileNetworkPolicy
) {
    /** An area is listed once for each run: a stopped one can still be ending as the next begins. */
    private val runs = MutableStateFlow<List<String>>(emptyList())

    suspend fun <T> whileRunning(countryId: String, run: suspend () -> T): T {
        runs.update { it + countryId }
        return try {
            run()
        } finally {
            runs.update { it - countryId }
        }
    }

    /** Calls [check] for each idle download as it is left without a run and at each change of the network. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun watch(check: suspend (countryId: String) -> Unit) {
        combine(state, runs) { current, running ->
            val downloading = current.downloads.filterValues { it.phase == OfflineDownloadPhase.DOWNLOADING }.keys
            downloading - current.recovering - running.toSet()
        }
            .distinctUntilChanged()
            .collectLatest { idle ->
                if (idle.isNotEmpty()) tileNetworkPolicy.conditions.collect { for (countryId in idle) check(countryId) }
            }
    }
}
