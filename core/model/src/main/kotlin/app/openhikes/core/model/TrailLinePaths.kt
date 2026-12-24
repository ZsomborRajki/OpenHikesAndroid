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
                val from = maxOf(atLeast, total * (partners[step].first - 1) / otherSteps.lastIndex)
                val to = minOf(total, total * (partners[step + 1].last + 1) / otherSteps.lastIndex)
                other.metersNearest(spot, from..maxOf(from, to))
            }
        }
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
        val costs = List(steps.size) { DoubleArray(otherSteps.size) }
        for ((i, step) in steps.withIndex()) {
            for ((j, partner) in otherSteps.withIndex()) {
                val before = minOf(costs.at(i - 1, j - 1), costs.at(i - 1, j), costs.at(i, j - 1))
                val apart = RouteGeometry.distanceMeters(step, partner)
                costs[i][j] = apart * apart + if (i == 0 && j == 0) 0.0 else before
            }
        }
        return costs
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
