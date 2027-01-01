package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareFiguresTest {
    private val hillProfile: RouteProfile = RouteProfile.from(
        (0..50).map { index ->
            RouteCoordinate(
                latitude = 47.0,
                longitude = 11.0 + index * 0.0002,
                elevationMeters = 100.0 + index * 2.0
            )
        }
    )

    @Test
    fun averageSpeedIsWalkedDistanceOverActiveSeconds() {
        val figures = WalkShareFigures(
            title = "Ridge Loop",
            coveredMeters = 2_500.0,
            walkedMeters = 5_000.0,
            activeSeconds = 3_600.0,
            ascentMeters = 420.0,
            descentMeters = 400.0,
            completion = 0.5,
            startedAtEpochMillis = 1_750_000_000_000L
        )

        assertThat(figures.averageMetersPerSecond).isWithin(1e-9).of(5_000.0 / 3_600.0)
    }

    @Test
    fun speedIsNullWithoutDistanceOrActiveClock() {
        val zeroDistance = WalkShareFigures(
            title = "Ridge Loop",
            coveredMeters = 0.0,
            walkedMeters = 0.0,
            activeSeconds = 3_600.0,
            ascentMeters = null,
            descentMeters = null,
            completion = 0.0,
            startedAtEpochMillis = 1_750_000_000_000L
        )
        val zeroClock = zeroDistance.copy(walkedMeters = 5_000.0, activeSeconds = 0.0)

        assertThat(zeroDistance.averageMetersPerSecond).isNull()
        assertThat(zeroClock.averageMetersPerSecond).isNull()
    }

    @Test
    fun nullProfileOmitsClimbWhenTrailChanged() {
        val walk = buildWalk(indices = (0..50).toList())
        val figures = WalkShareFigures.from(walk = walk, title = "Hill", profile = null)

        assertThat(figures.ascentMeters).isNull()
        assertThat(figures.descentMeters).isNull()
    }

    @Test
    fun walkUpClimbsAndWalkDownDescends() {
        val up = WalkShareFigures.from(buildWalk((0..50).toList()), title = "Hill", profile = hillProfile)
        val down = WalkShareFigures.from(buildWalk((0..50).reversed().toList()), title = "Hill", profile = hillProfile)

        assertThat(up.ascentMeters).isWithin(0.001).of(100.0)
        assertThat(up.descentMeters).isWithin(0.001).of(0.0)
        assertThat(up.completion).isWithin(1e-9).of(1.0)

        assertThat(down.ascentMeters).isWithin(0.001).of(0.0)
        assertThat(down.descentMeters).isWithin(0.001).of(100.0)
        assertThat(down.completion).isWithin(1e-9).of(1.0)
    }

    @Test
    fun partialWalkDownDescendsOnlyWalkedPart() {
        val partialDown = WalkShareFigures.from(
            buildWalk((25..50).reversed().toList()),
            title = "Hill",
            profile = hillProfile
        )

        assertThat(partialDown.ascentMeters).isWithin(0.001).of(0.0)
        assertThat(partialDown.descentMeters).isWithin(0.001).of(50.0)
        assertThat(partialDown.completion).isWithin(1e-9).of(0.5)
    }

    @Test
    fun outAndBackClimbsBothWaysWhileKeepingUniqueCoveredDistance() {
        val outAndBack = WalkShareFigures.from(
            buildWalk((0..25).toList() + (0..24).reversed()),
            title = "Hill",
            profile = hillProfile
        )

        assertThat(outAndBack.ascentMeters).isWithin(0.001).of(50.0)
        assertThat(outAndBack.descentMeters).isWithin(0.001).of(50.0)
        assertThat(outAndBack.completion).isWithin(1e-9).of(0.5)
        assertThat(outAndBack.coveredMeters).isWithin(1e-9).of(hillProfile.distances[25])
        assertThat(outAndBack.averageMetersPerSecond).isWithin(1e-9).of(hillProfile.distances[25] * 2.0 / 1_800.0)
    }

    @Test
    fun singleJitterStepBackAddsNoDescent() {
        val jittered = WalkShareFigures.from(
            buildWalk((0..30).toList() + listOf(27) + (33..50).toList()),
            title = "Hill",
            profile = hillProfile
        )

        assertThat(jittered.ascentMeters).isWithin(0.001).of(100.0)
        assertThat(jittered.descentMeters).isWithin(0.001).of(0.0)
        assertThat(jittered.completion).isWithin(1e-9).of(1.0)
    }

    private fun buildWalk(indices: List<Int>): HikeWalk {
        var coverage = TrailWalkCoverage()
        for (index in indices) {
            coverage = coverage.withRecordedMatch(hillProfile.distances[index])
        }
        return HikeWalk(
            id = "w-hill",
            hikeId = HikeId("h-hill"),
            startedAtEpochMillis = 1_750_000_000_000L,
            endedAtEpochMillis = 1_750_001_800_000L,
            distanceMeters = coverage.coveredMeters,
            durationSeconds = 1_800.0,
            coveredIntervals = coverage.intervals,
            furthestDistanceMeters = coverage.furthestDistanceMeters,
            routeDistanceMeters = hillProfile.totalDistanceMeters,
            endReason = TrailWalkEndReason.ENDED
        )
    }
}
