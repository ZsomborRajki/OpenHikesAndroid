package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Isolated high-frequency holder for the active map route scrub/follow highlight marker so
 * scrubbing an elevation chart never recomposes root shell or detail layouts.
 *
 * The pin is shared: the hike's screen, a walk's summary, the photo viewer and a community trail's
 * preview each place it. [move] names each asking with a revision, so a screen that places the pin
 * only while it is up can take *its* pin with it ([clear] with `placedAt`) and leave one another
 * screen has asked for since.
 */
@Singleton
class RouteHighlightState @Inject constructor() {
    private val lock = Any()
    private val highlightState = MutableStateFlow<MapRouteHighlight?>(null)
    private var revision = 0L

    val highlight: StateFlow<MapRouteHighlight?> = highlightState.asStateFlow()

    /**
     * Moves the pin to [highlight], or takes it off with `null`.
     *
     * @return The revision naming this asking — see [clear].
     */
    fun move(highlight: MapRouteHighlight?): Long = synchronized(lock) {
        revision += 1
        highlightState.value = highlight
        revision
    }

    fun clear() {
        move(null)
    }

    /**
     * Takes the pin off if it is still the one asked for at [placedAt], and leaves it where any
     * screen has moved or cleared it since.
     */
    fun clear(placedAt: Long?) {
        synchronized(lock) {
            if (placedAt != null && placedAt == revision) {
                revision += 1
                highlightState.value = null
            }
        }
    }

    fun clearIfHike(hikeId: HikeId) {
        synchronized(lock) {
            if (highlightState.value?.hikeId == hikeId) {
                revision += 1
                highlightState.value = null
            }
        }
    }
}
