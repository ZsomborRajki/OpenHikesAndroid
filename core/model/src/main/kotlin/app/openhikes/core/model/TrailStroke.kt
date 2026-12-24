package app.openhikes.core.model

import kotlin.math.roundToInt

/** A finger's width on the ground, measured by the map at the zoom used to draw the line. */
class TrailStroke(coordinates: List<GeoCoordinate>, reachMeters: Double) {
    val coordinates = TrailMatcher.deduplicated(coordinates)
    val reachMeters = reachMeters.takeIf { it.isFinite() }?.coerceAtLeast(MIN_REACH) ?: MIN_REACH
    val lengthMeters = RouteGeometry.lengthMeters(this.coordinates)
    val isLine get() = lengthMeters >= reachMeters
    val followsPaths get() = reachMeters <= MAX_REACH

    /** Whether a finger at one of the two spots means the other. */
    internal fun reaches(spot: GeoCoordinate, other: GeoCoordinate) =
        RouteGeometry.distanceMeters(spot, other) <= reachMeters

    internal fun samples(): List<GeoCoordinate> {
        val profile = RouteProfile.from(coordinates.strokeRoute())
        val count = (lengthMeters / reachMeters).roundToInt().coerceIn(1, MAX_SAMPLES - 1)
        return (0..count).mapNotNull { profile.coordinateAt(lengthMeters * it / count) }
    }

    /** Keep the most pronounced bends first, with a bound on the number of new routing requests. */
    internal fun simplify(points: List<GeoCoordinate>): List<GeoCoordinate> {
        if (points.size <= 2) return points
        val kept = sortedSetOf(0, points.lastIndex)
        while (kept.size < MAX_LOOSE_POINTS) {
            var farthest = reachMeters
            var chosen = -1
            for ((start, end) in kept.zipWithNext()) {
                for (i in start + 1 until end) {
                    val off = RouteGeometry.project(points[i], points[start], points[end]).offRouteMeters
                    if (off > farthest) {
                        chosen = i
                        farthest = off
                    }
                }
            }
            if (chosen < 0) break
            kept.add(chosen)
        }
        return TrailMatcher.deduplicated(kept.map(points::get))
    }

    private companion object {
        const val MIN_REACH = 25.0
        const val MAX_REACH = 400.0
        const val MAX_SAMPLES = 240
        const val MAX_LOOSE_POINTS = 8
    }
}

internal fun List<GeoCoordinate>.strokeRoute() = map { RouteCoordinate(it.latitude, it.longitude) }

/** Adjacent pieces share their joint. Gaps remain separate from walks supported by the graph. */
data class TrailTracePiece(val coordinates: List<GeoCoordinate>, val matched: Boolean)

data class TrailTrace(val pieces: List<TrailTracePiece>, val places: List<TrailPlaceRow> = emptyList()) {
    val line: List<RouteCoordinate>
        get() = TrailMatcher.deduplicated(pieces.flatMap { it.coordinates }).strokeRoute()

    companion object {
        fun loose(stroke: TrailStroke) = TrailTrace(listOf(TrailTracePiece(stroke.simplify(stroke.coordinates), false)))
    }
}
