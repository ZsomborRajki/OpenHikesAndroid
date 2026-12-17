package app.openhikes.core.model

import kotlin.math.min

/**
 * Whether a leg settled from distance evidence with an error had another way to go.
 *
 * Inside a count's error every path is as likely as any other, so the Viterbi pass can no longer
 * tell two of them apart by length, and the fixes' scatter alone picks one: a fix 3 m off a spur
 * scores a little worse than one on the trail beside it, and that was enough to settle a leg on
 * a walk out two dead ends and back while the hiker had been to the viewpoint up the spur. So a
 * leg settled with such evidence is checked against every pairing of the candidates its fixes
 * could well have been on. A path that fits the evidence too, and goes somewhere the chosen one
 * does not (a node more than [MINIMUM_SEPARATION_METERS] from its line), leaves the leg for
 * review, with both offered. A path that only goes back and forth over the chosen line does not:
 * walking one stretch three times over is no likelier a walk than the one chosen, and it would
 * draw nothing the chosen line does not.
 *
 * This runs at Stop, for sparse legs with such evidence only, over at most
 * [TrailMatcher.MAXIMUM_CANDIDATES_PER_FIX] squared pairings.
 */
internal object TrailMatcherRivals {
    const val MINIMUM_SEPARATION_METERS = TrailMatcher.MINIMUM_DECLINED_DETOUR_METERS

    fun rivalWithinEvidence(
        index: TrailGraphIndex,
        starts: List<TrailMatcherCandidate>,
        ends: List<TrailMatcherCandidate>,
        parameters: TrailMatcherTransitionParameters,
        chosen: TrailMatcherTransition
    ): TrailMatcherTransitionAlternative? {
        if (!parameters.isSparse || !parameters.hasUncertainEvidence) return null
        for (start in starts) {
            for (end in ends) {
                val rival = TrailMatcherRouting.transition(index, start, end, parameters)
                if (rival != null &&
                    parameters.distanceError(rival.distanceMeters) == 0.0 &&
                    departs(rival.coordinates, chosen.coordinates)
                ) {
                    return TrailMatcherTransitionAlternative(
                        distanceMeters = rival.distanceMeters,
                        coordinates = rival.coordinates,
                        trailNames = rival.trailNames.sorted()
                    )
                }
            }
        }
        return null
    }

    /** Whether [rival] reaches more than [MINIMUM_SEPARATION_METERS] from [chosen]. */
    private fun departs(rival: List<GeoCoordinate>, chosen: List<GeoCoordinate>): Boolean =
        rival.any { distanceToLine(it, chosen) > MINIMUM_SEPARATION_METERS }

    private fun distanceToLine(coordinate: GeoCoordinate, line: List<GeoCoordinate>): Double {
        if (line.size <= 1) {
            return line.firstOrNull()?.let { RouteGeometry.distanceMeters(coordinate, it) } ?: Double.POSITIVE_INFINITY
        }
        var nearest = Double.POSITIVE_INFINITY
        for (i in 1 until line.size) {
            nearest = min(nearest, RouteGeometry.project(coordinate, line[i - 1], line[i]).offRouteMeters)
        }
        return nearest
    }
}
