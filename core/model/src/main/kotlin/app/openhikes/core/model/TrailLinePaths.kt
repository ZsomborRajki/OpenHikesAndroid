package app.openhikes.core.model

import kotlin.math.ceil

/** The paths found for a [drawn] line, and where on them each of its [spots] belongs. */
internal class TrailLinePaths(drawn: RouteProfile, trace: TrailTrace, spots: List<TrailLineSpot>) {
    private val pieces = trace.withGapsAsDrawn(drawn)
    private val found = RouteProfile.from(TrailTrace(pieces).line)
    private val meters = mutableMapOf<TrailLineSpot, Double>()

    init {
        val alignment = TrailLineAlignment(drawn, found)
        var reached = 0.0
        for (spot in spots.sortedBy { it.meters }) {
            reached = alignment.metersOf(spot.meters, spot.stop.coordinate, reached)
            meters[spot] = reached
        }
    }

    fun between(start: TrailLineSpot, end: TrailLineSpot): List<GeoCoordinate> =
        found.stretch(meters.getValue(start), meters.getValue(end))

    fun hasGapBetween(start: TrailLineSpot, end: TrailLineSpot): Boolean {
        val from = meters.getValue(start)
        val to = meters.getValue(end)
        var reached = 0.0
        return pieces.any { piece ->
            val before = reached
            reached += RouteGeometry.lengthMeters(piece.coordinates)
            !piece.matched && before < to && reached > from
        }
    }

    /**
     * Each gap between the paths in the shape it was drawn. The matcher bridges a gap without the
     * bends smaller than a finger, since every bend of a line laid down anew becomes a stop.
     */
    private fun TrailTrace.withGapsAsDrawn(drawn: RouteProfile): List<TrailTracePiece> {
        if (pieces.all { it.matched }) return pieces
        val alignment = TrailLineAlignment(RouteProfile.from(line), drawn)
        var length = 0.0
        var reached = 0.0
        return pieces.map { piece ->
            val start = alignment.metersOf(length, piece.coordinates.first(), reached)
            length += RouteGeometry.lengthMeters(piece.coordinates)
            reached = alignment.metersOf(length, piece.coordinates.last(), start)
            val between = drawn.stretch(start, reached).drop(1).dropLast(1)
            if (piece.matched || between.isEmpty()) {
                piece
            } else {
                piece.copy(coordinates = listOf(piece.coordinates.first()) + between + piece.coordinates.last())
            }
        }
    }
}

/**
 * Tells which part of one line belongs to which part of [other], when the two run the same way from
 * end to end, as a drawn line and the paths found for it do.
 *
 * The nearest spot is not enough: on a way out and back the path out can be nearer to a stop on the
 * way back. So both lines are walked together, neither ever going back, with the least distance
 * between the two walkers over the whole way (dynamic time warping), and the nearest spot is only
 * looked for where the walker on the other line was at the time.
 */
internal class TrailLineAlignment(private val line: RouteProfile, private val other: RouteProfile) {
    private val spacing = maxOf(line.totalDistanceMeters, other.totalDistanceMeters) / MAX_STEPS
    private val steps = line.steps()
    private val otherSteps = other.steps()
    private val partners = walkTogether()

    /** How far along the other line [spot] is, which is [meters] along this one. Never before [atLeast]. */
    fun metersOf(meters: Double, spot: GeoCoordinate, atLeast: Double): Double {
        val total = other.totalDistanceMeters
        val step = (meters / line.totalDistanceMeters * steps.lastIndex).toInt()
        return when {
            meters <= 0.0 -> atLeast
            step >= steps.lastIndex -> total
            else -> {
                // A step more on either side only for a spot that is not beside its own steps: just
                // after a turn, the step before is still on the way out.
                val own = metersOfSteps(partners[step].first, partners[step + 1].last, atLeast)
                val wider = metersOfSteps(partners[step].first - 1, partners[step + 1].last + 1, atLeast)
                val nearest = other.metersNearest(spot, own)
                val isBesideThem = nearest > own.start && nearest < own.endInclusive
                if (isBesideThem) nearest else other.metersNearest(spot, wider)
            }
        }
    }

    private fun metersOfSteps(first: Int, last: Int, atLeast: Double): ClosedFloatingPointRange<Double> {
        val total = other.totalDistanceMeters
        val from = maxOf(atLeast, total * first / otherSteps.lastIndex)
        return from..maxOf(from, minOf(total, total * last / otherSteps.lastIndex))
    }

    private fun RouteProfile.steps(): List<GeoCoordinate> {
        val count = ceil(totalDistanceMeters / spacing.coerceAtLeast(MIN_SPACING_METERS)).toInt().coerceAtLeast(1)
        return (0..count).mapNotNull { coordinateAt(totalDistanceMeters * it / count) }
    }

    /** For each step along the line, the steps along the other one taken beside it. */
    private fun walkTogether(): List<IntRange> {
        val costs = costs()
        val ranges = MutableList(steps.size) { IntRange.EMPTY }
        var step = steps.lastIndex
        var partner = otherSteps.lastIndex
        var last = partner
        while (step >= 0) {
            ranges[step] = partner..last
            val both = costs.at(step - 1, partner - 1)
            val alone = costs.at(step - 1, partner)
            val waits = costs.at(step, partner - 1)
            if (both <= alone && both <= waits || alone <= waits) {
                step--
                if (both <= alone) partner--
                last = partner
            } else {
                partner--
            }
        }
        return ranges
    }

    private fun costs(): List<DoubleArray> {
        val (x, y) = steps.onPlane()
        val (otherX, otherY) = otherSteps.onPlane()
        val costs = List(steps.size) { DoubleArray(otherSteps.size) }
        for (i in x.indices) {
            for (j in otherX.indices) {
                val before = minOf(costs.at(i - 1, j - 1), costs.at(i - 1, j), costs.at(i, j - 1))
                val east = x[i] - otherX[j]
                val north = y[i] - otherY[j]
                costs[i][j] = east * east + north * north + if (i == 0 && j == 0) 0.0 else before
            }
        }
        return costs
    }

    /**
     * Meters east and north of the line's first step. Every step is compared with every other, and
     * on a flat plane that takes a fraction of the time that distances on the globe do.
     */
    private fun List<GeoCoordinate>.onPlane(): Pair<DoubleArray, DoubleArray> {
        val offsets = map { RouteGeometry.localOffset(steps.first(), it) }
        return DoubleArray(size) { offsets[it].first } to DoubleArray(size) { offsets[it].second }
    }

    private fun List<DoubleArray>.at(step: Int, partner: Int) =
        if (step < 0 || partner < 0) Double.POSITIVE_INFINITY else this[step][partner]

    private companion object {
        const val MAX_STEPS = 200
        const val MIN_SPACING_METERS = 5.0
    }
}

internal fun RouteProfile.stretch(start: Double, end: Double): List<GeoCoordinate> =
    stretches(start..end).firstOrNull().orEmpty()

/** How far along the line it comes nearest to [spot], looking only [within] a part of it. */
internal fun RouteProfile.metersNearest(spot: GeoCoordinate, within: ClosedFloatingPointRange<Double>): Double {
    var nearest = within.start
    var off = Double.POSITIVE_INFINITY
    for (index in 1..coordinates.lastIndex) {
        val from = distances[index - 1]
        val length = distances[index] - from
        if (length <= 0.0 || from > within.endInclusive || from + length < within.start) continue
        val start = coordinates[index - 1]
        val end = coordinates[index]
        val meters = (from + length * RouteGeometry.project(spot, start, end).fraction).coerceIn(within)
        val apart = RouteGeometry.distanceMeters(spot, RouteGeometry.interpolate(start, end, (meters - from) / length))
        if (apart < off) {
            off = apart
            nearest = meters
        }
    }
    return nearest
}
