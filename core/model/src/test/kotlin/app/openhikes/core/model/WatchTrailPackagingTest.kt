package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.sin
import org.junit.Test

class WatchTrailPackagingTest {
    /** About 11.1 m between points, northwards from 46.0, 8.0. */
    private fun north(count: Int, east: (Int) -> Double = { 0.0 }, startIndex: Int = 0): List<RouteCoordinate> =
        (startIndex until startIndex + count).map { RouteCoordinate(46.0 + it * STEP, 8.0 + east(it)) }

    private fun pack(route: List<RouteCoordinate>, junctions: List<TrailJunction> = emptyList()) =
        WatchTrailPackaging.pack(
            hikeId = "hike",
            title = "Ridge",
            route = route,
            junctions = junctions,
            lengthMeters = RouteProfile.from(route).totalDistanceMeters,
            sentAtEpochMillis = 1_000L
        )

    private fun packed(route: List<RouteCoordinate>, junctions: List<TrailJunction> = emptyList()): WatchTrail =
        (pack(route, junctions) as WatchTrailPacking.Packed).trail

    @Test
    fun aStraightLineCrossesAsItsTwoEnds() {
        val trail = packed(north(500))

        assertThat(trail.points).hasSize(2)
        assertThat(trail.toleranceMeters).isEqualTo(WatchTrailPackaging.TOLERANCES_METERS.first())
    }

    @Test
    fun everyDroppedPointStaysWithinTheStatedError() {
        val route = north(3_000, east = { 0.0004 * sin(it / 7.0) })
        val trail = packed(route)
        val line = trail.points

        assertThat(trail.points.size).isLessThan(route.size)
        val worst = route.maxOf { point ->
            line.zipWithNext().minOf { (a, b) -> RouteGeometry.project(point.coordinate, a, b).offRouteMeters }
        }
        assertThat(worst).isAtMost(trail.toleranceMeters + 1.0)
    }

    @Test
    fun aPauseKeepsBothEndsAndNeverBecomesTrail() {
        val before = north(200)
        val after = north(200, startIndex = 400).mapIndexed { index, point ->
            if (index == 0) point.copy(boundary = RouteBoundary.PAUSED) else point
        }
        val trail = packed(before + after)
        val line = RouteProfile.from(trail.route())

        assertThat(trail.points).hasSize(4)
        assertThat(trail.pauseIndices).containsExactly(2)
        // The 200 points of the jump have no length and cannot be matched.
        assertThat(line.totalDistanceMeters).isWithin(1.0).of(2 * 199 * STEP_METERS)
        val middleOfJump = GeoCoordinate(46.0 + 300 * STEP, 8.0)
        assertThat(line.nearestPoint(middleOfJump)!!.offRouteMeters).isGreaterThan(1_000.0)
    }

    @Test
    fun aRouteTooDenseForTheBudgetIsRefusedRatherThanCoarsened() {
        // A 60 m zigzag every point: no tolerance up to 16 m drops any of them.
        val route = north(WatchTrailPackaging.POINT_BUDGET + 10, east = { if (it % 2 == 0) 0.0 else 0.0008 })

        assertThat(pack(route)).isEqualTo(WatchTrailPacking.TooLong)
    }

    @Test
    fun aRouteWithoutAWalkedLineHasNothingToFollow() {
        assertThat(pack(north(1))).isEqualTo(WatchTrailPacking.NoLine)
        assertThat(pack(emptyList())).isEqualTo(WatchTrailPacking.NoLine)
    }

    @Test
    fun junctionsKeepTheirOwnLegOnARouteThatComesBack() {
        val out = north(300)
        val back = out.reversed().map { it.copy(longitude = it.longitude + 0.00002) }
        val route = out + back
        val full = RouteProfile.from(route)
        val outbound = TrailJunction(500.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)
        val inbound = TrailJunction(full.totalDistanceMeters - 500.0, JunctionManeuver.KEEP_LEFT, null)

        val trail = packed(route, listOf(inbound, outbound))
        val line = RouteProfile.from(trail.route())

        assertThat(trail.junctions.map { it.towardsEnd })
            .containsExactly(JunctionManeuver.TURN_LEFT, JunctionManeuver.KEEP_LEFT).inOrder()
        assertThat(trail.junctions[0].distanceMeters).isWithin(3.0).of(500.0)
        assertThat(trail.junctions[1].distanceMeters).isWithin(3.0).of(line.totalDistanceMeters - 500.0)
    }

    @Test
    fun theRevisionIsTheContentNotTheSendingTime() {
        val trail = packed(north(50))

        assertThat(trail.copy(sentAtEpochMillis = 99L).revision).isEqualTo(trail.revision)
        assertThat(trail.copy(title = "Other").revision).isNotEqualTo(trail.revision)
        assertThat(
            trail.copy(junctions = listOf(TrailJunction(10.0, JunctionManeuver.STRAIGHT, null))).revision
        ).isNotEqualTo(trail.revision)
    }

    private companion object {
        const val STEP = 0.0001
        const val STEP_METERS = 11.12
    }
}
