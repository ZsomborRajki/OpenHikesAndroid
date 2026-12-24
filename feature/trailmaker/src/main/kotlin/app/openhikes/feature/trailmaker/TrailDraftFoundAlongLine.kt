package app.openhikes.feature.trailmaker

import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailPlaceAnchor
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Found [places], and where each stands along the line they were measured on. */
internal data class FoundPlacesAlongLine(
    val places: List<TrailPoint> = emptyList(),
    val anchors: Map<String, TrailPlaceAnchor> = emptyMap()
)

/**
 * Where the places and photos *Search This Area* found stand along the drawing, for their rows in
 * the sheet: measured once for each line, on [defaultDispatcher], because two hundred places along
 * three thousand segments are 600,000 projections, and a line changes with every leg that lands.
 *
 * An answer stays until the next one lands, so the list neither empties nor flickers meanwhile. One
 * that the drawing has moved on from is dropped, so it never lands on a newer line. A save does not
 * wait for these: it measures the line it writes.
 *
 * Called on the main thread only, like the [engine] it reads.
 */
internal class TrailDraftFoundAlongLine(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val defaultDispatcher: CoroutineDispatcher,
    private val onLanded: () -> Unit
) {
    private val placesAnswer = LatestAnswer(none = FoundPlacesAlongLine()) { places: List<TrailPoint>, line ->
        val context = currentCoroutineContext()
        FoundPlacesAlongLine(places, TrailPlaceOrder.anchors(places, line) { context.ensureActive() })
    }
    private val photosAnswer = LatestAnswer(none = emptyList(), measure = ::foundPhotoRows)

    val places: FoundPlacesAlongLine
        get() = placesAnswer.answer

    val photoRows: List<TrailFoundPhotoRow>
        get() = photosAnswer.answer

    /** Measures the drawing's places and the photo [spots] again if they or the line have changed. */
    fun refresh(spots: List<CommonsAreaPhotoGroup>) {
        val line = if (engine.places.isEmpty() && spots.isEmpty()) emptyList() else engine.routeCoordinates
        placesAnswer.ask(engine.places, line)
        photosAnswer.ask(spots, line)
    }

    /** Forgets every answer, one still being worked out included. */
    fun reset() {
        placesAnswer.reset()
        photosAnswer.reset()
    }

    private inner class LatestAnswer<T, A>(
        private val none: A,
        private val measure: suspend (List<T>, List<RouteCoordinate>) -> A
    ) {
        private var asked: Pair<List<T>, List<RouteCoordinate>>? = null
        private var job: Job? = null

        var answer: A = none
            private set

        fun ask(found: List<T>, line: List<RouteCoordinate>) {
            val question = found to line
            when {
                // Nothing to measure, and nothing of an earlier answer to keep.
                found.isEmpty() -> reset()
                question != asked -> {
                    asked = question
                    job?.cancel()
                    job = scope.launch {
                        // Cancelled with the job, so an answer to an older question never gets past here.
                        answer = withContext(defaultDispatcher) { measure(found, line) }
                        onLanded()
                    }
                }
            }
        }

        fun reset() {
            job?.cancel()
            job = null
            asked = null
            answer = none
        }
    }
}
