package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Sparse legs across a fork or past a dead-end spur, walked at a hiking pace, for checking what
 * distance evidence of a known error does to the match.
 */
internal object GapEvidenceFixtures {
    const val LATITUDE = 47.7180
    const val LONGITUDE = 12.8317
    const val PACE_MPS = 1.3
    private const val START_MILLIS = 1_780_000_000_000L
    private const val FORK_SPAN_METERS = 160.0
    private const val SPUR_JUNCTION_METERS = 250.0
    private const val TRAIL_BEYOND_METERS = 100.0
    private const val SHORT_TRAIL_BEYOND_METERS = 20.0
    private const val TRAIL_BEHIND_METERS = 1_000.0
    private const val FIX_PAST_JUNCTION_METERS = 3.0
    private const val NEXT_FIX_PAST_JUNCTION_METERS = 16.0
    private const val NEXT_FIX_SECONDS = 10L

    enum class Branch { WEST, EAST }

    /** A fork: west branch [westMeters], east branch [eastMeters], fixes at either end of it. */
    class Fork(
        val graph: TrailGraph,
        val points: List<RecordingPoint>,
        val westMeters: Double,
        val eastMeters: Double,
        val westMid: GeoCoordinate,
        val eastMid: GeoCoordinate,
        val walked: Branch,
        val walkedMeters: Double = if (walked == Branch.WEST) westMeters else eastMeters
    )

    /**
     * A trail north to a junction where a loop of [loopMeters] begins, walked round in a gap: one
     * fix 20 m short of the junction on the way up, the next 25 m short of it on the way back
     * down. The matcher draws only simple paths, so no path it can draw is the walk.
     */
    class Loop(val graph: TrailGraph, val points: List<RecordingPoint>, val walkedMeters: Double)

    /**
     * A straight trail north with a dead-end spur [spurMeters] long going east at a junction 250 m
     * along it. The first leg runs 253 m from the trail's start to just past the junction, then a
     * dense fix 13 m further on. With [deadEndsBeyond] the trail goes on 100 m past the start and
     * the junction, to dead ends of its own; without, it comes from 1 km behind the first fix, too
     * far to walk back to and return within the gap, and ends 20 m past the junction. With
     * [walkedTheSpur] the hiker went to the spur's end and back in between.
     */
    class Spur(
        val graph: TrailGraph,
        val points: List<RecordingPoint>,
        val spurMeters: Double,
        val walkedMeters: Double,
        val straightMeters: Double,
        val start: GeoCoordinate,
        val junction: GeoCoordinate,
        val spurEnd: GeoCoordinate
    )

    fun north(meters: Double): Double = meters / RouteGeometry.METERS_PER_DEGREE_LATITUDE

    fun east(meters: Double): Double = meters / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(LATITUDE * PI / 180.0))

    /** Meters east of the trail's meridian. */
    fun eastOfTrail(coordinate: GeoCoordinate): Double =
        RouteGeometry.distanceMeters(GeoCoordinate(coordinate.latitude, LONGITUDE), coordinate) *
            if (coordinate.longitude >= LONGITUDE) 1.0 else -1.0

    fun fork(westMeters: Double, eastMeters: Double, walked: Branch): Fork {
        val south = GeoCoordinate(LATITUDE, LONGITUDE)
        val north = GeoCoordinate(LATITUDE + north(FORK_SPAN_METERS), LONGITUDE)
        val middle = LATITUDE + north(FORK_SPAN_METERS / 2)
        val westMid = GeoCoordinate(middle, LONGITUDE - east(offsetFor(westMeters)))
        val eastMid = GeoCoordinate(middle, LONGITUDE + east(offsetFor(eastMeters)))
        val nodes = listOf(south, westMid, eastMid, north)
        val graph = graph(
            nodes,
            listOf(
                Triple(0, 1, "West Branch"),
                Triple(1, 3, "West Branch"),
                Triple(0, 2, "East Branch"),
                Triple(2, 3, "East Branch")
            )
        )
        val west = RouteGeometry.distanceMeters(south, westMid) + RouteGeometry.distanceMeters(westMid, north)
        val eastLength = RouteGeometry.distanceMeters(south, eastMid) + RouteGeometry.distanceMeters(eastMid, north)
        val walkedMeters = if (walked == Branch.WEST) west else eastLength
        val points = listOf(point(south, 0L), point(north, secondsToWalk(walkedMeters)))
        return Fork(graph, points, west, eastLength, westMid, eastMid, walked)
    }

    /**
     * [fork] with a dead-end spur [spurMeters] long going west from the middle of the west branch,
     * and a hiker who walked the west branch with a detour up the spur and back.
     */
    fun forkWithViewpoint(westMeters: Double, eastMeters: Double, spurMeters: Double): Fork {
        val plain = fork(westMeters, eastMeters, Branch.WEST)
        val tip = GeoCoordinate(plain.westMid.latitude, plain.westMid.longitude - east(spurMeters))
        val nodes = plain.graph.nodes + TrailGraphNode(plain.graph.nodes.size + 1L, tip.latitude, tip.longitude)
        val spur = TrailGraphEdge(
            id = TrailGraphEdgeId(plain.graph.edges.size + 1L, 0),
            fromNodeId = 2L,
            toNodeId = nodes.last().id,
            lengthMeters = RouteGeometry.distanceMeters(plain.westMid, tip),
            name = "Viewpoint Spur"
        )
        val walked = plain.westMeters + 2 * spur.lengthMeters
        val arrival = plain.points.first().timestampEpochMillis + secondsToWalk(walked) * 1_000L
        val points = listOf(plain.points.first(), plain.points.last().copy(timestampEpochMillis = arrival))
        return Fork(
            graph = TrailGraph(nodes = nodes, edges = plain.graph.edges + spur),
            points = points,
            westMeters = plain.westMeters,
            eastMeters = plain.eastMeters,
            westMid = plain.westMid,
            eastMid = plain.eastMid,
            walked = Branch.WEST,
            walkedMeters = walked
        )
    }

    /** See [Loop]; its fixes lie [fixOffsetMeters] east of the trail. */
    fun loop(fixOffsetMeters: Double): Loop {
        fun at(eastMeters: Double, northMeters: Double) =
            GeoCoordinate(LATITUDE + north(northMeters), LONGITUDE + east(eastMeters))
        val nodes = listOf(at(0.0, -200.0), at(0.0, 0.0), at(200.0, 150.0), at(0.0, 400.0), at(-90.0, 120.0))
        val graph = graph(
            nodes,
            listOf(
                Triple(0, 1, "Approach"),
                Triple(1, 2, "Loop"),
                Triple(2, 3, "Loop"),
                Triple(3, 4, "Loop"),
                Triple(4, 1, "Loop")
            )
        )
        val loopMeters = (1..4).sumOf { RouteGeometry.distanceMeters(nodes[it], nodes[if (it == 4) 1 else it + 1]) }
        val walked = 20.0 + loopMeters + 25.0
        val points = listOf(
            point(at(fixOffsetMeters, -20.0), 0L),
            point(at(fixOffsetMeters, -25.0), secondsToWalk(walked))
        )
        return Loop(graph, points, walked)
    }

    fun spur(spurMeters: Double, walkedTheSpur: Boolean, deadEndsBeyond: Boolean = true): Spur {
        val beyond = if (deadEndsBeyond) TRAIL_BEYOND_METERS else SHORT_TRAIL_BEYOND_METERS
        val behind = if (deadEndsBeyond) TRAIL_BEYOND_METERS else TRAIL_BEHIND_METERS
        val trailStart = GeoCoordinate(LATITUDE - north(behind), LONGITUDE)
        val start = GeoCoordinate(LATITUDE, LONGITUDE)
        val junction = GeoCoordinate(LATITUDE + north(SPUR_JUNCTION_METERS), LONGITUDE)
        val trailEnd = GeoCoordinate(junction.latitude + north(beyond), LONGITUDE)
        val spurEnd = spurEnd(spurMeters)
        val nodes = listOf(trailStart, start, junction, trailEnd, spurEnd)
        val edges = listOf(
            Triple(0, 1, "Valley Trail"),
            Triple(1, 2, "Valley Trail"),
            Triple(2, 3, "Valley Trail"),
            Triple(2, 4, "Viewpoint Spur")
        )
        val graph = graph(nodes, edges)
        val fix = GeoCoordinate(junction.latitude + north(FIX_PAST_JUNCTION_METERS), LONGITUDE)
        val next = GeoCoordinate(junction.latitude + north(NEXT_FIX_PAST_JUNCTION_METERS), LONGITUDE)
        val straight = RouteGeometry.distanceMeters(start, fix)
        val spurLength = RouteGeometry.distanceMeters(junction, spurEnd)
        val walked = straight + if (walkedTheSpur) 2 * spurLength else 0.0
        val atFix = secondsToWalk(walked)
        val points = listOf(point(start, 0L), point(fix, atFix), point(next, atFix + NEXT_FIX_SECONDS))
        return Spur(graph, points, spurLength, walked, straight, start, junction, spurEnd)
    }

    private fun spurEnd(spurMeters: Double) =
        GeoCoordinate(LATITUDE + north(SPUR_JUNCTION_METERS), LONGITUDE + east(spurMeters))

    /** The hiking-pace seconds for [meters]. */
    fun secondsToWalk(meters: Double): Long = (meters / PACE_MPS).roundToLong()

    /** A line through the match: every coordinate, flag and alternative, to compare two results exactly. */
    fun fingerprint(result: TrailMatchResult): String = buildString {
        append(result.matchedLegCount).append('/').append(result.ambiguousLegCount).append('/')
        append(result.matchedTrailName).append('/').append(result.didMoveRoute).append(':')
        for (point in result.points) {
            append(point.latitude).append(',').append(point.longitude).append(',')
            append(point.timestampEpochMillis).append(',').append(point.flags).append(';')
        }
        for (ambiguity in result.ambiguities) {
            append('|').append(ambiguity.id)
            for (alternative in ambiguity.alternatives) {
                append('[').append(alternative.distanceMeters).append(' ')
                append(alternative.trailNames).append(' ').append(alternative.points.size).append(']')
            }
        }
    }

    private fun offsetFor(branchMeters: Double): Double {
        val half = branchMeters / 2
        val rise = FORK_SPAN_METERS / 2
        return sqrt(half * half - rise * rise)
    }

    private fun point(coordinate: GeoCoordinate, atSeconds: Long) = RecordingPoint(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = START_MILLIS + atSeconds * 1_000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 600.0
    )

    private fun graph(nodes: List<GeoCoordinate>, edges: List<Triple<Int, Int, String>>): TrailGraph = TrailGraph(
        nodes = nodes.mapIndexed { index, node -> TrailGraphNode(index + 1L, node.latitude, node.longitude) },
        edges = edges.mapIndexed { index, (from, to, name) ->
            TrailGraphEdge(
                id = TrailGraphEdgeId(index + 1L, 0),
                fromNodeId = from + 1L,
                toNodeId = to + 1L,
                lengthMeters = RouteGeometry.distanceMeters(nodes[from], nodes[to]),
                name = name
            )
        }
    )
}
