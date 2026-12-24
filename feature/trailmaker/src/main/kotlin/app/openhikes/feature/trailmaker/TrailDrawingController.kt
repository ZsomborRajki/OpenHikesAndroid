package app.openhikes.feature.trailmaker

import app.openhikes.core.common.HikeTitle
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.model.TrailDraftDrawing
import app.openhikes.core.model.TrailDraftEngine
import app.openhikes.core.model.TrailGraphIndex
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.model.TrailStrokeMatcher
import app.openhikes.core.model.TrailTrace
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Serializes graph reads while the draft immediately owns every stroke, including queued ones. */
internal class TrailDrawingController(
    private val scope: CoroutineScope,
    private val engine: TrailDraftEngine,
    private val graph: TrailGraphProvider,
    private val ground: TrailStopGround,
    private val dispatcher: CoroutineDispatcher,
    private val onChanged: () -> Unit
) {
    private var drawing = TrailDraftDrawing(engine)
    private val dragging = MutableStateFlow(false)
    private var reader: Job? = null
    private var reading: TrailStroke? = null
    val pending get() = drawing.next != null

    fun updateDrag() {
        dragging.value = engine.drag != null
    }

    fun add(stroke: TrailStroke) {
        drawing.hold(stroke)
        onChanged()
        resume()
    }

    fun routingChanged() {
        if (!pending) return
        pause()
        if (engine.snapsToPaths) resume() else drawing.settleWithoutPaths()
    }

    /**
     * After an edit: ends a read for a stroke no leg is left of, so that a save does not wait for
     * it, and reads one that is back on the route.
     */
    fun routeChanged() {
        if (reading !== drawing.next) pause()
        resume()
    }

    /** Stops matching the strokes still held, and keeps them exactly as they were drawn. */
    fun refuseUnmatched() {
        pause()
        drawing.refuseHeld(TrailLegOutage.UNAVAILABLE)
    }

    fun resume() {
        if (!pending || reader?.isActive == true) return
        reader = scope.launch {
            while (true) {
                val stroke = drawing.next ?: break
                reading = stroke
                val network = network()
                val revision = graph.coverageRevision
                val trace = withContext(dispatcher) { trace(stroke, network) }
                // The drag owns an index. Inserting a named stop could move that index under the finger.
                dragging.first { !it }
                if (network == network() && revision == graph.coverageRevision) {
                    drawing.settle(trace)
                    reading = drawing.next
                    onChanged()
                }
            }
        }
    }

    private fun network() = engine.travelMode.trailGraphNetwork.takeIf { engine.snapsToPaths }

    suspend fun awaitSettled() {
        reader?.join()
    }

    fun pause() {
        reader?.cancel()
        reader = null
        reading = null
    }

    /** Forgets the strokes still held: the drawing they are on is gone, and the next is not theirs. */
    fun clear() {
        pause()
        drawing = TrailDraftDrawing(engine)
    }

    private suspend fun trace(stroke: TrailStroke, network: TrailGraphIndex.Network?): TrailTrace {
        if (network == null || !stroke.followsPaths || !graph.isAvailable) return TrailTrace.loose(stroke)
        val assembled = try {
            graph.assembledGraphForRuns(listOf(stroke.coordinates), stroke.reachMeters).graph
        } catch (_: IOException) {
            null
        }
        val trace = if (assembled == null || assembled.isEmpty) {
            TrailTrace.loose(stroke)
        } else {
            TrailStrokeMatcher(TrailGraphIndex(assembled, network)).match(stroke)
        }
        return if (trace.pieces.any { it.matched }) {
            try {
                val places = ground.placesAlong(trace.line).map { row ->
                    row.copy(place = row.place.copy(name = HikeTitle.bounded(row.place.name).orEmpty()))
                }
                trace.copy(places = places)
            } catch (_: IOException) {
                trace
            }
        } else {
            trace
        }
    }
}
