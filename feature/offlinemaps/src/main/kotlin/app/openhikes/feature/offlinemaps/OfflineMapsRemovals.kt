package app.openhikes.feature.offlinemaps

import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.OfflineRemovalOutcome
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineRemoval
import app.openhikes.core.model.OfflineRemovalKind
import app.openhikes.core.model.retryOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Runs the Offline Maps screen's *Cancel Download*, *Delete* and *Remove …* taps, and keeps the
 * ones that failed ([failed]) so the screen can say what is still on the device or still coming
 * down, and offer to try again.
 *
 * A failure is state, not an event, so the notice survives rotation. It lasts only while it is
 * true: [onHoldingsChanged] narrows it to what trying again would remove now, and drops it once
 * nothing it was about is left as it was (the download finished, the area was deleted another way,
 * a switch asks for the extras again). The newest tap on a row decides that row's failure: the late
 * answer to an older tap neither raises nor clears it.
 *
 * Removals run in [scope]. Give it the application's scope, so a removal the hiker asked for still
 * finishes when the screen closes; a failure that lands after that has nobody to tell, and the
 * screen shows what is still there the next time it opens.
 */
internal class OfflineMapsRemovals(
    private val scope: CoroutineScope,
    private val repository: OfflineCountryRepository
) {
    private data class Key(val kind: OfflineRemovalKind, val countryId: String)

    private data class State(
        val nextToken: Long = 0L,
        val latestTokens: Map<Key, Long> = emptyMap(),
        val failed: Map<Key, OfflineRemoval> = emptyMap()
    )

    private val state = MutableStateFlow(State())

    /** The removals whose latest try failed, oldest first. */
    val failed: Flow<List<OfflineRemoval>> = state.map { it.failed.values.toList() }.distinctUntilChanged()

    fun cancel(countryId: String) = run(Key(OfflineRemovalKind.CANCEL_DOWNLOAD, countryId)) {
        repository.cancelDownload(countryId)
    }

    fun delete(countryId: String) = run(Key(OfflineRemovalKind.DELETE_COUNTRY, countryId)) {
        repository.deleteCountry(countryId)
    }

    fun trim(countryId: String) = run(Key(OfflineRemovalKind.REMOVE_EXTRAS, countryId)) {
        repository.trimCountry(countryId)
    }

    /**
     * Tries every failed removal again. The repository checks each against what the device holds
     * then, so a retry removes the same files or fewer, never newer ones.
     */
    fun retryFailed() {
        for (removal in state.value.failed.values) {
            run(Key(removal.kind, removal.countryId)) { repository.retryRemoval(removal) }
        }
    }

    fun dismissFailures() {
        state.update { it.copy(failed = emptyMap()) }
    }

    /** Keeps each failure to what is still there to remove in [holdings]. */
    fun onHoldingsChanged(holdings: OfflineCountriesState) {
        state.update { current ->
            val still = current.failed.stillTrueIn(holdings)
            if (still == current.failed) current else current.copy(failed = still)
        }
    }

    /**
     * Starts [remove] for [key]. Its notice goes while it runs, so a retry that fails again shows,
     * and is read, anew.
     */
    private fun run(key: Key, remove: suspend () -> OfflineRemovalOutcome) {
        var token = 0L
        state.update { current ->
            token = current.nextToken + 1
            current.copy(
                nextToken = token,
                latestTokens = current.latestTokens + (key to token),
                failed = current.failed - key
            )
        }
        // Undispatched, so the repository hears of it before the next tap can be made.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val outcome = remove()
            if (outcome !is OfflineRemovalOutcome.Failed) return@launch
            // What it was about may have changed while the answer was on its way.
            val still = repository.state.value.retryOf(outcome.removal) ?: return@launch
            state.update { current ->
                if (current.latestTokens[key] == token) {
                    current.copy(failed = current.failed + (key to still))
                } else {
                    current
                }
            }
        }
    }

    private fun Map<Key, OfflineRemoval>.stillTrueIn(holdings: OfflineCountriesState): Map<Key, OfflineRemoval> {
        val still = LinkedHashMap<Key, OfflineRemoval>(size)
        for ((key, removal) in this) {
            holdings.retryOf(removal)?.let { still[key] = it }
        }
        return still
    }
}
