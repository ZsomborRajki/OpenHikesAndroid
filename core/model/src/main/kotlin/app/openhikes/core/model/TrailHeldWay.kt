package app.openhikes.core.model

import kotlin.math.abs

/**
 * One leg of a drawn line that stands on the route as it was drawn while its paths are being found:
 * the part between [from] and [to], in meters along what [addition] put down. So it still knows its
 * own part of the answer once stops were put into the line or added after it.
 */
internal class TrailHeldWay(
    val addition: TrailAddition,
    val way: TrailLegChoice,
    private val from: Double,
    private val to: Double
) {
    /** The leg with [stop] put into it: both halves keep the shape it was drawn in, and go on waiting. */
    fun splitAt(stop: GeoCoordinate): List<TrailHeldWay> {
        val drawn = RouteProfile.from(way.coordinates.strokeRoute())
        val cut = drawn.metersNearest(stop, expectedMeters = 0.0)
        val before = drawn.stretch(0.0, cut)
        val after = drawn.stretch(cut, drawn.totalDistanceMeters)
        return listOf(
            TrailHeldWay(addition, trailWay(way.start, before, stop), from, from + cut),
            TrailHeldWay(addition, trailWay(stop, after, way.end), from + cut, to)
        )
    }

    /**
     * The leg along its part of [trace], what was found for the whole line, between the same two
     * stops. Where nothing was found it stays as it was drawn, flagged as a way nobody vouches for.
     */
    fun along(trace: TrailTrace): TrailLegChoice {
        val found = RouteProfile.from(trace.line)
        val total = found.totalDistanceMeters
        val drawnMeters = addition.lengthMeters
        val start = if (from <= 0.0) 0.0 else found.metersNearest(way.start, total * from / drawnMeters)
        val end = if (to >= drawnMeters) total else found.metersNearest(way.end, total * to / drawnMeters)
        val stretch = found.stretch(start, end)
        if (stretch.isEmpty() || trace.pieces.none { it.matched }) return way.copy(hasUncheckedAccess = true)
        var reached = 0.0
        val hasGap = trace.pieces.any { piece ->
            val before = reached
            reached += RouteGeometry.lengthMeters(piece.coordinates)
            !piece.matched && before < end && reached > start
        }
        val settled = trailWay(way.start, stretch, way.end)
        return if (hasGap) settled.copy(hasUncheckedAccess = true) else settled
    }

    /** The bends between the leg's two stops, as stops. */
    fun bends(): List<TrailWaypoint> =
        addition.stroke.simplify(way.coordinates).drop(1).dropLast(1).map { TrailWaypoint.at(it) }
}

/** The held legs of every line on the route that still waits for its paths. */
internal class TrailHeldWays {
    private val ways = mutableMapOf<TrailLegEnds, TrailHeldWay>()

    operator fun get(ends: TrailLegEnds): TrailHeldWay? = ways[ends]

    operator fun contains(ends: TrailLegEnds) = ends in ways

    fun hold(addition: TrailAddition) {
        var from = 0.0
        for (way in addition.ways) {
            val to = from + way.distanceMeters
            ways[way.ends] = TrailHeldWay(addition, way, from, to)
            from = to
        }
    }

    /** The whole way stays beside its halves, and is the leg again if [stop] is removed. */
    fun split(ends: TrailLegEnds, stop: GeoCoordinate) {
        ways[ends]?.splitAt(stop)?.forEach { ways[it.way.ends] = it }
    }

    /** Stops holding the legs of [addition], or of every line, and answers them. */
    fun take(addition: TrailAddition? = null): Map<TrailLegEnds, TrailHeldWay> {
        val taken = ways.filterValues { addition == null || it.addition === addition }
        ways -= taken.keys
        return taken
    }

    fun clear() = ways.clear()
}

/** The [stops] with the bends of these legs among them: without paths a line is straight between stops. */
internal fun Map<TrailLegEnds, TrailHeldWay>.withBends(
    stops: List<TrailWaypoint>,
    legs: List<TrailLeg>
): List<TrailWaypoint> = stops.flatMapIndexed { index, stop ->
    listOf(stop) + legs.getOrNull(index)?.let { this[it.ends] }?.bends().orEmpty()
}

/**
 * The answer with each gap between the paths in the shape it was drawn. The matcher bridges a gap
 * without the bends smaller than a finger, since every bend of a line laid down anew becomes a stop.
 */
internal fun TrailTrace.withGapsAsDrawn(stroke: TrailStroke): TrailTrace {
    val drawn = RouteProfile.from(stroke.coordinates.strokeRoute())
    val total = pieces.sumOf { RouteGeometry.lengthMeters(it.coordinates) }
    var reached = 0.0
    return copy(
        pieces = pieces.map { piece ->
            val from = reached
            reached += RouteGeometry.lengthMeters(piece.coordinates)
            if (piece.matched || total <= 0.0) return@map piece
            val first = piece.coordinates.first()
            val last = piece.coordinates.last()
            val start = drawn.metersNearest(first, drawn.totalDistanceMeters * from / total)
            val end = drawn.metersNearest(last, drawn.totalDistanceMeters * reached / total)
            val between = drawn.stretch(start, end).drop(1).dropLast(1)
            if (between.isEmpty()) piece else piece.copy(coordinates = listOf(first) + between + last)
        }
    )
}

private const val SAME_PATH_METERS = 0.1

private fun RouteProfile.stretch(start: Double, end: Double): List<GeoCoordinate> =
    stretches(start..end).firstOrNull().orEmpty()

/**
 * How far along the line it comes nearest to [stop]. A path walked out and back passes a stop
 * twice, as near both times, and then the pass nearer to [expectedMeters] is meant.
 */
private fun RouteProfile.metersNearest(stop: GeoCoordinate, expectedMeters: Double): Double {
    val passes = coordinates.zipWithNext().mapIndexed { index, (start, end) ->
        val spot = RouteGeometry.project(stop, start, end)
        spot.offRouteMeters to distances[index] + spot.fraction * (distances[index + 1] - distances[index])
    }
    val nearest = passes.minOfOrNull { (offMeters, _) -> offMeters } ?: return 0.0
    return passes.filter { (offMeters, _) -> offMeters <= nearest + SAME_PATH_METERS }
        .minBy { (_, meters) -> abs(meters - expectedMeters) }
        .second
}

/** The way between two stops along [line], which may begin and end a little off them. */
internal fun trailWay(from: GeoCoordinate, line: List<GeoCoordinate>, to: GeoCoordinate): TrailLegChoice {
    val offStart = line.firstOrNull()?.let { RouteGeometry.distanceMeters(from, it) } ?: 0.0
    val offEnd = line.lastOrNull()?.let { RouteGeometry.distanceMeters(to, it) } ?: 0.0
    val way = buildList {
        add(from)
        addAll(line)
        add(to)
        // The stop itself stands for an end of the line that is on it.
        if (offEnd <= TrailMatcher.MINIMUM_COORDINATE_DISTANCE_METERS && line.size > 1) removeAt(lastIndex - 1)
        if (offStart <= TrailMatcher.MINIMUM_COORDINATE_DISTANCE_METERS && line.size > 1) removeAt(1)
    }
    return TrailLegChoice(
        start = from,
        end = to,
        coordinates = way,
        distanceMeters = RouteGeometry.lengthMeters(way),
        hasUncheckedAccess = maxOf(offStart, offEnd) > TrailGraphLegRouter.SNAP_RADIUS_METERS
    )
}
