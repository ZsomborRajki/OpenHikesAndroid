package app.openhikes.core.model

/** Where on a drawn line a stop of the route stands, in meters along the line. */
internal class TrailLineSpot(val stop: TrailWaypoint, val meters: Double) {
    /** A stop moved since stands somewhere else, and one moved back stands here again. */
    fun isAt(other: TrailWaypoint) = stop.id == other.id && stop.coordinate == other.coordinate
}

/**
 * A drawn line on the route: while its paths are being found, and after it settled where it stands
 * because the hiker had gone on from it or changed it.
 *
 * It keeps no legs, only where on it each stop stands. The leg between two of them is cut from the
 * line when it is asked for, from the drawn one first and from the paths once they are found. So a
 * stop can be put into it, taken out, or moved away in any order, and every other leg keeps its shape.
 */
internal class TrailHeldLine(val addition: TrailAddition) {
    private val drawn = RouteProfile.from(addition.stroke.coordinates.strokeRoute())
    private val spots =
        addition.spots.dropLast(1) + TrailLineSpot(addition.spots.last().stop, drawn.totalDistanceMeters)
    private val added = mutableListOf<TrailLineSpot>()
    private val settled = mutableSetOf<TrailLegEnds>()
    private var paths: TrailLinePaths? = null

    var isWaiting = true
        private set

    /** The leg from one stop to the next, or `null` where the line does not run that way between them. */
    fun wayBetween(from: TrailWaypoint, to: TrailWaypoint): TrailHeldWay? {
        val all = spots + added
        // A line that closes a loop begins and ends at the same stop.
        val start = all.filter { it.isAt(from) }.minByOrNull { it.meters }
        val end = all.filter { it.isAt(to) }.maxByOrNull { it.meters }
        return if (start == null || end == null || start.meters >= end.meters) null else TrailHeldWay(this, start, end)
    }

    fun put(stop: TrailWaypoint, into: TrailHeldWay) {
        added += TrailLineSpot(stop, drawn.metersNearest(stop.coordinate, into.start.meters..into.end.meters))
    }

    /** Stops waiting. Without a path in [trace] the line stays as it was drawn. */
    fun settle(trace: TrailTrace) {
        isWaiting = false
        if (trace.pieces.any { it.matched }) paths = TrailLinePaths(drawn, trace, spots + added)
    }

    /** Whether the leg between [ends] is cut from the settled line for the first time. */
    fun settles(ends: TrailLegEnds) = !isWaiting && settled.add(ends)

    /** What was found between two spots, or what was drawn there, flagged as a way nobody vouches for. */
    fun cut(start: TrailLineSpot, end: TrailLineSpot): TrailLegChoice {
        val from = start.stop.coordinate
        val to = end.stop.coordinate
        val found = paths?.between(start, end).orEmpty()
        val way = trailWay(from, found.ifEmpty { drawn.stretch(start.meters, end.meters) }, to)
        val isFound = found.isNotEmpty() && paths?.hasGapBetween(start, end) == false
        return if (isFound) way else way.copy(hasUncheckedAccess = true)
    }
}

/** One leg of the route that runs along a drawn [line]. */
internal class TrailHeldWay(val line: TrailHeldLine, val start: TrailLineSpot, val end: TrailLineSpot) {
    val ends = TrailLegEnds.between(start.stop, end.stop)
    val way: TrailLegChoice by lazy { line.cut(start, end) }

    fun overlaps(other: TrailHeldWay) =
        line === other.line && start.meters < other.end.meters && other.start.meters < end.meters

    /** The bends between the leg's two stops, as stops. */
    fun bends(): List<TrailWaypoint> =
        line.addition.stroke.simplify(way.coordinates).drop(1).dropLast(1).map { TrailWaypoint.at(it) }
}

/** The [stops] with the bends of these legs among them: without paths a line is straight between stops. */
internal fun List<TrailHeldWay>.withBends(stops: List<TrailWaypoint>): List<TrailWaypoint> {
    val bends = associate { it.start.stop.id to it.bends() }
    return stops.flatMap { listOf(it) + bends[it.id].orEmpty() }
}

/** Every drawn line that waits for its paths or settled in place, and the legs of the route cut from them. */
internal class TrailHeldLines {
    private val lines = mutableListOf<TrailHeldLine>()

    fun hold(addition: TrailAddition) {
        lines += TrailHeldLine(addition)
    }

    fun drop(addition: TrailAddition) {
        lines.removeAll { it.addition === addition }
    }

    fun settle(addition: TrailAddition, trace: TrailTrace) {
        lines.filter { it.addition === addition }.forEach { it.settle(trace) }
    }

    /** Every line that still waits stays as it was drawn. */
    fun refuse() {
        for (line in lines) if (line.isWaiting) line.settle(TrailTrace.loose(line.addition.stroke))
    }

    /** What was found for one way of travelling says nothing about another. */
    fun forgetSettled() {
        lines.removeAll { !it.isWaiting }
    }

    fun clear() = lines.clear()

    /**
     * The legs between these [pairs] of stops that run along a line, by the stop they arrive at. No
     * stretch of a line is walked twice: with its stops put in another order, the first leg has it.
     */
    fun ways(pairs: List<Pair<TrailWaypoint, TrailWaypoint>>): Map<String, TrailHeldWay> {
        val ways = LinkedHashMap<String, TrailHeldWay>()
        for ((from, to) in pairs) {
            val way = lines.firstNotNullOfOrNull { it.wayBetween(from, to) }
            if (way != null && ways.values.none(way::overlaps)) ways[to.id] = way
        }
        return ways
    }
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
