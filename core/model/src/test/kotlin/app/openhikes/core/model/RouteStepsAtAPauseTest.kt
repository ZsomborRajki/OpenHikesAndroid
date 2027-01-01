package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A stretch taken out as far as a pause, and what the steps made after it then stand on. */
class RouteStepsAtAPauseTest {
    /** Five points walked, a ride home while paused, and four points walked there. */
    private val ride = (0..4).map { point(it, minute = it) } +
        point(40, minute = 34).copy(boundary = RouteBoundary.PAUSED) +
        (41..43).map { point(it, minute = it - 6) }
    private val distances = RouteTrim.distances(ride)
    private val atTheRide = distances[4]
    private val total = distances.last()

    private val offTheEnd = RouteStep.Pause(atTheRide, total)
    private val offTheStart = RouteStep.Pause(0.0, atTheRide)

    @Test
    fun theStretchAfterAPauseTakesThePauseWithIt() {
        val applied = RouteSteps.applying(listOf(offTheEnd), ride)

        assertThat(applied.route).isEqualTo(ride.subList(0, 5))
        assertThat(applied.route).isEqualTo(RouteTrim.trimmed(ride, 0.0, atTheRide))
        assertThat(applied.recordedSeconds).isEqualTo(240.0)
        assertThat(applied.movesStart).isFalse()
        assertThat(applied.movesEnd).isTrue()
    }

    @Test
    fun theStretchBeforeAPauseTakesThePauseWithIt() {
        val applied = RouteSteps.applying(listOf(offTheStart), ride)

        assertThat(applied.route).isEqualTo(listOf(ride[5].copy(boundary = null)) + ride.drop(6))
        assertThat(applied.route).isEqualTo(RouteTrim.trimmed(ride, atTheRide, total))
        assertThat(applied.recordedSeconds).isEqualTo(180.0)
        assertThat(applied.movesStart).isTrue()
        assertThat(applied.movesEnd).isFalse()
    }

    @Test
    fun pausesSideBySideAllGoWithTheStretch() {
        val twice = ride.take(5) + point(20, minute = 20).copy(boundary = RouteBoundary.PAUSED) + ride.drop(5)

        assertThat(RouteSteps.applying(offTheEnd, twice)).isEqualTo(ride.take(5))
        assertThat(RouteSteps.applying(offTheStart, twice)).isEqualTo(RouteSteps.applying(offTheStart, ride))
        assertThat(RouteSteps.applying(RouteStep.Pause(0.0, total), twice)).isEqualTo(twice)
    }

    @Test
    fun theRestTakenOutFromAStretchAlreadyTakenOutLeavesNothingPastIt() {
        val line = (0..10).map { point(it, minute = it) }
        val along = RouteTrim.distances(line)
        val middle = RouteStep.Pause(along[4], along[6])
        val left = RouteTrim.distances(RouteSteps.applying(middle, line)).last()

        val toTheEnd = RouteSteps.applying(listOf(middle, RouteStep.Pause(along[4], left)), line)
        val toTheStart = RouteSteps.applying(listOf(middle, RouteStep.Pause(0.0, along[4])), line)

        assertThat(toTheEnd.route).isEqualTo(line.take(5))
        assertThat(toTheStart.route).isEqualTo(line.drop(6))
    }

    @Test
    fun stepsMadeAfterwardsStandOnTheGroundTheyStoodOn() {
        val later = listOf(
            RouteStep.Replace(distances[1], distances[2], RoutePath.STRAIGHT),
            RouteStep.Trim(distances[1] / 2, distances[2] + distances[1] / 2)
        )

        assertThat(RouteSteps.applying(listOf(offTheEnd) + later, ride).route)
            .isEqualTo(RouteSteps.applying(later, ride.take(5)).route)
        assertThat(RouteSteps.applying(listOf(offTheStart) + later, ride).route)
            .isEqualTo(RouteSteps.applying(later, RouteTrim.trimmed(ride, atTheRide, total)).route)
    }

    @Test
    fun aWayHomeFoundFromAcrossThePauseNeverWalksTheRide() {
        val around = GeoCoordinate(0.001, 0.02)
        val fromTheFarSide = listOf(ride[5].coordinate, around, ride[0].coordinate)
        val toTheFarSide = listOf(ride[8].coordinate, around, ride[4].coordinate)

        val closedAtTheEnd = RouteSteps.applying(listOf(offTheEnd, closing(fromTheFarSide)), ride).route
        val closedAtTheStart = RouteSteps.applying(listOf(offTheStart, closing(toTheFarSide)), ride).route

        assertThat(closedAtTheEnd[5].isPauseBoundary).isTrue()
        assertThat(closedAtTheEnd.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(RouteGeometry.routeLengthMeters(closedAtTheEnd))
            .isWithin(1.0).of(atTheRide + RouteGeometry.lengthMeters(fromTheFarSide))
        assertThat(closedAtTheStart.last().isPauseBoundary).isTrue()
        assertThat(closedAtTheStart.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(RouteGeometry.routeLengthMeters(closedAtTheStart))
            .isWithin(1.0).of(total - atTheRide + RouteGeometry.lengthMeters(toTheFarSide))
    }

    @Test
    fun aWayHomeJoinedAcrossThePauseNeitherClimbsNorDescendsTheRide() {
        val heights = listOf(500.0, 510.0, 520.0, 530.0, 540.0, 100.0, 110.0, 120.0, 130.0)
        val climbing = ride.mapIndexed { index, point -> point.copy(elevationMeters = heights[index]) }
        val around = GeoCoordinate(0.001, 0.02)
        val ways = mapOf(
            offTheEnd to listOf(ride[5].coordinate, around, ride[0].coordinate),
            offTheStart to listOf(ride[8].coordinate, around, ride[4].coordinate)
        )

        for ((removed, way) in ways) {
            val cut = RouteSteps.applying(removed, climbing)
            val closed = RouteSteps.applying(closing(way), cut)
            val before = HikeRouteStatistics.from(RouteGeometry.routeLengthMeters(cut), cut)
            val after = HikeRouteStatistics.from(RouteGeometry.routeLengthMeters(closed), closed)

            assertThat(closed.size).isGreaterThan(cut.size)
            assertThat(before.elevationGainMeters).isGreaterThan(0.0)
            assertThat(after.elevationGainMeters).isEqualTo(before.elevationGainMeters)
            assertThat(after.elevationLossMeters).isEqualTo(before.elevationLossMeters)
        }
    }

    @Test
    fun aLoopClosedAfterACutThatTookThePointBesideTheHandleHasNoPauseInIt() {
        val line = ride.take(5)
        val offThePoint = RouteTrim.SNAP_METERS - 0.01
        val end = distances[3] + offThePoint
        val start = distances[1] - offThePoint
        val measured = RouteTrimLine.measureRoute(line)
        val wayBack = listOf(measured.endSpot(end)!!, GeoCoordinate(0.001, 0.002), measured.startSpot(start)!!)

        val closed = RouteSteps.applying(listOf(RouteStep.Trim(start, end), closing(wayBack)), line).route

        assertThat(closed.take(3).map { it.coordinate }).isEqualTo(line.subList(1, 4).map { it.coordinate })
        assertThat(closed).hasSize(5)
        assertThat(closed.none { it.isPauseBoundary }).isTrue()
    }

    private fun closing(way: List<GeoCoordinate>) = RouteStep.CloseLoop(RoutePath.fromCoordinates(way))

    private fun point(index: Int, minute: Int) = RouteCoordinate(
        latitude = 0.0,
        longitude = index * 0.001,
        timestampEpochMillis = 1_780_000_000_000L + minute * 60_000L
    )
}
