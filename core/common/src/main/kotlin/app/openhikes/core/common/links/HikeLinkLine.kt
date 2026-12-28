package app.openhikes.core.common.links

import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRequest
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.toTrailRuns
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray

/**
 * The `line` of a link's document as this app writes it, a port of the iOS app's `HikeLinkLine`:
 * the points as a polyline, and three streams beside them ([ShareLine] reads the same back).
 *
 * A reader refuses a stream one value short of the line, so the gaps a stored line has are filled
 * rather than left out. A point with no height, or one no place on Earth has, takes its height
 * from its neighbors in the same run in proportion to the distance between them. The ends take
 * the nearest height in that run. The clock spans the whole line and never goes backwards.
 */
internal object HikeLinkLine {
    private const val DECIMETERS_PER_METER = 10.0
    private const val MILLIS_PER_SECOND = 1_000.0
    private val HEIGHTS_ON_EARTH = -1_000.0..10_000.0

    /**
     * A run has turned back when its two ends are closer together than this share of the way from
     * its start to its farthest point.
     */
    private const val TURN_BACK_FRACTION = 0.5

    fun write(route: List<RouteCoordinate>, isWalk: Boolean): JsonObject {
        val distances = distancesAlong(route)
        val heights = decimeters(route, distances)
        val clock = if (isWalk) seconds(route, distances) else emptyList()
        return buildJsonObject {
            put("points", JsonPrimitive(SharePolyline.encodeCoordinates(route)))
            put("elevations", stream(heights))
            put("seconds", stream(clock))
            putJsonArray("breaks") {
                for (index in 1 until route.size) if (route[index].isPauseBoundary) add(JsonPrimitive(index))
            }
        }
    }

    private fun stream(values: List<Long>) =
        if (values.isEmpty()) JsonNull else JsonPrimitive(SharePolyline.encodeIntegers(values))

    /**
     * [route] in at most [budget] points, and never fewer than two.
     *
     * A reader draws the line cut at its breaks, so every walked run and lone fix keeps the points
     * that draw it ([anchors]), and an even stride spends the rest of the budget on the points
     * between. A stride over the whole line would leave a short run one point or none. Where the
     * anchors alone are over the budget, the runs walked furthest keep theirs.
     */
    fun thinned(route: List<RouteCoordinate>, budget: Int): List<RouteCoordinate> {
        val most = max(2, budget)
        if (route.size <= most) return route
        val pieces = route.toTrailRuns().pieces
        val anchors = pieces.map { anchors(it, route) }
        val required = anchors.flatten().toSet()
        // Two points left for the stride at least: asked for fewer, it would keep every point.
        val kept = if (required.size + 2 <= most) {
            RouteElevationRequest.decimatedIndices(count = route.size, maxPoints = most, keeping = required)
        } else {
            anchorsOfLongest(pieces, anchors, route, most)
        }
        return pointsAt(kept, route, pieces)
    }

    /** The fewest points that keep every walked run of [route]. */
    fun anchorCount(route: List<RouteCoordinate>): Int = route.toTrailRuns().pieces.sumOf { anchors(it, route).size }

    /**
     * The points that draw [piece] as what it is, ascending: its first and last, and, for a run
     * that turned back, its turn. By its ends alone, a walk out to a viewpoint and back is a stub
     * of a few meters, or nothing where the two are one spot as the document writes a point.
     */
    private fun anchors(piece: IntRange, route: List<RouteCoordinate>): List<Int> {
        if (piece.first == piece.last) return listOf(piece.first)
        val start = route[piece.first]
        val spot = SharePolyline.spotOf(start)
        var turn = -1
        var reach = 0.0
        for (index in piece.first + 1 until piece.last) {
            val meters = RouteGeometry.distanceMeters(start.coordinate, route[index].coordinate)
            if (meters > reach && SharePolyline.spotOf(route[index]) != spot) {
                turn = index
                reach = meters
            }
        }
        val end = route[piece.last]
        val turnedBack = turn >= 0 &&
            (
                SharePolyline.spotOf(end) == spot ||
                    RouteGeometry.distanceMeters(start.coordinate, end.coordinate) < reach * TURN_BACK_FRACTION
                )
        return if (turnedBack) listOf(piece.first, turn, piece.last) else listOf(piece.first, piece.last)
    }

    /**
     * The anchors of the pieces walked furthest. A piece is kept whole or left out, so one too big
     * for what is left leaves it to the shorter ones after it. The line's two ends stay whatever
     * goes, because a reader puts the start and finish there.
     */
    private fun anchorsOfLongest(
        pieces: List<IntRange>,
        anchors: List<List<Int>>,
        route: List<RouteCoordinate>,
        most: Int
    ): List<Int> {
        val lengths = pieces.map { piece ->
            val meters = (piece.first + 1..piece.last).sumOf { RouteGeometry.legMeters(route[it - 1], route[it]) }
            if (meters.isFinite()) meters else 0.0
        }
        val isKept = BooleanArray(route.size)
        isKept[0] = true
        isKept[route.lastIndex] = true
        var count = 2
        for (piece in pieces.indices.sortedByDescending(lengths::get)) {
            val added = anchors[piece].count { !isKept[it] }
            if (count + added > most) continue
            anchors[piece].forEach { isKept[it] = true }
            count += added
        }
        return isKept.indices.filter(isKept::get)
    }

    /**
     * The points at [indices], which ascend, each opening a new stretch where a pause lies between
     * it and the one before: a piece left out never joins the two either side of it.
     */
    private fun pointsAt(
        indices: List<Int>,
        route: List<RouteCoordinate>,
        pieces: List<IntRange>
    ): List<RouteCoordinate> {
        val runs = pieces.iterator()
        var piece = runs.next()
        return indices.map { index ->
            val crossesPause = index > piece.last
            while (index > piece.last) piece = runs.next()
            val point = pointWithEndHeight(index, route, piece)
            if (crossesPause) point.copy(boundary = RouteBoundary.PAUSED) else point
        }
    }

    /**
     * Extend the original run's nearest heights to its ends before dropping interior samples.
     * Even a run kept by just one endpoint keeps a reading, without spending another anchor.
     * Each run is scanned at most once from each end.
     */
    private fun pointWithEndHeight(index: Int, route: List<RouteCoordinate>, piece: IntRange): RouteCoordinate {
        val point = route[index]
        if (point.usableHeight() != null) return point
        val inward = when (index) {
            piece.first -> piece
            piece.last -> piece.reversed()
            else -> return point
        }
        val height = inward.firstNotNullOfOrNull { route[it].usableHeight() } ?: return point
        return point.copy(elevationMeters = height)
    }

    private fun RouteCoordinate.usableHeight(): Double? = elevationMeters?.takeIf { it in HEIGHTS_ON_EARTH }

    /** A run without a usable height leaves the whole stream out since the format has no missing value. */
    private fun decimeters(route: List<RouteCoordinate>, distances: DoubleArray): List<Long> {
        val heights = route.map { it.usableHeight() }
        return filled(heights, distances, route.toTrailRuns().pieces).map { (it * DECIMETERS_PER_METER).roundToLong() }
    }

    /**
     * In whole seconds from the line's first time, or none for a line whose clock does not run
     * forwards from its first time to its last.
     */
    private fun seconds(route: List<RouteCoordinate>, distances: DoubleArray): List<Long> {
        val start = route.firstNotNullOfOrNull { it.timestampEpochMillis }
        val end = route.asReversed().firstNotNullOfOrNull { it.timestampEpochMillis }
        if (start == null || end == null || end <= start) return emptyList()
        var previous = 0L
        val offsets = route.map { point -> point.timestampEpochMillis?.let { (it - start) / MILLIS_PER_SECOND } }
        return filled(offsets, distances, listOf(route.indices)).map { offset ->
            previous = max(previous, offset.roundToLong())
            previous
        }
    }

    /** How far along [route] each point is, a pause adding nothing. */
    private fun distancesAlong(route: List<RouteCoordinate>): DoubleArray {
        val distances = DoubleArray(route.size)
        for (index in 1 until route.size) {
            distances[index] = distances[index - 1] + RouteGeometry.legMeters(route[index - 1], route[index])
        }
        return distances
    }

    /**
     * Fill each piece independently by distance, extending its nearest values to its ends.
     * A stream is complete only if every piece has a value to fill from.
     */
    private fun filled(values: List<Double?>, distances: DoubleArray, pieces: List<IntRange>): List<Double> {
        val result = DoubleArray(values.size) { values[it] ?: 0.0 }
        for (piece in pieces) {
            val known = piece.filter { values[it] != null }
            if (known.isEmpty()) return emptyList()
            result.fill(result[known.first()], piece.first, known.first())
            result.fill(result[known.last()], known.last() + 1, piece.last + 1)
            known.zipWithNext { from, to ->
                val span = distances[to] - distances[from]
                for (index in from + 1 until to) {
                    val fraction = if (span > 0) (distances[index] - distances[from]) / span else 0.0
                    result[index] = result[from] + (result[to] - result[from]) * fraction
                }
            }
        }
        return result.asList()
    }
}
