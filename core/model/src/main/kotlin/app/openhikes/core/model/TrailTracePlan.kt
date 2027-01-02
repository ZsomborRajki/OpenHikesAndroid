package app.openhikes.core.model

import kotlin.math.ceil

/** Stops are pins on the path. A nearby landmark supplies a name, never a detour to its coordinate. */
internal class TrailTracePlan(
    private val engine: TrailDraftEngine,
    private val stroke: TrailStroke,
    private val trace: TrailTrace
) {
    private data class Cut(val meters: Double, val name: String = "")
    private data class Stop(val point: GeoCoordinate, val name: String = "", val way: List<GeoCoordinate> = emptyList())

    private val before = engine.waypoints
    private val start = before.firstOrNull()?.coordinate
    private val end = before.lastOrNull()?.coordinate
    private val extends = !engine.startIsOpen && meets(stroke.coordinates.first(), end)
    private val arrives = before.size == 1 && !extends && meets(stroke.coordinates.last(), start)

    /** Whether the line is the way back to the start. On a loop it is that only from the last stop. */
    private val closes = when (before.size) {
        0 -> goesRound() && meets(stroke.coordinates.last(), stroke.coordinates.first())
        1 -> goesRound() && extends && meets(stroke.coordinates.last(), start)
        else -> meets(stroke.coordinates.last(), start) && (extends || !engine.returnsToStart)
    }

    // The last stop is reused as the start and the first is reused too when extending a pin.
    private val fewestStopsForLoop = TrailDraftEngine.FEWEST_POINTS_IN_A_LOOP - before.size +
        if (extends) 2 else 1

    private fun goesRound() = stroke.lengthMeters >= stroke.reachMeters * LOOP_REACHES

    private fun meets(point: GeoCoordinate, pin: GeoCoordinate?) = pin != null && stroke.reaches(point, pin)

    fun plan(previous: List<TrailWaypoint>): TrailAddition {
        val stops = stops()
        val first = if (extends) checkNotNull(end) else stops.first().point
        val loop = closes && stops.size >= fewestStopsForLoop
        val spots = mutableListOf<TrailLineSpot>()
        val ways = mutableListOf<TrailLegChoice>()
        var from = first
        var meters = 0.0
        for ((i, stop) in stops.withIndex()) {
            val last = i == stops.lastIndex
            val point = pin(stop, i == 0, last, loop, first)
            val joined = when {
                last && (arrives || loop) -> before.firstOrNull() ?: spots.first().stop
                !last && i == 0 && extends -> before.last()
                else -> null
            }
            meters += RouteGeometry.lengthMeters(stop.way)
            spots.add(TrailLineSpot(joined ?: waypoint(point, stop.name, i, stops.lastIndex, previous), meters))
            if (stop.way.isNotEmpty()) {
                ways.add(trailWay(from, stop.way, point).copy(arrivingAtId = spots.last().stop.id))
            }
            from = point
        }
        return TrailAddition(
            stroke = stroke,
            route = before,
            wasLoop = engine.returnsToStart,
            spots = spots,
            ways = ways,
            prepend = engine.startIsOpen || arrives,
            returns = loop,
            startWasOpen = engine.startIsOpen
        )
    }

    private fun pin(stop: Stop, initial: Boolean, last: Boolean, loop: Boolean, first: GeoCoordinate) = when {
        initial -> first
        last && arrives -> checkNotNull(start)
        last && loop -> start ?: first
        else -> stop.point
    }

    private fun waypoint(
        point: GeoCoordinate,
        name: String,
        index: Int,
        last: Int,
        previous: List<TrailWaypoint>
    ): TrailWaypoint {
        val old = when (index) {
            0 -> previous.firstOrNull { it.coordinate == stroke.coordinates.first() }
            last -> previous.lastOrNull { it.coordinate == stroke.coordinates.last() }
            else -> null
        }
        return when {
            old == null -> TrailWaypoint.at(point, name)
            old.coordinate == point -> old
            else -> TrailWaypoint.at(point, name, old.id)
        }
    }

    private fun stops(): List<Stop> {
        val result = mutableListOf(Stop(trace.pieces.first().coordinates.first()))
        val total = trace.pieces.sumOf { RouteGeometry.lengthMeters(it.coordinates) }
        val cuts = placeCuts(total)
        var offset = 0.0
        for (piece in trace.pieces) {
            if (piece.matched) {
                val profile = RouteProfile.from(piece.coordinates.strokeRoute())
                val length = profile.totalDistanceMeters
                val inside = cuts.filter { it.meters > offset && it.meters < offset + length }
                    .map { it.copy(meters = it.meters - offset) }
                result.addAll(matchedStops(profile, inside + Cut(length)))
                offset += length
            } else {
                result.addAll(piece.coordinates.drop(1).map { Stop(it) })
                offset += RouteGeometry.lengthMeters(piece.coordinates)
            }
        }
        if (closes) fillUncoveredLoop(result)
        return result
    }

    /** A simplified uncovered stretch may have too few stops to close the loop. */
    private fun fillUncoveredLoop(stops: MutableList<Stop>) {
        while (stops.size < fewestStopsForLoop) {
            val index = (1..stops.lastIndex).filter { stops[it].way.isEmpty() }.maxByOrNull {
                RouteGeometry.distanceMeters(stops[it - 1].point, stops[it].point)
            } ?: return
            val start = stops[index - 1].point
            val end = stops[index].point
            if (start == end) return
            stops.add(index, Stop(RouteGeometry.interpolate(start, end, MIDPOINT_FRACTION)))
        }
    }

    private fun matchedStops(profile: RouteProfile, cuts: List<Cut>): List<Stop> = buildList {
        var from = 0.0
        for (cut in cuts) {
            val length = cut.meters - from
            val parts = ceil(length / MAX_LEG_METERS).toInt().coerceAtLeast(1)
            var lower = from
            for (part in 1..parts) {
                val upper = if (part == parts) cut.meters else from + length * part / parts
                val way = profile.stretches(lower..upper).firstOrNull()
                if (way != null) add(Stop(way.last(), if (part == parts) cut.name else "", way))
                lower = upper
            }
            from = cut.meters
        }
    }

    private fun placeCuts(total: Double): List<Cut> {
        val gap = maxOf(MIN_GAP_METERS, total / (MAX_PLACES + 1))
        val kept = mutableListOf<Cut>()
        val candidates = trace.places.filter { it.isOnTheLine && it.place.name.isNotBlank() }
            .mapNotNull { row -> row.anchor?.let { Cut(it.distanceAlongRouteMeters, row.place.name.trim()) } }
            .sortedBy { it.meters }
        for (cut in candidates) {
            val last = kept.lastOrNull()
            if (cut.meters >= (last?.meters ?: 0.0) + gap && cut.meters <= total - gap && cut.name != last?.name) {
                kept.add(cut)
            }
        }
        if (closes) {
            val count = fewestStopsForLoop - 2
            if (kept.isEmpty()) return (1..count).map { Cut(total * it / (count + 1)) }
            if (kept.size < count) {
                val (a, b) = (listOf(0.0) + kept.map { it.meters } + total).zipWithNext().maxBy { it.second - it.first }
                kept.add(Cut((a + b) / 2))
                kept.sortBy { it.meters }
            }
        }
        return kept
    }

    private companion object {
        const val MAX_LEG_METERS = 8_000.0
        const val MIN_GAP_METERS = 200.0
        const val MAX_PLACES = 10
        const val LOOP_REACHES = 6
        const val MIDPOINT_FRACTION = 0.5
    }
}

/**
 * What [stroke] put on [route]: [points] of its own at one end, and the [ways] it was drawn along.
 * [spots] are all its stops, with those of the route it begins or ends at.
 */
internal class TrailAddition(
    val stroke: TrailStroke,
    private val route: List<TrailWaypoint>,
    private val wasLoop: Boolean,
    val spots: List<TrailLineSpot>,
    val ways: List<TrailLegChoice>,
    val prepend: Boolean,
    returns: Boolean,
    val startWasOpen: Boolean
) {
    /** Whether the line made the route a loop, which one that is the way back of a loop did not. */
    val closes = returns && !wasLoop

    /** The leg from the line's first stop straight to its last, if the route has one. */
    val visit = TrailLegVisit.between(spots.first().stop, spots.last().stop)
    val points = spots.map { it.stop }.distinctBy { it.id }.filter { stop -> route.none { it.id == stop.id } }

    /**
     * The line's own stops as they stand now, or `null` once it cannot be taken off the route and
     * laid down again without undoing an edit: a stop was put into it or added after it, one of its
     * own was moved or removed, or it would no longer join the rest of the route as it did.
     */
    fun unchangedPoints(engine: TrailDraftEngine): List<TrailWaypoint>? {
        val now = engine.waypoints
        val own = if (prepend) now.take(points.size) else now.takeLast(points.size)
        val rest = if (prepend) now.drop(points.size) else now.dropLast(points.size)
        val isUnchanged = own.map { it.id to it.coordinate } == points.map { it.id to it.coordinate } &&
            joins(rest) == joins(route) &&
            (engine.returnsToStart || !closes && !wasLoop)
        return own.takeIf { isUnchanged }
    }

    /** The last and the first stop of [route], and whether the line begins at the one and ends at the other. */
    private fun joins(route: List<TrailWaypoint>) = listOf(
        route.lastOrNull()?.let { it.id to stroke.reaches(it.coordinate, stroke.coordinates.first()) },
        route.firstOrNull()?.let { it.id to stroke.reaches(it.coordinate, stroke.coordinates.last()) }
    )
}
