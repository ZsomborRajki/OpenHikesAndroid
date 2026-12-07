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
    fun longestPausesKeepExactEndpointsAndOmittedPauseBoundariesStillBreakSolidRuns() {
        // Two pauses: a tiny 10m pause at leg 10 and a huge ~15km pause at leg 40.
        // Budget allows exact endpoints for only one pause (the huge one), yet the shorter pause
        // must still break the walked run instead of drawing a solid line across the segment break.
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
        assertThat(line.pauseIndices).hasSize(2)
        val exactHugePause = line.pauseIndices.first { idx ->
            line.polyline[idx - 1] == route[40].coordinate && line.polyline[idx] == route[41].coordinate
        }
        assertThat(exactHugePause).isGreaterThan(0)
        val runs = TrailRuns(pointCount = line.polyline.size, pauseIndices = line.pauseIndices)
        val indexByCoord = route.mapIndexed { idx, point -> point.coordinate to idx }.toMap()
        for (walkedRun in runs.walkedRuns) {
            val firstOriginal = checkNotNull(indexByCoord[line.polyline[walkedRun.first]])
            val lastOriginal = checkNotNull(indexByCoord[line.polyline[walkedRun.last]])
            val crossesPause = (firstOriginal + 1..lastOriginal).any { route[it].boundary == RouteBoundary.PAUSED }
            assertThat(crossesPause).isFalse()
        }
    }

    @Test
    fun routeWithMorePausesThanBudgetNeverBridgesAnySegmentBreakWithSolidRun() {
        // 31 pauses exceed DEFAULT_PAUSE_END_BUDGET (60 endpoints = 30 pauses) on a 400-point route.
        val pauseStarts = (1..31).map { it * 12 }.toSet()
        val route = (0 until 400).map { index ->
            val segmentNumber = pauseStarts.count { it <= index }
            val lat = 47.60 + index * 0.0001 + segmentNumber * 0.01
            val lon = 12.80 + index * 0.0001
            val boundary = if (index in pauseStarts) RouteBoundary.PAUSED else null
            RouteCoordinate(latitude = lat, longitude = lon, boundary = boundary)
        }

        val line = TrailWidgetLineDecimator.decimate(route)
        val runs = TrailRuns(pointCount = line.polyline.size, pauseIndices = line.pauseIndices)
        val indexByCoord = route.mapIndexed { idx, point -> point.coordinate to idx }.toMap()

        assertThat(line.polyline).hasSize(TrailWidgetLineDecimator.DEFAULT_MAX_POINTS)
        for (walkedRun in runs.walkedRuns) {
            val firstOriginal = checkNotNull(indexByCoord[line.polyline[walkedRun.first]])
            val lastOriginal = checkNotNull(indexByCoord[line.polyline[walkedRun.last]])
            val crossesPause = (firstOriginal + 1..lastOriginal).any { route[it].boundary == RouteBoundary.PAUSED }
            assertThat(crossesPause).isFalse()
        }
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
