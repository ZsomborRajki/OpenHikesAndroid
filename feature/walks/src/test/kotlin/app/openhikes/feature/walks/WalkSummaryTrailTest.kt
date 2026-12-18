package app.openhikes.feature.walks

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkEndReason
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkSummaryTrailTest {
    private val route = listOf(
        RouteCoordinate(47.7180, 12.8300, elevationMeters = 520.0),
        RouteCoordinate(47.7210, 12.8340, elevationMeters = 560.0),
        RouteCoordinate(47.7240, 12.8380, elevationMeters = 600.0)
    )
    private val trail = WalkSummaryTrail.prepare(route)
    private val length = trail.profile.totalDistanceMeters
    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = length,
        dateEpochMillis = 0L,
        route = route
    )
    private val walk = HikeWalk(
        id = "w1",
        hikeId = hike.id,
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 1_000L,
        distanceMeters = length / 2.0,
        durationSeconds = 1.0,
        coveredIntervals = listOf(0.0, length / 2.0),
        furthestDistanceMeters = length / 2.0,
        routeDistanceMeters = length,
        endReason = TrailWalkEndReason.ENDED,
        routeRevision = trail.revision
    )

    @Test
    fun theTrackerStartsWhereTheWalkGotToHeldToTheLine() {
        assertThat(trail.trackerStart(walk)).isWithin(1e-6).of(length / 2.0)
        assertThat(trail.trackerStart(walk.copy(furthestDistanceMeters = length * 3.0))).isWithin(1e-6).of(length)
    }

    @Test
    fun aTrailChangedSinceTheWalkStartsAtTheTrailheadAndShadesNothing() {
        val stale = walk.copy(routeRevision = "an earlier line")

        assertThat(trail.isWalkedBy(stale)).isFalse()
        assertThat(trail.trackerStart(stale)).isEqualTo(0.0)
        assertThat((trail.graph(hike, stale) as WalkSummaryGraph.Profile).coverage.ranges).isEmpty()
    }

    @Test
    fun theGraphIsTheBarForAGoneHikeAndATrailWithNoHeights() {
        val flat = WalkSummaryTrail.prepare(route.map { it.copy(elevationMeters = null) })

        assertThat(trail.graph(hike = null, walk = walk)).isEqualTo(WalkSummaryGraph.Bar)
        assertThat(flat.graph(hike = hike, walk = walk)).isEqualTo(WalkSummaryGraph.Bar)
        assertThat((trail.graph(hike, walk) as WalkSummaryGraph.Profile).coverage.ranges)
            .isEqualTo(walk.coverage.ranges)
    }

    @Test
    fun stretchesAreLinesAlongTheTrailOrNothing() {
        val stretches = checkNotNull(trail.coveredStretches(walk.coverage.ranges))

        assertThat(stretches.segments).hasSize(1)
        assertThat(stretches.bounds).isNotNull()
        assertThat(trail.coveredStretches(emptyList())).isNull()
    }

    @Test
    fun theTrailsOwnClimbIsMeasuredOnce() {
        assertThat(trail.ascentMeters).isWithin(1e-6).of(80.0)
    }
}
