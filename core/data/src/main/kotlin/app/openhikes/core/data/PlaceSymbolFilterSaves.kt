package app.openhikes.core.data

import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Coordinates place-category filter chip writes against [UserSettingsRepository] using
 * [ControlSaves]: serializes writes per symbol, lets the latest tap win, ignores stale failures,
 * rethrows [CancellationException], and tracks failed symbols for retry or dismissal.
 *
 * Only the chips reflect in-flight taps ([resolveShownSymbols]); results, map pins, and widened
 * searches stay on the last saved [app.openhikes.core.model.UserSettings.shownSearchPlaceSymbols]
 * until a write lands.
 */
class PlaceSymbolFilterSaves(scope: CoroutineScope, private val userSettingsRepository: UserSettingsRepository) {
    private val saves = ControlSaves(
        scope = scope,
        writers = TrailPointQuery.searchableSymbols.associateWith { symbol ->
            suspend { visible: Boolean -> writeSymbol(symbol, visible) }
        }
    )

    private var lastStoredShown: Set<TrailPlaceSymbol>? = null

    val failedSymbols: Flow<Set<TrailPlaceSymbol>> = saves.failedControls

    val shownValues: Flow<Map<TrailPlaceSymbol, Boolean>> = saves.shownValues

    /** Resolves which searchable symbols the chips show, combining [storedShown] with [shownMap]. */
    fun resolveShownSymbols(
        storedShown: Set<TrailPlaceSymbol>,
        shownMap: Map<TrailPlaceSymbol, Boolean>
    ): Set<TrailPlaceSymbol> = TrailPointQuery.searchableSymbols.filterTo(LinkedHashSet()) { symbol ->
        shownMap[symbol] ?: (symbol in storedShown)
    }

    /** Records the latest stored [shownSymbols] from settings and clears failures whose value got stored. */
    fun onStored(shownSymbols: Set<TrailPlaceSymbol>) {
        val previous = lastStoredShown
        lastStoredShown = shownSymbols
        for (symbol in TrailPointQuery.searchableSymbols) {
            val isShown = symbol in shownSymbols
            saves.onStored(symbol, isShown)
            if (previous != null && (symbol in previous) != isShown) {
                saves.dismissFailure(symbol, isShown)
            }
        }
    }

    fun toggle(symbol: TrailPlaceSymbol, visible: Boolean) {
        if (symbol !in TrailPointQuery.searchableSymbols) return
        saves.save(symbol, visible)
    }

    fun retryFailed() {
        saves.retryFailed()
    }

    fun dismissFailures() {
        saves.dismissFailures()
    }

    private suspend fun writeSymbol(symbol: TrailPlaceSymbol, visible: Boolean): ControlSaveOutcome = try {
        userSettingsRepository.setPlaceSymbolVisible(symbol, visible)
        ControlSaveOutcome.SAVED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ControlSaveOutcome.FAILED
    }
}
