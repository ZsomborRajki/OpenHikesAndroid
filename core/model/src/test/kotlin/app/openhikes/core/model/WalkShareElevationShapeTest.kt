package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareElevationShapeTest {
    @Test
    fun theProfileSpansTheBoxFromItsHighestPointToItsLowest() {
        val shape = WalkShareElevationShape.fit(
            samples = listOf(sample(0.0, 100.0), sample(500.0, 300.0), sample(1_000.0, 200.0)),
            lengthMeters = 1_000.0,
            walked = emptyList()
        )

        assertThat(shape.profile).hasSize(1)
        val line = shape.profile.single()
        assertThat(line.map { it.x }).containsExactly(0.0, 0.5, 1.0).inOrder()
        assertThat(line[0].y).isWithin(1e-9).of(1.0)
        assertThat(line[1].y).isWithin(1e-9).of(0.0)
        assertThat(line[2].y).isWithin(1e-9).of(0.5)
    }

    @Test
    fun levelGroundSitsOnTheMiddleRatherThanStretchingNoiseToAMountain() {
        val shape = WalkShareElevationShape.fit(
            samples = listOf(sample(0.0, 100.0), sample(500.0, 102.0), sample(1_000.0, 100.0)),
            lengthMeters = 1_000.0,
            walked = emptyList()
        )

        for (point in shape.profile.single()) {
            assertThat(point.y).isWithin(0.11).of(0.5)
        }
    }

    @Test
    fun aPauseIsAGapNeverJoined() {
        val shape = WalkShareElevationShape.fit(
            samples = listOf(
                sample(0.0, 100.0),
                sample(400.0, 200.0),
                sample(400.0, 500.0, resumesAfterPause = true),
                sample(1_000.0, 400.0)
            ),
            lengthMeters = 1_000.0,
            walked = emptyList()
        )

        assertThat(shape.profile).hasSize(2)
        assertThat(shape.profile[0].last().y).isWithin(1e-9).of(0.75)
        assertThat(shape.profile[1].first().y).isWithin(1e-9).of(0.0)
    }

    @Test
    fun aTrailWithoutHeightsHasNoProfile() {
        assertThat(WalkShareElevationShape.fit(emptyList(), 1_000.0, emptyList()).isEmpty).isTrue()
        assertThat(WalkShareElevationShape.fit(listOf(sample(0.0, 100.0)), 1_000.0, emptyList()).isEmpty).isTrue()
        val noLength = WalkShareElevationShape.fit(listOf(sample(0.0, 1.0), sample(0.0, 2.0)), 0.0, emptyList())
        assertThat(noLength.isEmpty).isTrue()
        val flatRoute = RouteProfile.from(listOf(RouteCoordinate(0.0, 0.0), RouteCoordinate(0.0, 0.01)))
        assertThat(WalkShareElevationShape.fromProfile(flatRoute, walk(flatRoute), trailMatchesWalk = true).isEmpty)
            .isTrue()
    }

    @Test
    fun theWalkedStretchesAreSharesOfTheTrailMarkedOnlyWhenTheTrailIsUnchanged() {
        val route = listOf(
            RouteCoordinate(0.0, 0.0, elevationMeters = 100.0),
            RouteCoordinate(0.0, 0.005, elevationMeters = 200.0),
            RouteCoordinate(0.0, 0.01, elevationMeters = 150.0)
        )
        val profile = RouteProfile.from(route)
        val half = profile.totalDistanceMeters / 2.0
        val walk = walk(profile, coveredIntervals = listOf(0.0, half))

        val matched = WalkShareElevationShape.fromProfile(profile, walk, trailMatchesWalk = true)
        assertThat(matched.walked).hasSize(1)
        assertThat(matched.walked.single().start).isWithin(1e-9).of(0.0)
        assertThat(matched.walked.single().endInclusive).isWithin(1e-6).of(0.5)

        val changed = WalkShareElevationShape.fromProfile(profile, walk, trailMatchesWalk = false)
        assertThat(changed.walked).isEmpty()
        assertThat(changed.profile).isNotEmpty()
    }

    private fun sample(distance: Double, elevation: Double, resumesAfterPause: Boolean = false) =
        ElevationSample(distanceMeters = distance, elevationMeters = elevation, resumesAfterPause = resumesAfterPause)

    private fun walk(profile: RouteProfile, coveredIntervals: List<Double> = emptyList()) = HikeWalk(
        id = "w",
        hikeId = HikeId("h"),
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 1_000L,
        distanceMeters = profile.totalDistanceMeters,
        durationSeconds = 1.0,
        coveredIntervals = coveredIntervals,
        furthestDistanceMeters = profile.totalDistanceMeters,
        routeDistanceMeters = profile.totalDistanceMeters,
        endReason = TrailWalkEndReason.REACHED_END
    )
}
