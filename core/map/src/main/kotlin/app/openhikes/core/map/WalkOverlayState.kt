package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The stretches of a finished trail walk's route that the walk covered, drawn over the route for as
 * long as the walk's summary owns the map.
 */
@Immutable
data class MapWalkCoverageOverlay(val hikeId: HikeId, val segments: List<List<GeoCoordinate>>, val tintHex: String)

/**
 * Isolated state holder for highlighted walk coverage stretches so updating map highlights
 * never recomposes root shell chrome.
 *
 * [show] names each showing with a revision, so a summary takes its own stretches off the map
 * ([clear] with `shownAt`) and leaves any another summary has shown since.
 */
@Singleton
class WalkOverlayState @Inject constructor() {
    private val lock = Any()
    private val coverageOverlayFlow = MutableStateFlow<MapWalkCoverageOverlay?>(null)
    private var revision = 0L

    val coverageOverlay: StateFlow<MapWalkCoverageOverlay?> = coverageOverlayFlow.asStateFlow()

    /**
     * Draws [overlay]'s stretches, in place of any drawn before.
     *
     * @return The revision naming this showing — see [clear].
     */
    fun show(overlay: MapWalkCoverageOverlay): Long = synchronized(lock) {
        revision += 1
        coverageOverlayFlow.value = overlay
        revision
    }

    fun clear() {
        synchronized(lock) {
            revision += 1
            coverageOverlayFlow.value = null
        }
    }

    /**
     * Takes the stretches off the map if they are still the ones shown at [shownAt], and leaves
     * them if something has shown its own since.
     */
    fun clear(shownAt: Long?) {
        synchronized(lock) {
            if (shownAt != null && shownAt == revision) {
                revision += 1
                coverageOverlayFlow.value = null
            }
        }
    }

    fun clearIfHike(hikeId: HikeId) {
        synchronized(lock) {
            if (coverageOverlayFlow.value?.hikeId == hikeId) {
                revision += 1
                coverageOverlayFlow.value = null
            }
        }
    }
}
