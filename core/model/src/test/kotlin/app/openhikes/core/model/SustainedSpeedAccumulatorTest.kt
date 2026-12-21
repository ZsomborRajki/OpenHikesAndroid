package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SustainedSpeedAccumulatorTest {
    @Test
    fun oneOffTrailFixSharedByTwoWindowsDoesNotSetTheSpeed() {
        val route = (0..180 step 10).map { seconds ->
            fix(seconds * WALK_MPS, seconds, eastMeters = if (seconds == 90) 50.0 else 0.0)
        }

        assertThat(statistics(route).maxSpeedMps).isWithin(TOLERANCE).of(WALK_MPS)
    }

    @Test
    fun paceHeldForAFullThreeWindowsSetsTheSpeed() {
        val walk = (0..140 step 7).map { seconds -> fix(seconds * WALK_MPS, seconds) }
        val jog = (4..120 step 4).map { seconds -> fix(140 * WALK_MPS + seconds * JOG_MPS, 140 + seconds) }

        val stats = statistics(walk + jog)
        assertThat(stats.maxSpeedMps).isWithin(TOLERANCE).of(JOG_MPS)
        assertThat(stats.averageSpeedMps!!).isLessThan(JOG_MPS)
    }

    @Test
    fun aPaceHeldForLessThanThreeWindowsHasNoMaxSpeed() {
        val route = (0..80 step 10).map { seconds -> fix(seconds * WALK_MPS, seconds) }

        val stats = statistics(route)
        assertThat(stats.maxSpeedMps).isNull()
        assertThat(stats.averageSpeedMps).isWithin(TOLERANCE).of(WALK_MPS)
    }

    @Test
    fun aTurnAtAWindowEndpointPreservesThePace() {
        val route = listOf(fix(0.0, 0), fix(42.0, 30), fix(0.0, 60), fix(42.0, 90))

        assertThat(statistics(route).maxSpeedMps).isWithin(TOLERANCE).of(WALK_MPS)
    }

    @Test
    fun aLiftThatTurnsInsideEachWindowHasNoMaxSpeed() {
        val legSeconds = 15
        val liftMps = 9.0
        val legMeters = legSeconds * liftMps
        val route = (0..180 step 5).map { seconds ->
            val legs = seconds / legSeconds
            val alongLeg = seconds % legSeconds * liftMps
            val north = (legs + 1) / 2 * legMeters + if (legs % 2 == 0) alongLeg else 0.0
            val east = legs / 2 * legMeters + if (legs % 2 == 1) alongLeg else 0.0
            fix(north, seconds, eastMeters = east)
        }

        val stats = statistics(route)
        assertThat(stats.maxSpeedMps).isNull()
        assertThat(stats.averageSpeedMps).isWithin(TOLERANCE).of(liftMps)
    }

    @Test
    fun inferredBridgeContributesToAverageAndRestartsWalkingEvidenceAtItsEnd() {
        val walk = listOf(fix(0.0, 0), fix(42.0, 30))
        val bridge = (1..4).map { index ->
            fix(42.0 + index * 150.0, 30 + index * 30).copy(provenance = RouteProvenance.INFERRED)
        }
        val afterBridge = (1..3).map { index -> fix(642.0 + index * 42.0, 150 + index * 30) }

        val stats = statistics(walk + bridge + afterBridge)
        assertThat(stats.maxSpeedMps).isWithin(TOLERANCE).of(WALK_MPS)
        assertThat(stats.averageSpeedMps!!).isGreaterThan(WALK_MPS)
        assertThat(stats.inferredDistanceMeters).isWithin(TOLERANCE).of(600.0)
    }

    @Test
    fun pausePreventsCombiningWindowsFromEitherSide() {
        val route = listOf(
            fix(0.0, 0),
            fix(42.0, 30),
            fix(84.0, 60),
            fix(126.0, 90).copy(boundary = RouteBoundary.PAUSED),
            fix(168.0, 120),
            fix(210.0, 150)
        )

        assertThat(statistics(route).maxSpeedMps).isNull()
    }

    @Test
    fun anUntimedBoundaryStillBreaksTheWindow() {
        val route = listOf(
            fix(0.0, 0),
            fix(42.0, 30),
            fix(63.0, null).copy(boundary = RouteBoundary.PAUSED),
            fix(84.0, 60),
            fix(126.0, 90)
        )

        assertThat(statistics(route).maxSpeedMps).isNull()
    }

    @Test
    fun skipsCoordinatesWhoseTimestampsAreMissingOrDoNotAdvance() {
        val route = listOf(
            fix(0.0, 0),
            fix(1_000.0, null),
            fix(42.0, 30),
            fix(1_000.0, 30),
            fix(84.0, 60),
            fix(1_000.0, 20),
            fix(126.0, 90)
        )

        assertThat(statistics(route).maxSpeedMps).isWithin(TOLERANCE).of(WALK_MPS)
    }

    private fun fix(northMeters: Double, seconds: Int?, eastMeters: Double = 0.0) = RouteCoordinate(
        latitude = northMeters / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = eastMeters / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        timestampEpochMillis = seconds?.let { it * 1_000L }
    )

    private fun statistics(route: List<RouteCoordinate>) =
        HikeRouteStatistics.from(RouteGeometry.routeLengthMeters(route), route)

    private companion object {
        const val WALK_MPS = 1.4
        const val JOG_MPS = 3.0
        const val TOLERANCE = 0.01
    }
}
