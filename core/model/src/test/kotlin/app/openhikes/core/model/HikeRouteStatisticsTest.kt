package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeRouteStatisticsTest {
    @Test
    fun computesDurationsSpeedsAndSkipsPauseLegAndStationaryIntervals() {
        val baseMillis = 1_700_000_000_000L
        val route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 500.0, timestampEpochMillis = baseMillis),
            RouteCoordinate(47.7190, 12.8300, elevationMeters = 515.0, timestampEpochMillis = baseMillis + 60_000L),
            RouteCoordinate(
                latitude = 47.719001,
                longitude = 12.830001,
                elevationMeters = 515.0,
                timestampEpochMillis = baseMillis + 180_000L
            ),
            RouteCoordinate(
                latitude = 47.7500,
                longitude = 12.8600,
                elevationMeters = 600.0,
                timestampEpochMillis = baseMillis + 300_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(
                latitude = 47.7510,
                longitude = 12.8600,
                elevationMeters = 610.0,
                timestampEpochMillis = baseMillis + 360_000L
            )
        )
        val distance = RouteGeometry.routeLengthMeters(route)
        val stats = HikeRouteStatistics.from(distance, route)

        assertThat(stats.pointCount).isEqualTo(5)
        assertThat(stats.durationSeconds).isWithin(1e-6).of(360.0)
        assertThat(stats.movingDurationSeconds!!).isLessThan(stats.durationSeconds!!)
        assertThat(stats.elevationGainMeters).isWithin(1e-6).of(25.0)
        assertThat(stats.maxSpeedMps).isNull()
        assertThat(stats.averageSpeedMps!!).isGreaterThan(0.0)
    }

    @Test
    fun untimedFirstMiddleOrLastSegmentContributesOnlyToTotalDistance() {
        val first = listOf(
            RouteCoordinate(0.0, 0.0, timestampEpochMillis = 0L),
            RouteCoordinate(0.001, 0.0, timestampEpochMillis = 100_000L)
        )
        val last = listOf(
            RouteCoordinate(1.0, 0.0, timestampEpochMillis = 300_000L),
            RouteCoordinate(1.001, 0.0, timestampEpochMillis = 400_000L)
        )
        val untimed = listOf(RouteCoordinate(2.0, 0.0), RouteCoordinate(2.09, 0.0))
        val timedMeters = RouteGeometry.routeLengthMeters(first) + RouteGeometry.routeLengthMeters(last)
        for (position in 0..2) {
            val segments = mutableListOf(first, last).apply { add(position, untimed) }
            val route = segments.flatMapIndexed { index, segment ->
                if (index == 0) {
                    segment
                } else {
                    listOf(segment.first().copy(boundary = RouteBoundary.PAUSED), segment.last())
                }
            }
            val distance = RouteGeometry.routeLengthMeters(route)
            val stats = HikeRouteStatistics.from(distance, route)

            assertThat(distance).isWithin(1e-6).of(timedMeters + RouteGeometry.routeLengthMeters(untimed))
            assertThat(stats.movingDurationSeconds).isEqualTo(200.0)
            assertThat(stats.movingAverageSpeedMps).isWithin(1e-6).of(timedMeters / 200.0)
            assertThat(stats.averageSpeedMps).isWithin(1e-6).of(timedMeters / 400.0)
        }
    }

    @Test
    fun missingTimesCountBetweenTimedPointsOnlyWithinTheSameSegment() {
        val route = listOf(
            RouteCoordinate(0.0, 0.0, timestampEpochMillis = 0L),
            RouteCoordinate(0.001, 0.001),
            RouteCoordinate(0.002, 0.0, timestampEpochMillis = 100_000L),
            RouteCoordinate(0.1, 0.0),
            RouteCoordinate(1.0, 0.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(1.1, 0.0, timestampEpochMillis = 200_000L),
            RouteCoordinate(1.101, 0.0, timestampEpochMillis = 300_000L)
        )
        val timedMeters = RouteGeometry.routeLengthMeters(route.take(3)) +
            RouteGeometry.routeLengthMeters(route.takeLast(2))
        val stats = HikeRouteStatistics.from(RouteGeometry.routeLengthMeters(route), route)

        assertThat(stats.movingAverageSpeedMps).isWithin(1e-6).of(timedMeters / 200.0)
    }
}
