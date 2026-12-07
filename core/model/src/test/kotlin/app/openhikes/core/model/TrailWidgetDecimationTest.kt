package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailWidgetDecimationTest {
    @Test
    fun shortRouteIsKeptWholeWithPauseIndicesPreserved() {
        val route = listOf(
            RouteCoordinate(latitude = 47.630, longitude = 12.860),
            RouteCoordinate(latitude = 47.631, longitude = 12.861),
            RouteCoordinate(latitude = 47.640, longitude = 12.870, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(latitude = 47.641, longitude = 12.871)
        )

        val line = TrailWidgetLineDecimator.decimate(route, maxPoints = 180)

        assertThat(line.polyline).hasSize(4)
        assertThat(line.pauseIndices).containsExactly(2)
    }

    @Test
    fun longRouteIsCappedAtMaxPointsAndKeepsEndpointsAndPauseBoundaries() {
        val route = (0 until 1_000).map { index ->
            val lat = 47.60 + index * 0.0001
            val lon = if (index >= 500) 12.95 + (index - 500) * 0.0001 else 12.80 + index * 0.0001
            val boundary = if (index == 500) RouteBoundary.PAUSED else null
            RouteCoordinate(latitude = lat, longitude = lon, boundary = boundary)
        }

        val line = TrailWidgetLineDecimator.decimate(route, maxPoints = 180)

        assertThat(line.polyline).hasSize(180)
        assertThat(line.polyline.first()).isEqualTo(route.first().coordinate)
        assertThat(line.polyline.last()).isEqualTo(route.last().coordinate)
        assertThat(line.pauseIndices).hasSize(1)
        val pauseIdx = line.pauseIndices.single()
        assertThat(line.polyline[pauseIdx - 1]).isEqualTo(route[499].coordinate)
        assertThat(line.polyline[pauseIdx]).isEqualTo(route[500].coordinate)
    }

    @Test
    fun longestPausesWinWhenPauseBudgetIsExceededAndUnaffordedPausesAreNotMislabeled() {
        // Two pauses: a tiny 10m pause at leg 10 and a huge ~15km pause at leg 40.
        // Budget allows only 2 pause endpoints (one pause).
        val route = (0 until 100).map { index ->
            val lat = when {
                index == 11 -> 47.60 + 10 * 0.0001 + 0.00009
                index >= 41 -> 47.75 + (index - 41) * 0.0001
                else -> 47.60 + index * 0.0001
            }
            val boundary = if (index == 11 || index == 41) RouteBoundary.PAUSED else null
            RouteCoordinate(latitude = lat, longitude = 12.86, boundary = boundary)
        }

        val line = TrailWidgetLineDecimator.decimate(route, maxPoints = 20, pauseEndBudget = 2)

        assertThat(line.polyline).hasSize(20)
        assertThat(line.pauseIndices).hasSize(1)
        val pauseIdx = line.pauseIndices.single()
        assertThat(line.polyline[pauseIdx - 1]).isEqualTo(route[40].coordinate)
        assertThat(line.polyline[pauseIdx]).isEqualTo(route[41].coordinate)
    }

    @Test
    fun decimatedIndicesKeepingReturnsExactBudgetWithoutDroppingRequired() {
        val kept = TrailWidgetLineDecimator.decimatedIndicesKeeping(
            count = 500,
            maxPoints = 50,
            required = setOf(10, 11, 250, 251)
        )

        assertThat(kept).hasSize(50)
        assertThat(kept).containsAtLeast(0, 10, 11, 250, 251, 499)
        assertThat(kept).isInStrictOrder()
    }
}
