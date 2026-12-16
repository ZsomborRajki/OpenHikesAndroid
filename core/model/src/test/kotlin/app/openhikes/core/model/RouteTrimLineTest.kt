package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteTrimLineTest {
    private val baseMillis = 1_780_000_000_000L

    private fun twoRunRoute(): List<RouteCoordinate> = listOf(
        RouteCoordinate(47.0, 12.0, timestampEpochMillis = baseMillis),
        RouteCoordinate(47.002, 12.0, timestampEpochMillis = baseMillis + 180_000L),
        RouteCoordinate(
            47.002,
            12.1,
            timestampEpochMillis = baseMillis + 600_000L,
            boundary = RouteBoundary.PAUSED
        ),
        RouteCoordinate(47.004, 12.1, timestampEpochMillis = baseMillis + 780_000L)
    )

    private fun consecutiveBreaksRoute(): List<RouteCoordinate> = listOf(
        RouteCoordinate(47.0, 12.0, timestampEpochMillis = baseMillis),
        RouteCoordinate(47.002, 12.0, timestampEpochMillis = baseMillis + 180_000L),
        RouteCoordinate(
            47.002,
            12.05,
            timestampEpochMillis = baseMillis + 400_000L,
            boundary = RouteBoundary.PAUSED
        ),
        RouteCoordinate(
            47.002,
            12.1,
            timestampEpochMillis = baseMillis + 600_000L,
            boundary = RouteBoundary.PAUSED
        ),
        RouteCoordinate(47.004, 12.1, timestampEpochMillis = baseMillis + 780_000L)
    )

    @Test
    fun walkedHitAtPicksCorrectRunAtExactPauseAndPrefersKeptRunOnOverlap() {
        val line = RouteTrimLine.measureRoute(twoRunRoute())
        val pauseDist = line.distances[1]

        val run1Hit = line.walkedHitAt(GeoCoordinate(47.002, 12.0), withinReachMeters = 40.0)!!
        assertThat(run1Hit.runIndexRange).isEqualTo(0..1)
        assertThat(run1Hit.distanceMeters).isWithin(0.01).of(pauseDist)

        val run2Hit = line.walkedHitAt(GeoCoordinate(47.002, 12.1), withinReachMeters = 40.0)!!
        assertThat(run2Hit.runIndexRange).isEqualTo(2..3)
        assertThat(run2Hit.distanceMeters).isWithin(0.01).of(pauseDist)

        val outAndBack = listOf(
            RouteCoordinate(47.0, 12.0),
            RouteCoordinate(47.002, 12.0),
            RouteCoordinate(47.002, 12.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.0, 12.0)
        )
        val outAndBackLine = RouteTrimLine.measureRoute(outAndBack)
        val keptOnlyReturn = outAndBackLine.distances[2]..outAndBackLine.totalMeters
        val overlapHit = outAndBackLine.walkedHitAt(
            coordinate = GeoCoordinate(47.001, 12.0),
            withinReachMeters = 40.0,
            keptRange = keptOnlyReturn
        )!!
        assertThat(overlapHit.runIndexRange).isEqualTo(2..3)
    }

    @Test
    fun coordinatesBetweenUsesCorrectSideAtExactPauseAndConsecutiveBreaks() {
        val twoRunLine = RouteTrimLine.measureRoute(twoRunRoute())
        val pauseDist = twoRunLine.distances[1]

        val run1Cover = twoRunLine.coordinatesBetween(130.0, pauseDist, withinRun = 0..1)
        assertThat(run1Cover.last()).isEqualTo(GeoCoordinate(47.002, 12.0))
        assertThat(run1Cover.all { it.longitude == 12.0 }).isTrue()

        val run2Cover = twoRunLine.coordinatesBetween(pauseDist, 315.0, withinRun = 2..3)
        assertThat(run2Cover.first()).isEqualTo(GeoCoordinate(47.002, 12.1))
        assertThat(run2Cover.all { it.longitude == 12.1 }).isTrue()

        val twoArgRun2 = twoRunLine.coordinatesBetween(pauseDist, 315.0)
        assertThat(twoArgRun2.first()).isEqualTo(GeoCoordinate(47.002, 12.1))

        val consecutiveLine = RouteTrimLine.measureRoute(consecutiveBreaksRoute())
        val consecutivePause = consecutiveLine.distances[1]
        val secondRunCover = consecutiveLine.coordinatesBetween(consecutivePause, 315.0, withinRun = 3..4)
        assertThat(secondRunCover.first()).isEqualTo(GeoCoordinate(47.002, 12.1))
        assertThat(secondRunCover.none { it.longitude == 12.05 }).isTrue()
    }

    @Test
    fun startSpotAndEndSpotSelectRespectiveSidesAtExactPause() {
        val line = RouteTrimLine.measureRoute(consecutiveBreaksRoute())
        val pauseDist = line.distances[1]

        assertThat(line.endSpot(pauseDist, takingOffPause = true)).isEqualTo(GeoCoordinate(47.002, 12.0))
        assertThat(line.startSpot(pauseDist, takingOffPause = true)).isEqualTo(GeoCoordinate(47.002, 12.1))
    }
}
