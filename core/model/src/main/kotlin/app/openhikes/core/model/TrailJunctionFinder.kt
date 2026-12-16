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
    val awaitsNetwork: Boolean = false
)

/**
 * Where the trail being followed meets another, read off the walkable [TrailGraph], and what to do
 * at each to stay on it, in both directions of travel.
 *
 * A junction is a node three or more trails leave (see [TrailJunctionNetwork] for what does not
 * count). The line counts as passing one when it comes within [NODE_REACH_METERS] and both arrives
 * along one of its ways and leaves along another, each within [WAY_AGREEMENT_DEGREES]: a recording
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
    const val NODE_REACH_METERS = 15.0
    const val ARM_METERS = 25.0
    const val MINIMUM_ARM_METERS = 4.0
    const val WAY_AGREEMENT_DEGREES = 45.0
    const val STRAIGHT_DEGREES = 30.0
    const val COMPETING_DEGREES = 60.0
    const val AHEAD_DEGREES = 75.0
    const val SHARP_DEGREES = 120.0

    /**
     * Ways leaving a node closer than this to one another are one way drawn twice (two ways with
     * their own nodes laid over each other), not a choice.
     */
    const val DUPLICATE_WAY_DEGREES = 10.0
    const val PASS_MERGE_METERS = 30.0

    /** Most junctions one line is given: bounds a corrupt line or a park of paths. */
    const val JUNCTION_BUDGET = 500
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
            var current = ArrayList<GeoCoordinate>()
            for (index in walked) {
                val point = coordinates[index]
                val previous = current.lastOrNull()
                val breaks = !Mercator.isRepresentable(point.latitude, point.longitude) ||
                    (previous != null && !TrailJunctionNetwork.searches(previous, point, NODE_REACH_METERS))
                if (breaks && current.size > 1) runs.add(current)
                if (breaks) current = ArrayList()
                if (Mercator.isRepresentable(point.latitude, point.longitude)) current.add(point)
            }
            if (current.size > 1) runs.add(current)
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
        for (pass in network.passes(profile, NODE_REACH_METERS, PASS_MERGE_METERS, checkActive)) {
            checkActive()
            junctionAt(pass, profile, network)?.let(result::add)
            if (result.size == JUNCTION_BUDGET) break
        }
        return result
    }

    /**
     * How far along [profile]'s line it passes each junction node, whether or not anything is said
     * there: the places a line could have gone another way.
     */
    fun passDistances(profile: RouteProfile, graph: TrailGraph): List<Double> =
        networkFor(profile, graph)
            ?.passes(profile, NODE_REACH_METERS, PASS_MERGE_METERS) {}
            ?.map { it.distanceMeters }
            .orEmpty()

    /**
     * [found] plus each of [earlier] it does not find again within
     * [JunctionAnnouncer.SAME_JUNCTION_METERS], when [isPartial]: a read that could not reach some
     * of the line's ground (an area removed, a copy evicted out of signal) says nothing about the
     * forks there. A read that reached everything stands on its own.
     */
    fun keepingEarlier(
        found: List<TrailJunction>,
        earlier: List<TrailJunction>,
        isPartial: Boolean
    ): List<TrailJunction> {
        val kept = if (isPartial) {
            earlier.filter { old ->
                found.none { abs(it.distanceMeters - old.distanceMeters) <= JunctionAnnouncer.SAME_JUNCTION_METERS }
            }
        } else {
            emptyList()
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

    private fun networkFor(profile: RouteProfile, graph: TrailGraph): TrailJunctionNetwork? =
        if (profile.coordinates.size < 2 || graph.isEmpty) {
            null
        } else {
            TrailJunctionNetwork(graph).takeIf { it.hasJunctions }
        }

    private fun junctionAt(
        pass: TrailJunctionNetwork.Pass,
        profile: RouteProfile,
        network: TrailJunctionNetwork
    ): TrailJunction? {
        val along = pass.distanceMeters
        val run = pass.run
        val readable = along - profile.distances[run.first] >= ARM_METERS &&
            profile.distances[run.last] - along >= ARM_METERS
        val node = if (readable) network.nodes[pass.nodeId] else null
        val ways = node?.let { network.wayBearings(it, ARM_METERS, MINIMUM_ARM_METERS) }.orEmpty()
        return if (node == null || ways.size < TrailJunctionNetwork.JUNCTION_DEGREE) {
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
            // A line turning back at the node, or "arriving" and "leaving" along one way drawn twice.
            val follows = RouteGeometry.bearingDifference(arrivalWay, exitWay) >= DUPLICATE_WAY_DEGREES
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
                    RouteGeometry.interpolate(coordinates[lower], coordinates[upper], (target - distances[lower]) / span)
                }
            }
        }
    }
}
