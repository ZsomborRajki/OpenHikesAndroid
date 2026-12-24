package app.openhikes.core.model

/**
 * Strokes settle in drawing order. Lift only unchanged additions, newest first, then lay them
 * down again against the current pins. This lets a second stroke follow the first's snapped end
 * without undoing an edit made while the squares were arriving.
 *
 * A stroke the hiker has gone on from or changed is not lifted: it settles where it stands. Its
 * stops stay, no named place is added between them, and what is left of the line follows the paths
 * found for it, or keeps the shape it was drawn in ([TrailDraftEngine.settleHeldWays]).
 */
class TrailDraftDrawing(private val engine: TrailDraftEngine) {
    private val pending = ArrayDeque<TrailAddition>()

    /**
     * The stroke to look paths up for. One no leg of the route is left of is passed over: it stays
     * for when the stop that parted it is taken out again, and nothing waits for it until then.
     */
    val next: TrailStroke? get() = nextPending()?.stroke

    fun hold(stroke: TrailStroke) {
        if (!stroke.isLine) return
        val immediate = !stroke.followsPaths || !engine.snapsToPaths
        val trace = if (pending.isEmpty() && immediate) TrailTrace.loose(stroke) else null
        place(stroke, trace, emptyList())
    }

    fun settle(trace: TrailTrace) {
        val first = nextPending() ?: return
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

    private fun nextPending() = pending.firstOrNull(engine::awaitsPaths)

    private fun relay(resultFor: (TrailAddition) -> TrailTrace?) {
        val wasLoop = engine.returnsToStart
        val held = pending.toList()
        pending.clear()
        val lifted = held.asReversed().mapNotNull { line -> engine.liftTrace(line)?.let { line to it } }.toMap()
        // A loop no lifted line closed is the hiker's, and outlives having too few stops meanwhile.
        val loop = wasLoop && lifted.keys.none { it.closes }
        for (line in held) {
            val points = lifted[line]
            val result = resultFor(line)
            when {
                points != null -> {
                    place(line.stroke, result, points)
                    if (loop) engine.setReturnsToStart(true)
                }
                result != null -> engine.settleHeldWays(line, result)
                engine.holds(line) -> pending.addLast(line)
            }
        }
    }

    private fun place(stroke: TrailStroke, trace: TrailTrace?, previous: List<TrailWaypoint>) {
        val answer = when {
            trace == null -> TrailTrace(listOf(TrailTracePiece(stroke.coordinates, true)))
            trace.pieces.none { it.coordinates.size > 1 } -> TrailTrace.loose(stroke)
            else -> trace
        }
        val addition = TrailTracePlan(engine, stroke, answer).plan(previous)
        engine.addTrace(addition, waiting = trace == null)
        if (trace == null) pending.addLast(addition)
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
