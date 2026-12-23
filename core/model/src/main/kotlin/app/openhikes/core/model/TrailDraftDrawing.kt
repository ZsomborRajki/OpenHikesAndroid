package app.openhikes.core.model

/**
 * Strokes settle in drawing order. Lift only unchanged additions, newest first, then lay them
 * down again against the current pins. This lets a second stroke follow the first's snapped end
 * without undoing an edit made while the squares were arriving.
 */
class TrailDraftDrawing(private val engine: TrailDraftEngine) {
    private class Held(val stroke: TrailStroke, val addition: TrailAddition)

    private val pending = ArrayDeque<Held>()
    val next: TrailStroke? get() = pending.firstOrNull()?.stroke

    fun hold(stroke: TrailStroke) {
        if (!stroke.isLine) return
        val immediate = !stroke.followsPaths || !engine.snapsToPaths
        val trace = if (pending.isEmpty() && immediate) TrailTrace.loose(stroke) else null
        place(stroke, trace, emptyList())
    }

    fun settle(trace: TrailTrace) {
        val first = pending.firstOrNull() ?: return
        relay { held -> trace.takeIf { held === first } }
    }

    /** Turning Follow Paths off settles all held strokes before the draft is written again. */
    fun settleWithoutPaths() {
        relay { TrailTrace.loose(it.stroke) }
    }

    /**
     * Stops waiting for paths for the held strokes, which nobody answered for. Unlike a stroke laid
     * down again, each keeps the line it is drawn with now, whatever was added or moved since.
     */
    fun refuseHeld(outage: TrailLegOutage) {
        pending.clear()
        engine.refuseHeldWays(outage)
    }

    private fun relay(resultFor: (Held) -> TrailTrace?) {
        val loop = engine.returnsToStart && pending.none { it.addition.closes }
        val lifted = pending.asReversed().mapNotNull { held ->
            engine.liftTrace(held.addition)?.let { held to it }
        }
        pending.clear()
        for ((held, points) in lifted.asReversed()) {
            place(held.stroke, resultFor(held), points)
        }
        if (loop) engine.setReturnsToStart(true)
    }

    private fun place(stroke: TrailStroke, trace: TrailTrace?, previous: List<TrailWaypoint>) {
        val answer = when {
            trace == null -> TrailTrace(listOf(TrailTracePiece(stroke.coordinates, true)))
            trace.pieces.none { it.coordinates.size > 1 } -> TrailTrace.loose(stroke)
            else -> trace
        }
        val addition = TrailTracePlan(engine, stroke, answer).plan(previous)
        engine.addTrace(addition, waiting = trace == null)
        if (trace == null) pending.addLast(Held(stroke, addition))
    }
}

internal fun TrailLegChoice.asLeg(id: String) = TrailLeg(
    id = id,
    ends = ends,
    coordinates = coordinates,
    distanceMeters = distanceMeters,
    travelTimeSeconds = travelTimeSeconds,
    snap = if (hasUncheckedAccess) TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK) else TrailLegSnap.Snapped
)
