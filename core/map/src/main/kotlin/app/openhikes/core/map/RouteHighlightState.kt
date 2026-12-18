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
 * screen has asked for since. A screen holds its pin through a [RouteHighlightPin] from [pin], which
 * keeps that revision for it.
 *
 * There is no way to take off whatever pin is on the map. Nav3 clears a popped entry's ViewModel
 * only after the screen beneath it has taken the map back and put its own pin back, so a closing
 * screen that took off whatever was there would take that pin away.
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

    /**
     * Moves the pin to [highlight] only if it is still the one asked for at [placedAt].
     *
     * @return The revision naming this asking, or `null` if another screen has moved or cleared the
     *   pin since and it was left alone.
     */
    fun moveIfPlacedAt(placedAt: Long?, highlight: MapRouteHighlight): Long? = synchronized(lock) {
        if (placedAt == null || placedAt != revision) return@synchronized null
        revision += 1
        highlightState.value = highlight
        revision
    }

    /** A hold on the pin for one screen — see [RouteHighlightPin]. */
    fun pin(): RouteHighlightPin = RouteHighlightPin(this)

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

/**
 * One screen's hold on the shared [RouteHighlightState] pin: [move] places it, [follow] moves it
 * only while it is still the one this hold placed, and [clear] takes off only the pin this hold
 * placed last, leaving one another screen has placed since. Used from the main thread only, as a
 * ViewModel's map work is.
 */
class RouteHighlightPin internal constructor(private val state: RouteHighlightState) {
    private var placedAt: Long? = null

    fun move(highlight: MapRouteHighlight) {
        placedAt = state.move(highlight)
    }

    /**
     * Moves the pin this hold placed last to [highlight], and leaves the pin alone if another screen
     * has moved or cleared it since. A screen covered by one that placed no pin of its own keeps
     * its pin moving this way, without taking over a pin the screen above has placed.
     */
    fun follow(highlight: MapRouteHighlight) {
        state.moveIfPlacedAt(placedAt = placedAt, highlight = highlight)?.let { placedAt = it }
    }

    fun clear() {
        state.clear(placedAt = placedAt)
        placedAt = null
    }
}
