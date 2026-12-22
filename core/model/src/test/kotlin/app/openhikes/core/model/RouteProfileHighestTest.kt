package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteProfileHighestTest {
    /** A line due north at [longitude], a point every 100 m or so at each of [heights]. */
    private fun piece(vararg heights: Double, longitude: Double = 11.0, resumes: Boolean = false) =
        heights.mapIndexed { step, height ->
            RouteCoordinate(
                latitude = 47.0 + step * 0.0009,
                longitude = longitude,
                elevationMeters = height,
                boundary = if (resumes && step == 0) RouteBoundary.PAUSED else null
            )
        }

    private fun highest(route: List<RouteCoordinate>, stretch: (RouteProfile) -> List<Double>): Double? {
        val profile = RouteProfile.from(route)
        return profile.highestMeters(route, TrailWalkCoverage.fromStored(stretch(profile), 0.0).ranges)
    }

    @Test
    fun aLonePointBetweenTwoPausesWasNeverReached() {
        val route = piece(1_100.0, 1_200.0, 1_300.0) +
            piece(2_500.0, longitude = 11.05, resumes = true) +
            piece(1_250.0, 1_150.0, 1_050.0, longitude = 11.1, resumes = true)
        assertThat(RouteProfile.from(route).trailRuns.loneFixes).containsExactly(3)

        assertThat(highest(route) { listOf(it.distances[1], it.distances[5]) }).isEqualTo(1_300.0)
        assertThat(highest(route) { listOf(0.0, it.totalDistanceMeters) }).isEqualTo(1_300.0)
    }

    @Test
    fun aWalkToOrFromAPauseReachedOnlyTheSideItWasOn() {
        // Stopped at the end of a climb, driven up to a pass, and resumed there; and the other way up.
        val up = piece(1_000.0, 1_050.0, 1_100.0) + piece(1_800.0, 1_825.0, longitude = 11.05, resumes = true)
        val down = piece(1_800.0, 1_825.0, 1_850.0) + piece(1_100.0, 1_050.0, longitude = 11.05, resumes = true)
        assertThat(RouteProfile.from(up).distances.let { it[2] == it[3] }).isTrue()

        assertThat(highest(up) { listOf(0.0, it.distances[2]) }).isEqualTo(1_100.0)
        assertThat(highest(up) { listOf(it.distances[3], it.distances[4]) }).isEqualTo(1_825.0)
        assertThat(highest(down) { listOf(it.distances[3], it.distances[4]) }).isEqualTo(1_100.0)
        assertThat(highest(down) { listOf(it.distances[2], it.distances[1]) }).isEqualTo(1_850.0)
        assertThat(highest(up) { listOf(it.distances[1], it.distances[4]) }).isEqualTo(1_825.0)
    }

    @Test
    fun aStretchInsideOneLegReachedNoPointAndIsCreditedWithNoHeight() {
        val route = piece(1_000.0, 1_100.0, 1_200.0)

        assertThat(highest(route) { listOf(it.distances[1] + 10.0, it.distances[1] + 60.0) }).isNull()
        assertThat(highest(route) { emptyList() }).isNull()
    }

    @Test
    fun aWalkOfTheWholeTrailReachedTheHighestPointItsGraphNames() {
        // Two heights read on the spot at the start, the first the highest; and points with no height.
        val line = piece(2_000.0, 1_900.0, 1_800.0, Double.NaN, 1_700.0)
        val route = listOf(line.first().copy(elevationMeters = 2_010.0)) +
            line.map { if (it.elevationMeters == 1_800.0) it.copy(elevationMeters = null) else it }
        val named = RouteProfile.from(route).elevation.highMeters
        assertThat(named).isEqualTo(2_010.0)

        assertThat(highest(route) { listOf(0.0, it.totalDistanceMeters) }).isEqualTo(named)
        assertThat(highest(route) { listOf(it.totalDistanceMeters, 0.0) }).isEqualTo(named)
        // Stored on an axis longer than the line is now.
        assertThat(highest(route) { listOf(0.0, it.totalDistanceMeters + 25.0) }).isEqualTo(named)
    }

    @Test
    fun aStretchThatEndsOnAPointButForRoundingReachedIt() {
        val route = piece(1_000.0, 1_100.0, 1_200.0) + piece(1_900.0, 1_300.0, longitude = 11.05, resumes = true)

        assertThat(highest(route) { listOf(0.0, Math.nextDown(it.distances[1])) }).isEqualTo(1_100.0)
        assertThat(highest(route) { listOf(0.0, Math.nextUp(it.distances[2])) }).isEqualTo(1_200.0)
        assertThat(highest(route) { listOf(Math.nextUp(it.distances[3]), it.distances[4]) }).isEqualTo(1_900.0)
    }
}
