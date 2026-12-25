package app.openhikes.core.model

import kotlin.math.min

/**
 * The line a hiker's arrival at a trail is judged against, while OpenHikes is closed: the trail's
 * walked pieces, simplified, starting point included.
 *
 * ## The whole line, not only its start
 *
 * A trail is often joined part-way along, from another car park or a road that crosses it, and a
 * background fix comes only every so often, so by the time one lands the hiker may be well past
 * the start. Arrival is therefore being near any part of the line, the start being one end of it.
 *
 * ## Never across a pause
 *
 * Each walked piece is kept apart (`RouteBoundary`): the stretch a recording was paused for (the
 * drive between two halves of a trek) is not trail, and a hiker on that road has not arrived.
 *
 * ## How near is arrival
 *
 * [ARRIVAL_METERS], the distance a walk under way treats as leaving the trail
 * ([HikeReminderPolicy.OFF_TRAIL_METERS]). A walk started from any closer cannot begin by asking the
 * hiker whether they left the trail they have only just reached. The line is simplified at the
 * smallest of [TOLERANCES_METERS] that keeps at most [POINT_BUDGET] points, so what is kept on
 * the phone stays small however long the recording; every dropped point lies within that
 * tolerance of the kept line, which is all the error the distance carries.
 *
 * ## A promise, not a target
 *
 * The privacy policy says the copy kept holds at most [POINT_BUDGET] points, so no tolerance that
 * keeps more is ever stored. A line with switchbacks wider than a fine tolerance is simplified
 * coarser, up to [TOLERANCES_METERS]' last; that only makes an arrival start a confirmation from a
 * little farther away, which matches fixes against the hike's real line. A route no tolerance
 * brings within the budget (hundreds of pause breaks, each piece keeping its two ends) gets no
 * fence and is not armed.
 */
data class TrailArrivalFence(val pieces: List<List<GeoCoordinate>>) {
    /** Meters from [coordinate] to the nearest point of any piece; infinite for an empty fence. */
    fun distanceMeters(coordinate: GeoCoordinate): Double {
        var nearest = Double.POSITIVE_INFINITY
        for (piece in pieces) {
            nearest = min(nearest, distanceToPiece(coordinate, piece))
        }
        return nearest
    }

    /** Whether [coordinate] is close enough to the line to count as having arrived. */
    fun reaches(coordinate: GeoCoordinate): Boolean = distanceMeters(coordinate) <= ARRIVAL_METERS

    val pointCount: Int
        get() = pieces.sumOf { it.size }

    companion object {
        const val ARRIVAL_METERS = HikeReminderPolicy.OFF_TRAIL_METERS
        const val POINT_BUDGET = 1_000
        val TOLERANCES_METERS: List<Double> = listOf(5.0, 10.0, 20.0, 40.0, 80.0, 160.0, 320.0, 640.0)

        /**
         * The fence around [route], or `null` when it has no walked piece of two points or more
         * (nothing anybody could arrive at), or when no tolerance keeps it within [POINT_BUDGET].
         */
        fun of(route: List<RouteCoordinate>): TrailArrivalFence? {
            val runs = route.toTrailRuns()
            if (runs.walkedRuns.isEmpty()) return null
            val coordinates = route.map { it.coordinate }
            return TOLERANCES_METERS.asSequence()
                .map { tolerance ->
                    val kept = WatchTrailPackaging.keptIndices(coordinates, runs, tolerance).toSet()
                    TrailArrivalFence(
                        runs.walkedRuns.map { piece -> piece.filter { it in kept }.map { coordinates[it] } }
                    )
                }
                .firstOrNull { it.pointCount <= POINT_BUDGET }
        }

        private fun distanceToPiece(coordinate: GeoCoordinate, piece: List<GeoCoordinate>): Double = when (piece.size) {
            0 -> Double.POSITIVE_INFINITY
            1 -> RouteGeometry.distanceMeters(coordinate, piece.first())
            else -> {
                var nearest = Double.POSITIVE_INFINITY
                for (index in 1 until piece.size) {
                    nearest =
                        min(nearest, RouteGeometry.project(coordinate, piece[index - 1], piece[index]).offRouteMeters)
                }
                nearest
            }
        }
    }
}
