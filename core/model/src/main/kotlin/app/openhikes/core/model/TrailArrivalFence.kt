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
 * ([OffTrailPolicy.OFF_TRAIL_METERS]). A walk started from any closer cannot begin by asking the
 * hiker whether they left the trail they have only just reached. The line is simplified at the
 * smallest of [TOLERANCES_METERS] that keeps at most [POINT_BUDGET] points, so what is kept on
 * the phone stays small however long the recording; every dropped point lies within that
 * tolerance of the kept line, which is all the error the distance carries.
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
        const val ARRIVAL_METERS = OffTrailPolicy.OFF_TRAIL_METERS
        const val POINT_BUDGET = 1_000
        val TOLERANCES_METERS: List<Double> = listOf(5.0, 10.0, 20.0, 40.0)

        /**
         * The fence around [route], or `null` when it has no walked piece of two points or more:
         * nothing anybody could arrive at.
         */
        fun of(route: List<RouteCoordinate>): TrailArrivalFence? {
            val runs = route.toTrailRuns()
            if (runs.walkedRuns.isEmpty()) return null
            val coordinates = route.map { it.coordinate }
            val kept = TOLERANCES_METERS.asSequence()
                .map { tolerance -> WatchTrailPackaging.keptIndices(coordinates, runs, tolerance) }
                .firstOrNull { it.size <= POINT_BUDGET }
                ?: WatchTrailPackaging.keptIndices(coordinates, runs, TOLERANCES_METERS.last())
            val keptSet = kept.toSet()
            val pieces = runs.walkedRuns.map { piece ->
                piece.filter { it in keptSet }.map { coordinates[it] }
            }
            return TrailArrivalFence(pieces)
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
