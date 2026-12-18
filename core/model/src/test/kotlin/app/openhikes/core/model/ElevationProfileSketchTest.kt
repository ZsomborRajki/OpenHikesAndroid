package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ElevationProfileSketchTest {
    /** A point due north of the start, [step] even steps along, so every leg has one length. */
    private fun point(step: Int, elevation: Double?, paused: Boolean = false) = RouteCoordinate(
        latitude = 47.0 + step * STEP_DEGREES,
        longitude = 12.0,
        elevationMeters = elevation,
        boundary = if (paused) RouteBoundary.PAUSED else null
    )

    @Test
    fun heightsAreReadAtEvenStepsOfTheRoute() {
        val route = (0..8).map { point(it, elevation = 100.0 + 12.5 * it) }

        val sketch = ElevationProfileSketch.of(RouteProfile.from(route), count = 5)

        assertThat(sketch.meters).containsExactly(100.0, 125.0, 150.0, 175.0, 200.0).inOrder()
        assertThat(sketch.pauseIndices).isEmpty()
    }

    @Test
    fun theDefaultSketchHasSampleCountHeightsFromStartToEnd() {
        val route = (0..100).map { point(it, elevation = 500.0 + it) }

        val sketch = ElevationProfileSketch.of(RouteProfile.from(route))

        assertThat(sketch.meters).hasSize(ElevationProfileSketch.SAMPLE_COUNT)
        assertThat(sketch.meters.first()).isEqualTo(500.0)
        assertThat(sketch.meters.last()).isEqualTo(600.0)
    }

    @Test
    fun aPauseIsNamedAndNeitherSideTakesTheOtherSidesHeights() {
        // Four legs up a valley, then a lift to a ridge 360 m higher that adds no length, then three
        // legs along it. The steps fall at 0, 1.4, 2.8, 4.2, 5.6 and 7 legs.
        val route = listOf(
            point(0, 100.0),
            point(1, 110.0),
            point(2, 120.0),
            point(3, 130.0),
            point(4, 140.0),
            point(4, 500.0, paused = true),
            point(5, 510.0),
            point(6, 520.0),
            point(7, 530.0)
        )

        val sketch = ElevationProfileSketch.of(RouteProfile.from(route), count = 6)

        assertThat(sketch.meters).containsExactly(100.0, 110.0, 130.0, 500.0, 520.0, 530.0).inOrder()
        assertThat(sketch.pauseIndices).containsExactly(3)
    }

    @Test
    fun aRouteWithNoHeightsOrNoLengthHasNoSketch() {
        val flatUnknown = (0..4).map { point(it, elevation = null) }
        val standingStill = listOf(point(0, 100.0), point(0, 120.0))

        assertThat(ElevationProfileSketch.of(RouteProfile.from(flatUnknown)).meters).isEmpty()
        assertThat(ElevationProfileSketch.of(RouteProfile.from(standingStill)).meters).isEmpty()
        assertThat(ElevationProfileSketch.of(RouteProfile.from(emptyList())).meters).isEmpty()
    }

    @Test
    fun aTrailSnapshotCarriesItsRoutesSketchAndNoneWithoutHeights() {
        val climbing = hike(route = (0..8).map { point(it, elevation = 100.0 + 12.5 * it) })
        val unknown = hike(route = (0..8).map { point(it, elevation = null) })

        val withHeights = SharedTrailSnapshot.fromHike(climbing, updatedAtEpochMillis = 0L)
        val withoutHeights = SharedTrailSnapshot.fromHike(unknown, updatedAtEpochMillis = 0L)

        assertThat(withHeights.elevationProfileMeters).hasSize(ElevationProfileSketch.SAMPLE_COUNT)
        assertThat(withHeights.elevationProfileMeters?.first()).isEqualTo(100.0)
        assertThat(withHeights.elevationProfileMeters?.last()).isEqualTo(200.0)
        assertThat(withHeights.elevationProfilePauseIndices).isNull()
        assertThat(withoutHeights.elevationProfileMeters).isNull()
        assertThat(withoutHeights.elevationProfilePauseIndices).isNull()
    }

    private fun hike(route: List<RouteCoordinate>) = Hike(
        id = HikeId("valley-walk"),
        title = "Valley Walk",
        distanceMeters = 0.0,
        dateEpochMillis = 0L,
        route = route
    )

    private companion object {
        const val STEP_DEGREES = 0.001
    }
}
