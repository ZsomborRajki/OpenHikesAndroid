package app.openhikes.core.model

import kotlin.math.abs

/**
 * Junctions found along a line by [TrailJunctionFinder], and whether the graph they were read from
 * covered all of it.
 *
 * [isPartial] means the graph lacked ground the line crosses, so a fork there is missing rather
 * than absent and a later read (an area downloaded, the network back) can add it. [awaitsNetwork]
 * means some of that ground could not be fetched, which the network coming back can fill.
 */
data class TrailJunctionRead(
    val junctions: List<TrailJunction>,
    val isPartial: Boolean = false,
    val awaitsNetwork: Boolean = false,
    /** Whether any trail graph was read for the line, so "no junctions" means none were found. */
    val hasGraph: Boolean = true
) {
    /** How much of the line [junctions] speak for, which the hiker is told while warnings are on. */
    val coverage: TrailJunctionCoverage
        get() = when {
            !hasGraph && junctions.isEmpty() -> TrailJunctionCoverage.NONE
            isPartial || !hasGraph -> TrailJunctionCoverage.PARTIAL
            else -> TrailJunctionCoverage.COMPLETE
        }
}

/**
 * How much of a followed line its junction warnings were read for. Without a trail graph nothing
 * is announced, which is not the same as a trail with no forks, so the hiker is told.
 */
enum class TrailJunctionCoverage {
    /** Not read yet, or warnings are off. */
    UNKNOWN,

    /** Read off the graph for the whole line. */
    COMPLETE,

    /** Read on part of the graph: forks where it is missing go unannounced until it arrives. */
    PARTIAL,

    /** No graph for the line at all, so no junction is announced. */
    NONE
}

/**
 * Where the trail being followed meets another, read off the walkable [TrailGraph], and what to do
 * at each to stay on it, in both directions of travel.
 *
 * A junction is a fork [TrailForks] finds the line passing: a node three or more trails leave,
 * counted by neighboring node, so a way split where its tags change, a way drawn twice over the
 * same nodes, and a road crossing are not forks, and routing squares keep ways whole with their
 * OpenStreetMap node IDs, so a square's edge adds none. A pass counts when the line both arrives
 * along one of the fork's ways and leaves along another, each within [WAY_AGREEMENT_DEGREES], and a
 * way laid over another with nodes of its own ([DUPLICATE_WAY_DEGREES]) is not a choice: a recording
 * across a meadow, or on a road the graph does not hold, says nothing there. Only the walked runs
 * are searched, and a junction closer than [ARM_METERS] to a run's end (a pause, a `<trkseg>`
 * break, or the route's start or end) is skipped, because the line's direction there cannot be
 * read. Each pass is its own junction, so a fork walked by twice on an out-and-back or loop is
 * announced each time with what to do then.
 *
 * Nothing is said where the line goes straight on and every other way leaves wide of it; *keep
 * left* / *keep right* / *straight on* where two or more ways go on ahead, so a hiker going
 * straight through a Y is warned; otherwise the turn by its angle. A guessed bend is never
 * presented as a junction: without a graph there are none. Ported from iOS `TrailJunctionFinder`.
 */
object TrailJunctionFinder {
    const val NODE_REACH_METERS = TrailForks.NODE_REACH_METERS
    const val ARM_METERS = 25.0
    const val MINIMUM_ARM_METERS = 4.0
    const val WAY_AGREEMENT_DEGREES = 45.0
    const val STRAIGHT_DEGREES = 30.0
    const val COMPETING_DEGREES = 60.0
    const val AHEAD_DEGREES = 75.0
    const val SHARP_DEGREES = 120.0

    /**
     * A way leaving a node closer than this to the line's way in or out is that way drawn twice (a
     * way with nodes of its own laid over it), not a choice: about 2 m apart at [ARM_METERS]. Kept
     * this narrow because a real Y can open slowly: one 8 degrees wide is 14 m across after 100 m.
     */
    const val DUPLICATE_WAY_DEGREES = 5.0

    /**
     * A walked leg longer than this is a straight line across a gap or a jump in a corrupt file:
     * no fork is looked for along it, so its ground is not fetched.
     */
    const val MAXIMUM_SEARCHED_LEG_METERS = 5_000.0

    /** Most junctions one line is given: bounds a corrupt line or a park of paths. */
    const val JUNCTION_BUDGET = 500
    private const val FORK_DEGREE = 3
    private const val HALF_TURN_DEGREES = 180.0
    private const val FULL_TURN_DEGREES = 360.0

    /**
     * The walked stretches of [profile] whose graph its junctions are read from: each walked run,
     * cut where a leg is too long to search (a straight line across a gap), so the graph is never
     * fetched for ground nobody walked.
     */
    fun corridorRuns(profile: RouteProfile): List<List<GeoCoordinate>> {
        val coordinates = profile.coordinates
        val runs = ArrayList<List<GeoCoordinate>>()
        for (walked in profile.trailRuns.walkedRuns) {
            val current = ArrayList<GeoCoordinate>()
            for (index in walked) {
                val point = coordinates[index]
                val previous = current.lastOrNull()
                val breaks = !Mercator.isRepresentable(point.latitude, point.longitude) ||
                    (previous != null && RouteGeometry.distanceMeters(previous, point) > MAXIMUM_SEARCHED_LEG_METERS)
                if (breaks && current.size > 1) runs.add(current.toList())
                if (breaks) current.clear()
                if (Mercator.isRepresentable(point.latitude, point.longitude)) current.add(point)
            }
            if (current.size > 1) runs.add(current.toList())
        }
        return runs
    }

    /**
     * Every junction along [profile]'s line that something should be said about, ordered by
     * distance. [checkActive] is called between passes so a cancelled read stops early.
     */
    fun junctions(profile: RouteProfile, graph: TrailGraph, checkActive: () -> Unit = {}): List<TrailJunction> {
        val network = networkFor(profile, graph) ?: return emptyList()
        val result = ArrayList<TrailJunction>()
        val runs = profile.trailRuns.walkedRuns
        for (pass in TrailForks.passes(profile, network)) {
            checkActive()
            junctionAt(pass, runs, profile, network)?.let(result::add)
            if (result.size == JUNCTION_BUDGET) break
        }
        return result
    }

    /**
     * [found] plus each of [earlier] it does not find again within
     * [JunctionAnnouncer.SAME_JUNCTION_METERS], where the new read could not reach: on [uncovered]
     * ground when the read names it, anywhere when [isPartial] without naming it. A read that could
     * not reach some ground (an area removed, a copy evicted out of signal) says nothing about the
     * forks there; a read that reached everything stands on its own.
     */
    fun keepingEarlier(
        found: List<TrailJunction>,
        earlier: List<TrailJunction>,
        isPartial: Boolean,
        uncovered: List<ClosedFloatingPointRange<Double>> = emptyList()
    ): List<TrailJunction> {
        val kept = earlier.filter { old ->
            val unreached = uncovered.any { old.distanceMeters in it } || (isPartial && uncovered.isEmpty())
            unreached &&
                found.none { abs(it.distanceMeters - old.distanceMeters) <= JunctionAnnouncer.SAME_JUNCTION_METERS }
        }
        return if (kept.isEmpty()) found else (found + kept).sortedBy { it.distanceMeters }.take(JUNCTION_BUDGET)
    }

    /**
     * What a hiker arriving on [headingDegrees] does to leave by [exitDegrees] rather than by any
     * of [othersDegrees], or `null` when going straight on is obvious.
     */
    fun maneuver(headingDegrees: Double, exitDegrees: Double, othersDegrees: List<Double>): JunctionManeuver? {
        val turn = relativeAngle(exitDegrees, headingDegrees)
        val alternatives = othersDegrees.map { relativeAngle(it, headingDegrees) }
        if (abs(turn) <= STRAIGHT_DEGREES && alternatives.all { abs(it) >= COMPETING_DEGREES }) return null
        val ahead = (alternatives + turn).filter { abs(it) <= AHEAD_DEGREES }
        return when {
            abs(turn) <= AHEAD_DEGREES && ahead.size > 1 -> when {
                turn <= ahead.min() -> JunctionManeuver.KEEP_LEFT
                turn >= ahead.max() -> JunctionManeuver.KEEP_RIGHT
                else -> JunctionManeuver.STRAIGHT
            }
            abs(turn) <= STRAIGHT_DEGREES -> JunctionManeuver.STRAIGHT
            abs(turn) <= SHARP_DEGREES -> if (turn < 0.0) JunctionManeuver.TURN_LEFT else JunctionManeuver.TURN_RIGHT
            turn < 0.0 -> JunctionManeuver.SHARP_LEFT
            else -> JunctionManeuver.SHARP_RIGHT
        }
    }

    /** [bearingDegrees] seen by a hiker facing [headingDegrees]: negative to the left, in `[-180, 180)`. */
    fun relativeAngle(bearingDegrees: Double, headingDegrees: Double): Double {
        val delta = (bearingDegrees - headingDegrees) % FULL_TURN_DEGREES
        return when {
            delta < -HALF_TURN_DEGREES -> delta + FULL_TURN_DEGREES
            delta >= HALF_TURN_DEGREES -> delta - FULL_TURN_DEGREES
            else -> delta
        }
    }

    private fun networkFor(profile: RouteProfile, graph: TrailGraph): TrailForkNetwork? =
        if (profile.coordinates.size < 2 || graph.isEmpty) {
            null
        } else {
            TrailForkNetwork(graph).takeIf { it.forkNodes.isNotEmpty() }
        }

    private fun junctionAt(
        pass: TrailForks.Pass,
        runs: List<IntRange>,
        profile: RouteProfile,
        network: TrailForkNetwork
    ): TrailJunction? {
        val along = pass.distanceMeters
        // The walked run the pass lies inside, at least an arm from either end: the line's way in
        // and way out cannot be read across a pause, a `<trkseg>` break, or the route's ends.
        val run = runs.firstOrNull { candidate ->
            along - profile.distances[candidate.first] >= ARM_METERS &&
                profile.distances[candidate.last] - along >= ARM_METERS
        }
        val node = if (run != null) network.nodes[pass.nodeId] else null
        val ways = node?.let { TrailForkArms.bearings(network, it) }.orEmpty()
        return if (run == null || node == null || ways.size < FORK_DEGREE) {
            null
        } else {
            // From the node rather than from where the line passed it: a recording a few meters to
            // one side, read from there, can point its way on at the neighboring arm.
            val before = coordinateInRun(profile, run, along - ARM_METERS)
            val after = coordinateInRun(profile, run, along + ARM_METERS)
            junctionFromWays(
                along = along,
                lineIn = RouteGeometry.bearing(from = before, to = node.coordinate),
                lineOut = RouteGeometry.bearing(from = node.coordinate, to = after),
                ways = ways
            )
        }
    }

    private fun junctionFromWays(along: Double, lineIn: Double, lineOut: Double, ways: List<Double>): TrailJunction? {
        val arrival = closestWay(ways, lineIn + HALF_TURN_DEGREES)
        val exit = closestWay(ways, lineOut)
        return if (arrival == null || exit == null) {
            null
        } else {
            val arrivalWay = ways[arrival]
            val exitWay = ways[exit]
            // A line turning back at the node arrives and leaves along one way. Two ways a few
            // degrees apart are still two: a switchback's legs leave its node almost side by side.
            val follows = arrival != exit
            val others = ways.filterIndexed { index, bearing ->
                follows &&
                    index != arrival &&
                    index != exit &&
                    RouteGeometry.bearingDifference(bearing, arrivalWay) >= DUPLICATE_WAY_DEGREES &&
                    RouteGeometry.bearingDifference(bearing, exitWay) >= DUPLICATE_WAY_DEGREES
            }
            val towardsEnd = others.takeIf { it.isNotEmpty() }?.let { maneuver(lineIn, exitWay, it) }
            val towardsStart = others.takeIf { it.isNotEmpty() }
                ?.let { maneuver(lineOut + HALF_TURN_DEGREES, arrivalWay, it) }
            if (towardsEnd == null && towardsStart == null) {
                null
            } else {
                TrailJunction(distanceMeters = along, towardsEnd = towardsEnd, towardsStart = towardsStart)
            }
        }
    }

    private fun closestWay(ways: List<Double>, wantedDegrees: Double): Int? {
        var best: Int? = null
        var bestDifference = Double.POSITIVE_INFINITY
        for (index in ways.indices) {
            val difference = RouteGeometry.bearingDifference(ways[index], wantedDegrees)
            if (difference < bestDifference) {
                bestDifference = difference
                best = index
            }
        }
        return best?.takeIf { bestDifference <= WAY_AGREEMENT_DEGREES }
    }

    private fun coordinateInRun(profile: RouteProfile, run: IntRange, target: Double): GeoCoordinate {
        val distances = profile.distances
        val coordinates = profile.coordinates
        return when {
            target <= distances[run.first] -> coordinates[run.first]
            target >= distances[run.last] -> coordinates[run.last]
            else -> {
                var low = run.first
                var high = run.last
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (distances[mid] < target) low = mid + 1 else high = mid
                }
                val upper = low.coerceIn(run.first + 1, run.last)
                val lower = upper - 1
                val span = distances[upper] - distances[lower]
                if (span <= 0.0) {
                    coordinates[upper]
                } else {
                    val fraction = (target - distances[lower]) / span
                    RouteGeometry.interpolate(coordinates[lower], coordinates[upper], fraction)
                }
            }
        }
    }
}

/** The directions the trails leaving a fork take, read a short arm out along each. */
private object TrailForkArms {
    private const val ARM = TrailJunctionFinder.ARM_METERS

    /**
     * The bearing of each trail leaving [node], read [ARM] meters along it through nodes that join
     * nothing else, or where it first meets another fork or ends. A dead end shorter than
     * [TrailJunctionFinder.MINIMUM_ARM_METERS] is a mapping stub, not a choice, and is left out.
     */
    fun bearings(network: TrailForkNetwork, node: TrailGraphNode): List<Double> =
        network.neighbors[node.id].orEmpty().mapNotNull { bearing(network, node, it) }

    private fun bearing(network: TrailForkNetwork, origin: TrailGraphNode, firstId: Long): Double? {
        var previous = origin
        var current = network.nodes[firstId] ?: return null
        var walked = 0.0
        var edge = RouteGeometry.distanceMeters(previous.coordinate, current.coordinate)
        while (walked + edge < ARM) {
            val onward = network.neighbors[current.id]
            val nextId = if (onward != null && onward.size == 2) onward.firstOrNull { it != previous.id } else null
            val next = if (nextId != null && nextId != origin.id) network.nodes[nextId] else null
            if (next == null) break
            walked += edge
            edge = RouteGeometry.distanceMeters(current.coordinate, next.coordinate)
            previous = current
            current = next
        }
        val length = walked + edge
        val isDeadEnd = network.neighbors[current.id].orEmpty().size <= 1
        return if (length < TrailJunctionFinder.MINIMUM_ARM_METERS && isDeadEnd) {
            null
        } else {
            val end = if (length > ARM && edge > 0.0) {
                RouteGeometry.interpolate(previous.coordinate, current.coordinate, (ARM - walked) / edge)
            } else {
                current.coordinate
            }
            RouteGeometry.bearing(from = origin.coordinate, to = end)
        }
    }
}
