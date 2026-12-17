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
        val walked: Branch
    ) {
        val walkedMeters: Double get() = if (walked == Branch.WEST) westMeters else eastMeters
    }

    /**
     * A straight trail north with a dead-end spur [spurMeters] long going east at a junction 250 m
     * along it. The first leg runs 253 m from the trail's start to just past the junction, then a
     * dense fix 13 m further on. With [deadEndsBeyond] the trail goes on 100 m past the start and
     * the junction, to dead ends of its own; without, it starts at the first fix and ends 20 m
     * past the junction. With [walkedTheSpur] the hiker went to the spur's end
     * and back in between.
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

    fun spur(spurMeters: Double, walkedTheSpur: Boolean, deadEndsBeyond: Boolean = true): Spur {
        val beyond = if (deadEndsBeyond) TRAIL_BEYOND_METERS else SHORT_TRAIL_BEYOND_METERS
        val trailStart = GeoCoordinate(LATITUDE - north(beyond), LONGITUDE)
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
        val graph = graph(nodes, if (deadEndsBeyond) edges else edges.drop(1))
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
