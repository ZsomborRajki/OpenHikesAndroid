package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

    @Test
    fun aHandlesTimeIsTheTrimsOwnOverUntimedStretchesAndPauses() {
        val route = List(60) { index ->
            RouteCoordinate(
                latitude = 47.0 + index * 0.0002,
                longitude = 12.0,
                timestampEpochMillis = (baseMillis + index * 20_000L).takeUnless { index < 4 || index in 20..31 },
                boundary = if (index == 10 || index == 26 || index == 45) RouteBoundary.PAUSED else null
            )
        }
        val line = RouteTrimLine.measureRoute(route)
        val distances = line.distances

        for (index in 1 until route.lastIndex) {
            for (meters in listOf(distances[index], (distances[index] + distances[index + 1]) / 2.0)) {
                val startUpper = distances.partitionPoint { it <= meters }.coerceAtMost(route.lastIndex)
                val endUpper = distances.partitionPoint { it < meters }
                assertWithMessage("start at $meters m").that(line.timestamp(RouteTrimHandle.START, meters))
                    .isEqualTo(RouteTrim.timeAt(meters, startUpper - 1, startUpper, route, distances))
                assertWithMessage("end at $meters m").that(line.timestamp(RouteTrimHandle.END, meters))
                    .isEqualTo(RouteTrim.timeAt(meters, endUpper - 1, endUpper, route, distances))
            }
        }
    }

    @Test
    fun aHandleOnALongLineWithoutTimesReadsNextToNoneOfIt() {
        val route = CountedList(List(20_000) { RouteCoordinate(47.0 + it * 0.00005, 12.0) })
        val line = RouteTrimLine.measureRoute(route)
        route.reads = 0

        assertThat(line.timestamp(RouteTrimHandle.START, line.totalMeters * 0.4)).isNull()
        assertThat(line.timestamp(RouteTrimHandle.END, line.totalMeters * 0.6)).isNull()

        assertThat(route.reads).isAtMost(4)
    }

    private class CountedList<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0

        override val size: Int
            get() = items.size

        override fun get(index: Int): T {
            reads++
            return items[index]
        }
    }
}
