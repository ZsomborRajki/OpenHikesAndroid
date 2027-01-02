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
internal class TrailHeldLine(val addition: TrailAddition, var replaced: TrailReplacedWay?) {
    private val drawn = RouteProfile.from(addition.stroke.coordinates.strokeRoute())
    private val spots = addition.spots.dropLast(1).toMutableList()
        .apply { add(TrailLineSpot(addition.spots.last().stop, drawn.totalDistanceMeters)) }

    /** The legs cut from the settled line. */
    private val cuts = mutableMapOf<TrailLegVisit, TrailHeldWay>()

    /** The legs the hiker chose a way for. They take no part of the line from another leg. */
    private val chosen = mutableSetOf<TrailLegVisit>()

    /** A longer leg may keep the bends it uses, but never lend them back to a redrawn leg. */
    private val redrawn = mutableSetOf<TrailLegVisit>()

    /** The parts a line drawn later took the place of, in meters along this one. */
    private val given = mutableListOf<ClosedFloatingPointRange<Double>>()
    private var paths: TrailLinePaths? = null

    var isWaiting = true
        private set

    /** Whether every part of it is its own, and no stop is left that was put into it. */
    val isWhole get() = redrawn.isEmpty() && spots.size == addition.spots.size

    /** The leg from one stop to the next, or `null` where the line does not run that way between them. */
    fun wayBetween(from: TrailWaypoint, to: TrailWaypoint) = span(from, to)?.takeIf {
        it.visit !in chosen && available(it)
    }

    private fun available(way: TrailHeldWay) = way.visit !in redrawn && given.none(way::overlaps)

    private fun span(from: TrailWaypoint, to: TrailWaypoint): TrailHeldWay? {
        // A line that closes a loop begins and ends at the same stop.
        val start = spots.filter { it.isAt(from) }.minByOrNull { it.meters }
        val end = spots.filter { it.isAt(to) }.maxByOrNull { it.meters }
        return if (start == null || end == null || start.meters >= end.meters) null else TrailHeldWay(this, start, end)
    }

    fun put(stop: TrailWaypoint, into: TrailHeldWay) {
        spots += TrailLineSpot(stop, drawn.metersNearest(stop.coordinate, into.meters))
    }

    /**
     * Gives up its part from one stop to the other for good: the hiker drew it anew. Only what the
     * [legs] of the route have of it stays. Answers the legs that had their cut of it before.
     */
    fun giveWay(from: TrailWaypoint, to: TrailWaypoint, legs: Collection<TrailHeldWay>): Set<TrailLegVisit> {
        // Find the full span even if an earlier redraw already took part of it.
        val part = span(from, to) ?: return emptySet()
        redrawn += part.visit
        var reached = part.start.meters
        for (leg in legs.filter(part::overlaps).sortedBy { it.start.meters }) {
            if (reached < leg.start.meters) given += reached..leg.start.meters
            reached = leg.end.meters
        }
        if (reached < part.end.meters) given += reached..part.end.meters
        val lost = cuts.filterValues { !available(it) }.keys.toSet()
        cuts -= lost
        return lost
    }

    /** Forgets its stops without one of these [ids], which were taken out. */
    fun keepOnly(ids: Set<String>) = spots.retainAll { it.stop.id in ids }

    /** A stop on the closing connector can share the last meter mark with the start of the loop. */
    fun hasPart() = spots.any { start ->
        spots.any { end ->
            start.stop.id != end.stop.id && start.meters < end.meters && available(TrailHeldWay(this, start, end))
        }
    }

    /** Stops waiting. Without a path in [trace] the line stays as it was drawn. */
    fun settle(trace: TrailTrace) {
        isWaiting = false
        if (trace.pieces.any { it.matched }) paths = TrailLinePaths(drawn, trace, spots)
    }

    /** Whether the leg along [way] is cut from the settled line for the first time. */
    fun settles(way: TrailHeldWay) = !isWaiting && cuts.putIfAbsent(way.visit, way) == null

    /** Whether the leg between [ends] had its cut until now. It is cut anew once the leg has its part back. */
    fun takesBack(ends: TrailLegVisit) = cuts.remove(ends) != null

    /** Leaves the leg between [ends] the way the hiker chose for it. Answers whether it was cut from the line. */
    fun leave(ends: TrailLegVisit): Boolean {
        chosen += ends
        return takesBack(ends)
    }

    fun forgetChosen() = chosen.clear()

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

/** The way back a loop had before one was drawn over it: its [leg], and the [choice] of it if it was chosen. */
internal class TrailReplacedWay(private val leg: TrailLeg, private val choice: TrailLegChoice?) {
    fun giveBack(choices: MutableMap<TrailLegVisit, TrailLegChoice>, memo: TrailLegMemo) {
        if (choice != null) choices[leg.visit] = choice
        // Any other answer is the router's to give again.
        if (leg.snap == TrailLegSnap.Snapped) memo.remember(leg, chosen = choice != null)
    }
}

/** One leg of the route that runs along a drawn [line]. */
internal class TrailHeldWay(val line: TrailHeldLine, val start: TrailLineSpot, val end: TrailLineSpot) {
    val visit = TrailLegVisit.between(start.stop, end.stop)
    val meters get() = start.meters..end.meters
    val way: TrailLegChoice by lazy { line.cut(start, end).copy(arrivingAtId = end.stop.id) }

    fun overlaps(other: TrailHeldWay) = line === other.line && overlaps(other.meters)

    fun overlaps(part: ClosedFloatingPointRange<Double>) = start.meters < part.endInclusive && part.start < end.meters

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

    /** The legs of the route that run along a line, by the stop they arrive at. */
    private var ways: Map<String, TrailHeldWay> = emptyMap()

    /** The legs that wait for the paths of their line, by the stop they arrive at. */
    var waiting: Map<String, TrailHeldWay> = emptyMap()
        private set

    /**
     * Puts [addition] on the route and holds it while it is [waiting]. Answers the [legs] without the
     * one it takes the place of, which only a way back drawn on a loop has.
     */
    fun lay(
        addition: TrailAddition,
        waiting: Boolean,
        legs: List<TrailLeg>,
        choices: MutableMap<TrailLegVisit, TrailLegChoice>,
        memo: TrailLegMemo
    ): List<TrailLeg> {
        val before = legs.find { it.visit == addition.visit }?.let { TrailReplacedWay(it, choices[it.visit]) }
        giveWay(addition, choices, memo)
        if (waiting) hold(addition, before)
        return legs.filterNot { it.visit == addition.visit }
    }

    fun hold(addition: TrailAddition, replaced: TrailReplacedWay? = null) {
        lines += TrailHeldLine(addition, replaced)
    }

    fun has(addition: TrailAddition) = lines.any { it.addition === addition }

    /** Whether [addition] is still held, as it was laid down. */
    fun hasWhole(addition: TrailAddition) = lines.any { it.addition === addition && it.isWhole }

    /**
     * Between the same two stops the line drawn last counts. What there was before does not come
     * back once the hiker takes it off, whether it was drawn, found, or chosen.
     */
    private fun giveWay(later: TrailAddition, choices: MutableMap<TrailLegVisit, TrailLegChoice>, memo: TrailLegMemo) {
        val from = later.spots.first().stop
        val to = later.spots.last().stop
        val lost = mutableSetOf(later.visit)
        // The leg drawn anew has nothing of an older line to keep.
        val others = ways.values.filter { it.visit != later.visit }
        lines.flatMapTo(lost) { it.giveWay(from, to, others) }
        lines.removeAll { !it.hasPart() }
        choices.keys.removeAll(lost)
        memo.forget { it.visit in lost }
    }

    /** Forgets the lines that no two of these [stops] are on. A stop taken out does not come back. */
    fun keepOnly(stops: List<TrailWaypoint>) {
        val ids = stops.mapTo(mutableSetOf()) { it.id }
        lines.forEach { it.keepOnly(ids) }
        lines.removeAll { !it.hasPart() }
    }

    /** Leaves the leg between [ends] the way the hiker chose. Answers whether that frees its part of a line. */
    fun leave(ends: TrailLegVisit) = lines.count { it.leave(ends) } > 0

    /** Forgets the line of [addition], and answers what it was drawn over. */
    fun drop(addition: TrailAddition): TrailReplacedWay? {
        val line = lines.find { it.addition === addition }
        lines.remove(line)
        return line?.replaced
    }

    fun settle(addition: TrailAddition, trace: TrailTrace) {
        lines.filter { it.addition === addition }.forEach { it.settle(trace) }
    }

    /** Every line that still waits stays as it was drawn. */
    fun refuse() {
        for (line in lines) if (line.isWaiting) line.settle(TrailTrace.loose(line.addition.stroke))
    }

    /** What was found or chosen for one way of travelling says nothing about another. */
    fun forgetAnswers() {
        lines.removeAll { !it.isWaiting }
        for (line in lines) {
            line.forgetChosen()
            line.replaced = null
        }
    }

    fun clear() = lines.clear()

    /**
     * Finds the legs between these [pairs] of stops that run along a line. Those of a settled line
     * get their cut of it as the way chosen for them, and a leg that lost its part to another leg
     * forgets its cut, so that the router is asked. Answers the ends of both.
     */
    fun follow(
        pairs: List<Pair<TrailWaypoint, TrailWaypoint>>,
        choices: MutableMap<TrailLegVisit, TrailLegChoice>,
        memo: TrailLegMemo
    ): Set<TrailLegVisit> {
        val lost = mutableSetOf<TrailLegVisit>()
        ways = ways(pairs, onLost = lost::add)
        waiting = ways.filterValues { it.line.isWaiting }
        choices.keys.removeAll(lost)
        memo.forget { it.visit in lost }
        val settling = ways.values.filter { it.line.settles(it) }
        for (part in settling) {
            val way = part.way
            choices[part.visit] = way
            // The router is asked beside an unchecked way, for others to offer.
            if (!way.hasUncheckedAccess) memo.remember(way.asLeg(part.end.stop.id), chosen = true)
        }
        return lost + settling.map { it.visit }
    }

    /**
     * The legs that run along a line, by the stop they arrive at. No stretch of a line is walked
     * twice: with its stops put in another order the first leg has it, and [onLost] is told of a
     * leg that had it before.
     */
    private fun ways(
        pairs: List<Pair<TrailWaypoint, TrailWaypoint>>,
        onLost: (TrailLegVisit) -> Unit
    ): Map<String, TrailHeldWay> {
        val ways = LinkedHashMap<String, TrailHeldWay>()
        for ((from, to) in pairs) {
            val way = lines.firstNotNullOfOrNull { it.wayBetween(from, to) }
            when {
                way == null -> Unit
                ways.values.none(way::overlaps) -> ways[to.id] = way
                way.line.takesBack(way.visit) -> onLost(way.visit)
            }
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
