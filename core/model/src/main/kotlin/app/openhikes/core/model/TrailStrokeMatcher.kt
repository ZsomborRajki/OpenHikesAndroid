package app.openhikes.core.model

import kotlin.math.abs

/**
 * Match the whole gesture, including detours. At each sample retain the cheapest connected walk
 * to each nearby way. A locally closer path across a river must not win by jumping the river.
 * Backtracking the winning walk keeps all graph vertices, even between widely spaced samples.
 */
class TrailStrokeMatcher(private val index: TrailGraphIndex) {
    private class Step(
        val candidate: TrailMatcherCandidate,
        val cost: Double,
        val previous: Step? = null,
        val walk: List<GeoCoordinate> = emptyList()
    )

    fun match(stroke: TrailStroke): TrailTrace {
        if (!stroke.isLine || !stroke.followsPaths) return TrailTrace.loose(stroke)
        val samples = stroke.samples()
        val reach = stroke.reachMeters
        val options = samples.map { candidates(it, reach) }
        val pieces = mutableListOf<TrailTracePiece>()
        val loose = mutableListOf<GeoCoordinate>()
        fun join(next: GeoCoordinate?) {
            val bridge = listOfNotNull(pieces.lastOrNull()?.coordinates?.last()) + loose + listOfNotNull(next)
            val kept = stroke.simplify(bridge)
            if (kept.size > 1) pieces.add(TrailTracePiece(kept, false))
            loose.clear()
        }

        var start = 0
        while (start < samples.size) {
            var steps = options[start].map { Step(it, penalty(it, reach)) }
            var end = start
            while (steps.isNotEmpty() && end < samples.lastIndex) {
                val distance = RouteGeometry.distanceMeters(samples[end], samples[end + 1])
                val next = advance(steps, options[end + 1], distance, reach)
                if (next.isEmpty()) break
                steps = next
                end++
            }
            val winner = steps.minByOrNull { it.cost }
            val path = winner?.let { pathTo(it, reach) }.orEmpty()
            if (path.size < 2) {
                loose.add(samples[start++])
            } else {
                join(path.first())
                pieces.add(TrailTracePiece(path, true))
                start = end + 1
            }
        }
        join(null)
        return if (pieces.none { it.matched }) TrailTrace.loose(stroke) else TrailTrace(pieces)
    }

    private fun candidates(point: GeoCoordinate, reach: Double): List<TrailMatcherCandidate> {
        val nearest = mutableMapOf<Long, TrailMatcherCandidate>()
        index.forEachProjection(point, reach) { candidate ->
            val way = index.edges[candidate.edgeIndex].id.wayId
            val previous = nearest[way]
            if (previous == null || candidate < previous) nearest[way] = candidate
        }
        return nearest.values.sorted().take(MAX_CANDIDATES)
    }

    private fun penalty(candidate: TrailMatcherCandidate, reach: Double): Double {
        val error = candidate.offRouteMeters * index.edgeWeights[candidate.edgeIndex] / reach
        return 2 * error * error
    }

    private fun advance(
        steps: List<Step>,
        options: List<TrailMatcherCandidate>,
        distance: Double,
        reach: Double
    ): List<Step> {
        val parameters = TrailMatcherTransitionParameters(
            expectedDistance = distance,
            maximumDistance = distance * DETOUR_FACTOR + reach * REACH_ALLOWANCE,
            beta = reach,
            isSparse = false,
            hasDistanceEvidence = false,
            startEndpointTolerance = TrailMatcher.MINIMUM_SIGMA_METERS,
            endEndpointTolerance = TrailMatcher.MINIMUM_SIGMA_METERS
        )
        return options.mapNotNull { target ->
            val off = penalty(target, reach)
            steps.mapNotNull { step ->
                TrailMatcherRouting.transition(index, step.candidate, target, parameters)?.let { walk ->
                    val cost = step.cost + abs(walk.distanceMeters - distance) / reach + off
                    Step(target, cost, step, walk.coordinates)
                }
            }.minByOrNull { it.cost }
        }
    }

    /** A wobble at a junction can take a short side path and immediately retrace it. */
    private fun pathTo(last: Step, reach: Double): List<GeoCoordinate> {
        val steps = generateSequence(last) { it.previous }.toList().asReversed()
        val line = TrailMatcher.deduplicated(steps.flatMap { it.walk }).toMutableList()
        var turn = 1
        while (turn < line.lastIndex) {
            var arm = 0.0
            var radius = 0
            while (turn > radius && turn + radius < line.lastIndex) {
                val before = line[turn - radius - 1]
                val after = line[turn + radius + 1]
                if (RouteGeometry.distanceMeters(before, after) > TrailMatcher.MINIMUM_COORDINATE_DISTANCE_METERS) break
                arm += RouteGeometry.distanceMeters(before, line[turn - radius])
                radius++
            }
            if (radius > 0 && arm <= reach) {
                line.subList(turn - radius + 1, turn + radius + 1).clear()
                turn = maxOf(1, turn - radius)
            } else {
                turn++
            }
        }
        return line
    }

    private companion object {
        const val MAX_CANDIDATES = 6
        const val DETOUR_FACTOR = 4.0
        const val REACH_ALLOWANCE = 3.0
    }
}
