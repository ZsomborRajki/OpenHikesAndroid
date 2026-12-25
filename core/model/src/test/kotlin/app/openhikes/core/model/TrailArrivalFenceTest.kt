package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailArrivalFenceTest {
    @Test
    fun aRouteWithNoWalkedPieceHasNoFence() {
        assertThat(TrailArrivalFence.of(emptyList())).isNull()
        assertThat(TrailArrivalFence.of(listOf(RouteCoordinate(latitude = 47.0, longitude = 11.0)))).isNull()
    }

    @Test
    fun arrivalIsWithinTheDistanceAWalkCallsLeavingTheTrail() {
        val fence = requireNotNull(TrailArrivalFence.of(northward(longitude = 11.0, count = 10)))

        // 0.0018° of longitude at 47° N is about 137 m; 0.0022° about 167 m.
        assertThat(fence.reaches(GeoCoordinate(latitude = 47.004, longitude = 11.0018))).isTrue()
        assertThat(fence.reaches(GeoCoordinate(latitude = 47.004, longitude = 11.0022))).isFalse()
        assertThat(TrailArrivalFence.ARRIVAL_METERS).isEqualTo(HikeReminderPolicy.OFF_TRAIL_METERS)
    }

    @Test
    fun aPausedStretchIsNotTrail() {
        // Two pieces 2.2 km apart, joined by a drive the recording was paused for.
        val first = northward(longitude = 11.0, count = 5)
        val second = northward(longitude = 11.03, count = 5).mapIndexed { index, point ->
            if (index == 0) point.copy(boundary = RouteBoundary.PAUSED) else point
        }
        val fence = requireNotNull(TrailArrivalFence.of(first + second))

        assertThat(fence.pieces).hasSize(2)
        // Halfway along the drive is about 1.1 km from either piece.
        assertThat(fence.reaches(GeoCoordinate(latitude = 47.002, longitude = 11.015))).isFalse()
        assertThat(fence.reaches(GeoCoordinate(latitude = 47.002, longitude = 11.03))).isTrue()
    }

    @Test
    fun aLongRecordingIsKeptWithinThePointBudget() {
        // A 50 km zigzag of 20 000 points.
        val route = (0 until 20_000).map { index ->
            RouteCoordinate(latitude = 47.0 + index * 0.0000225, longitude = 11.0 + (index % 40) * 0.00002)
        }
        val fence = requireNotNull(TrailArrivalFence.of(route))

        assertThat(fence.pointCount).isAtMost(TrailArrivalFence.POINT_BUDGET)
        assertThat(fence.reaches(route[12_345].coordinate)).isTrue()
    }

    @Test
    fun switchbacksWiderThanTheFinerTolerancesStillKeepThePromisedBudget() {
        // 2 000 points zigzagging about 100 m sideways, 10 m further north each time.
        val route = (0 until 2_000).map { index ->
            RouteCoordinate(latitude = 47.0 + index * 0.00009, longitude = 11.0 + (index % 2) * 0.0013)
        }
        val fence = requireNotNull(TrailArrivalFence.of(route))

        assertThat(fence.pointCount).isAtMost(TrailArrivalFence.POINT_BUDGET)
        assertThat(fence.reaches(route[1_001].coordinate)).isTrue()
    }

    @Test
    fun thinningForTheBudgetNeverBridgesAPause() {
        // The same switchbacks in two halves 2.2 km apart, joined by a paused drive.
        val first = (0 until 1_000).map { index ->
            RouteCoordinate(latitude = 47.0 + index * 0.00009, longitude = 11.0 + (index % 2) * 0.0013)
        }
        val second = (0 until 1_000).map { index ->
            RouteCoordinate(
                latitude = 47.0 + index * 0.00009,
                longitude = 11.03 + (index % 2) * 0.0013,
                boundary = if (index == 0) RouteBoundary.PAUSED else null
            )
        }
        val fence = requireNotNull(TrailArrivalFence.of(first + second))

        assertThat(fence.pointCount).isAtMost(TrailArrivalFence.POINT_BUDGET)
        assertThat(fence.pieces).hasSize(2)
        assertThat(fence.pieces[0].all { it.longitude < 11.01 }).isTrue()
        assertThat(fence.pieces[1].all { it.longitude > 11.02 }).isTrue()
        assertThat(fence.reaches(GeoCoordinate(latitude = 47.045, longitude = 11.015))).isFalse()
    }

    private fun northward(longitude: Double, count: Int): List<RouteCoordinate> =
        (0 until count).map { RouteCoordinate(latitude = 47.0 + it * 0.001, longitude = longitude) }
}
