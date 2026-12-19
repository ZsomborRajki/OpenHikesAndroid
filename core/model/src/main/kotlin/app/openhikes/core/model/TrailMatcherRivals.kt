package app.openhikes.core.model

import java.util.PriorityQueue
import kotlin.math.max
import kotlin.math.min

/**
 * Whether a leg settled from distance evidence with an error had another way to go.
 *
 * Inside a count's error every path is as likely as any other, so the Viterbi pass can no longer
 * tell two of them apart by length, and the fixes' scatter alone picks one: a fix 3 m off a spur
 * scores a little worse than one on the trail beside it, and that was enough to settle a leg on
 * a walk out two dead ends and back while the hiker had been to the viewpoint up the spur. So a
 * leg settled with such evidence is checked against every option of every pairing of the
 * candidates its fixes could well have been on, not only the best of each. A path that fits the
 * evidence too, and goes somewhere the chosen one does not, or leaves out somewhere the chosen one
 * goes (a node more than [MINIMUM_SEPARATION_METERS] from the other's line), leaves the leg for
 * review, with both offered. A path that only goes back and forth over the chosen line does not:
 * walking one stretch three times over is no likelier a walk than the one chosen, and it would
 * draw nothing the chosen line does not.
 *
 * ## Walks the matcher cannot draw
 *
 * The matcher only draws simple paths, turning at most on the fixes' own edges. A hiker who went
 * up a viewpoint spur and back in the middle of a gap walked none of them: the count is longer
 * than the way they went, too long for it, and so it settled whichever other path happened to be
 * that long, a branch they never set foot on. So the walk to a dead end and back from anywhere
 * along the way counts as a rival too ([deadEndRival]): when the shortest way through the dead
 * end's junction, there and back to its end, fits the evidence, and either the way through the
 * junction goes somewhere the chosen line does not, or the chosen line goes somewhere that walk
 * does not (a turn of its own, out along another trail and back). When the chosen line is that
 * way, drawing it only leaves the detour out, as GPS alone does, so it is no rival. (A leg whose count no path
 * fits at all, a loop walked in the gap for one, is never settled; see [TrailMatcherLegs].)
 *
 * This runs at Stop, for sparse legs with such evidence only, over at most
 * [TrailMatcher.MAXIMUM_CANDIDATES_PER_FIX] squared pairings, plus two searches bounded by the
 * evidence's longest distance.
 */
internal object TrailMatcherRivals {
    const val MINIMUM_SEPARATION_METERS = TrailMatcher.MINIMUM_DECLINED_DETOUR_METERS

    private const val PLAUSIBLE_FIX_SIGMAS = 2.0

    /** The fixes and candidates of one settled leg. */
    class Leg(
        val from: RecordingPoint,
        val to: RecordingPoint,
        val starts: List<TrailMatcherCandidate>,
        val ends: List<TrailMatcherCandidate>,
        val chosenStart: TrailMatcherCandidate,
        val chosenEnd: TrailMatcherCandidate
    )

    /**
     * Another walk between the fixes of a settled [leg] that fits [parameters]' evidence as well
     * as [chosen] does and goes somewhere it does not, or `null`. Only for a sparse leg with
     * ranged evidence; any other leg has none.
     */
    fun rivalWithinEvidence(
        index: TrailGraphIndex,
        leg: Leg,
        parameters: TrailMatcherTransitionParameters,
        chosen: TrailMatcherTransition
    ): TrailMatcherTransitionAlternative? {
        if (!parameters.isSparse || !parameters.hasUncertainEvidence) return null
        return pathRival(index, leg, parameters, chosen) ?: deadEndRival(index, leg, parameters, chosen)
    }

    /**
     * Another way across a leg settled from ranged [evidence] that leaves it for review, or `null`.
     *
     * Evidence reaches a leg only where GPS alone leaves it open, or settles it on a path the
     * evidence rules out across its wide range ([TrailMatcherLegs.evidenceThatActs]); elsewhere GPS
     * alone's save stands and this is never asked. First, any path that fits the evidence as well
     * ([rivalWithinEvidence]). Then, since a count can be wrong by more than it states (a gap
     * steeper than its calibration, a rest inside it), where GPS alone would have asked, or drawn
     * nothing, every rival is checked across the wide range. A leg GPS alone settled elsewhere has
     * had GPS's way ruled out already; it is checked again here, against the chosen line's own
     * ends, so it is offered beside the chosen path should it still fit. [gpsAlone] gives GPS
     * alone's confident way across the leg, or `null`; it is only asked for a leg that reaches this
     * point.
     */
    fun rivalOfSettledLeg(
        index: TrailGraphIndex,
        leg: Leg,
        parameters: TrailMatcherTransitionParameters,
        evidence: GapDistanceEvidence,
        chosen: TrailMatcherTransition,
        gpsAlone: () -> TrailMatcherTransition?
    ): TrailMatcherTransitionAlternative? {
        rivalWithinEvidence(index, leg, parameters, chosen)?.let { return it }
        val gpsWay = gpsAlone()
        val wide = TrailMatcher.transitionParameters(leg.from, leg.to, evidence.widened())
        return when {
            gpsWay == null -> rivalWithinEvidence(index, leg, wide, chosen)
            !differ(gpsWay.coordinates, chosen.coordinates) -> null
            else -> gpsWay.asAlternative().takeIf { fitsWithinFixes(gpsWay.distanceMeters, wide) }
        }
    }

    /** [transition] offered for review beside [rival], each as one alternative. */
    fun reviewedBeside(transition: TrailMatcherTransition, rival: TrailMatcherTransitionAlternative) =
        transition.copy(alternatives = listOf(transition.asAlternative(), rival))

    private fun pathRival(
        index: TrailGraphIndex,
        leg: Leg,
        parameters: TrailMatcherTransitionParameters,
        chosen: TrailMatcherTransition
    ): TrailMatcherTransitionAlternative? {
        val plausibleEnds = leg.ends.plausibleFor(leg.to)
        return leg.starts.plausibleFor(leg.from).asSequence()
            .flatMap { start -> plausibleEnds.asSequence().map { end -> start to end } }
            .flatMap { (start, end) -> TrailMatcherRouting.options(index, start, end, parameters).asSequence() }
            .firstOrNull { rival ->
                fitsWithinFixes(rival.distanceMeters, parameters) && differ(rival.coordinates, chosen.coordinates)
            }
    }

    /**
     * The shortest walk from the chosen start through a junction, to the end of a dead end there
     * and back, and on to the chosen end, when it fits the evidence and its way through the
     * junction leaves the chosen line; see the class header.
     */
    private fun deadEndRival(
        index: TrailGraphIndex,
        leg: Leg,
        parameters: TrailMatcherTransitionParameters,
        chosen: TrailMatcherTransition
    ): TrailMatcherTransitionAlternative? {
        val reach = reachOf(parameters)
        val fromStart = Reach(index, leg.chosenStart, reach)
        val toEnd = Reach(index, leg.chosenEnd, reach)
        return fromStart.costs.asSequence().flatMap { (junction, there) ->
            val through = there + (toEnd.costs[junction] ?: Double.POSITIVE_INFINITY)
            val way = if (through <= reach) {
                fromStart.line(junction) + toEnd.line(junction).asReversed().drop(1)
            } else {
                emptyList()
            }
            fittingDeadEnds(index, junction, through, parameters).mapNotNull { spur ->
                val walk = fromStart.line(junction) + spur.line.drop(1) + spur.line.asReversed().drop(1) +
                    toEnd.line(junction).asReversed().drop(1)
                TrailMatcherTransitionAlternative(
                    distanceMeters = through + 2 * spur.meters,
                    coordinates = walk,
                    trailNames = emptyList()
                ).takeIf { departs(way, chosen.coordinates) || departs(chosen.coordinates, walk) }
            }
        }.firstOrNull()
    }

    /** The dead ends at [junction] whose walk there and back, on top of [through], fits the evidence. */
    private fun fittingDeadEnds(
        index: TrailGraphIndex,
        junction: Long,
        through: Double,
        parameters: TrailMatcherTransitionParameters
    ): Sequence<DeadEnd> = if (through > reachOf(parameters)) {
        emptySequence()
    } else {
        index.adjacency[junction].orEmpty().asSequence()
            .mapNotNull { first -> DeadEnd.along(index, junction, first, (reachOf(parameters) - through) / 2) }
            .filter { fitsWithinFixes(through + 2 * it.meters, parameters) }
    }

    /** Shortest distances from a candidate to every node within [limit], and the way to each. */
    private class Reach(private val index: TrailGraphIndex, private val from: TrailMatcherCandidate, limit: Double) {
        val costs = HashMap<Long, Double>()
        private val previous = HashMap<Long, Long>()

        init {
            val frontier = PriorityQueue<Pair<Double, Long>>(compareBy { it.first })
            for (endpoint in index.endpoints(from.edgeIndex, from.offsetMeters)) {
                if (endpoint.cost <= limit && endpoint.cost < (costs[endpoint.nodeId] ?: Double.POSITIVE_INFINITY)) {
                    costs[endpoint.nodeId] = endpoint.cost
                    frontier.add(endpoint.cost to endpoint.nodeId)
                }
            }
            while (frontier.isNotEmpty()) {
                val (cost, node) = frontier.poll()
                if (cost > (costs[node] ?: Double.POSITIVE_INFINITY)) continue
                for (next in index.adjacency[node].orEmpty()) {
                    val nextCost = cost + next.cost
                    if (nextCost <= limit && nextCost < (costs[next.nodeId] ?: Double.POSITIVE_INFINITY)) {
                        costs[next.nodeId] = nextCost
                        previous[next.nodeId] = node
                        frontier.add(nextCost to next.nodeId)
                    }
                }
            }
        }

        /** The way from the candidate to [node]: its projection, then every node on the way. */
        fun line(node: Long): List<GeoCoordinate> {
            val nodes = generateSequence(node) { previous[it] }.toList().asReversed()
            return listOf(from.projectedCoordinate) + nodes.mapNotNull { index.nodes[it]?.coordinate }
        }
    }

    /** Candidates within two standard deviations of [point]'s accuracy: where the fix could well have been. */
    private fun List<TrailMatcherCandidate>.plausibleFor(point: RecordingPoint): List<TrailMatcherCandidate> {
        val sigma = max(TrailMatcher.MINIMUM_SIGMA_METERS, point.horizontalAccuracyMeters)
        return filter { it.offRouteMeters <= PLAUSIBLE_FIX_SIGMAS * sigma }
    }

    private fun TrailMatcherTransition.asAlternative() = TrailMatcherTransitionAlternative(
        distanceMeters = distanceMeters,
        coordinates = coordinates,
        trailNames = trailNames.sorted()
    )
}

/**
 * Whether two walks differ: either reaches more than [TrailMatcherRivals.MINIMUM_SEPARATION_METERS]
 * from the other. One that only goes back and forth over the other's line does not.
 */
private fun differ(rival: List<GeoCoordinate>, chosen: List<GeoCoordinate>): Boolean =
    departs(rival, chosen) || departs(chosen, rival)

/**
 * Whether a rival walk of [meters] fits the evidence: within its range, give or take the fixes'
 * accuracy, since where each fix really was moves the walk's ends. A rival only ever leaves a leg
 * for review, so it gets the benefit of the doubt.
 */
internal fun fitsWithinFixes(meters: Double, parameters: TrailMatcherTransitionParameters): Boolean =
    parameters.distanceError(meters) <= parameters.startEndpointTolerance + parameters.endEndpointTolerance

/** The longest walk a rival may be, by [fitsWithinFixes]. */
private fun reachOf(parameters: TrailMatcherTransitionParameters): Double =
    parameters.expectedMaximum + parameters.startEndpointTolerance + parameters.endEndpointTolerance

/** A stretch of [meters] from a junction to a node with no other way on, its nodes along [line]. */
private class DeadEnd(val meters: Double, val line: List<GeoCoordinate>) {
    companion object {
        /**
         * The stretch from [junction] along [first] to a node with no other way on, through nodes
         * with exactly one, within [limit] meters; `null` when it leads on, or further.
         */
        fun along(index: TrailGraphIndex, junction: Long, first: TrailGraphIndex.Adjacency, limit: Double): DeadEnd? {
            val line = ArrayList<GeoCoordinate>()
            index.nodes[junction]?.coordinate?.let(line::add)
            var previous = junction
            var meters = 0.0
            var step: TrailGraphIndex.Adjacency? = first.takeIf { it.cost <= limit && it.nodeId != junction }
            var found: DeadEnd? = null
            while (step != null && found == null) {
                val here: TrailGraphIndex.Adjacency = step
                meters += here.cost
                index.nodes[here.nodeId]?.coordinate?.let(line::add)
                val onward = index.adjacency[here.nodeId].orEmpty().filter { it.edgeIndex != here.edgeIndex }
                if (onward.isEmpty()) found = DeadEnd(meters, line)
                step = onward.singleOrNull()?.takeIf {
                    it.nodeId != previous && it.nodeId != junction && meters + it.cost <= limit
                }
                previous = here.nodeId
            }
            return found
        }
    }
}

/** Whether [rival] reaches more than [TrailMatcherRivals.MINIMUM_SEPARATION_METERS] from [chosen]. */
private fun departs(rival: List<GeoCoordinate>, chosen: List<GeoCoordinate>): Boolean =
    rival.any { distanceToLine(it, chosen) > TrailMatcherRivals.MINIMUM_SEPARATION_METERS }

private fun distanceToLine(coordinate: GeoCoordinate, line: List<GeoCoordinate>): Double {
    if (line.size <= 1) {
        return line.firstOrNull()?.let { RouteGeometry.distanceMeters(coordinate, it) } ?: Double.POSITIVE_INFINITY
    }
    var nearest = Double.POSITIVE_INFINITY
    for (i in 1 until line.size) {
        nearest = min(nearest, RouteGeometry.project(coordinate, line[i - 1], line[i]).offRouteMeters)
    }
    return nearest
}
