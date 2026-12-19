package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailStatsFiguresTest {
    private val idleTrail = SharedTrailSnapshot(
        hikeId = HikeId("pine-ridge"),
        title = "Pine Ridge Loop",
        tintHex = "#2E7D32FF",
        totalDistanceMeters = 8_400.0,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        elevationLowMeters = 620.0,
        elevationHighMeters = 1_040.0,
        elevationGainMeters = 420.0,
        elevationLossMeters = 415.0,
        updatedAtEpochMillis = NOW
    )

    private val walk = SharedTrailSnapshot.Walk(
        state = SharedTrailSnapshot.Walk.State.ACTIVE,
        coveredFraction = 0.62,
        furthestDistanceMeters = 5_200.0,
        activeSeconds = 3_900.0,
        startedAtEpochMillis = NOW - 3_900_000L,
        secondsLeft = 2_400.0,
        metersLeft = 3_200.0,
        ascentLeftMeters = 95.0
    )

    private val walkingTrail = idleTrail.copy(
        liveFix = SharedTrailSnapshot.LiveFix(
            coordinate = GeoCoordinate(47.635, 12.865),
            distanceAlongRouteMeters = 5_200.0,
            offRouteMeters = 3.0,
            timestampEpochMillis = NOW,
            elevationMeters = 945.0
        ),
        walk = walk
    )

    @Test
    fun aWalkUnderWayLeadsWithTheClimbAheadAndTheHeights() {
        val grid = TrailStatsFigures.trailGrid(walkingTrail)

        assertThat(grid.map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ASCENT_LEFT,
            TrailWidgetMetricKind.CURRENT_ELEVATION,
            TrailWidgetMetricKind.HIGH_POINT,
            TrailWidgetMetricKind.ELAPSED,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.LENGTH
        ).inOrder()
        assertThat(grid.first().rawValue).isEqualTo(95.0)
        assertThat(grid.single { it.kind == TrailWidgetMetricKind.DISTANCE }.rawValue).isWithin(1e-9).of(5_208.0)
    }

    @Test
    fun aWalkNoLongerLiveLeavesOutItsTimeSpentAndPromotesTheNextFigure() {
        val grid = TrailStatsFigures.trailGrid(walkingTrail, isWalkLive = false)

        assertThat(grid.map { it.kind }).doesNotContain(TrailWidgetMetricKind.ELAPSED)
        assertThat(grid.map { it.kind }).containsAtLeast(
            TrailWidgetMetricKind.ASCENT_LEFT,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.LENGTH
        ).inOrder()
    }

    @Test
    fun theRoutesClimbAndDescentFillWhatAWalkCannotSay() {
        val noFigures = walkingTrail.copy(
            liveFix = walkingTrail.liveFix?.copy(elevationMeters = null),
            walk = walk.copy(ascentLeftMeters = null, activeSeconds = 20.0)
        )

        assertThat(TrailStatsFigures.trailGrid(noFigures).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.HIGH_POINT,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.DESCENT
        ).inOrder()
    }

    @Test
    fun aTrailNobodyIsOnHasItsTwoHeights() {
        assertThat(TrailStatsFigures.trailGrid(idleTrail).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.HIGH_POINT, TrailWidgetMetricKind.LOW_POINT)
            .inOrder()
        assertThat(TrailStatsFigures.trailGrid(idleTrail.copy(elevationHighMeters = null, elevationLowMeters = null)))
            .isEmpty()
    }

    @Test
    fun heightsThatStandForNoneAreLeftOutAsARouteWithNoHeightsLeavesThemOut() {
        // Every fix of the route reported zero: its lowest, highest and the hiker's height are all 0 m.
        val zeros = walkingTrail.copy(
            elevationLowMeters = 0.0,
            elevationHighMeters = 0.0,
            elevationGainMeters = 0.0,
            elevationLossMeters = 0.0,
            elevationProfileMeters = List(8) { 0.0 },
            liveFix = walkingTrail.liveFix?.copy(elevationMeters = 0.0),
            walk = walk.copy(ascentLeftMeters = 0.0)
        )

        assertThat(TrailStatsFigures.trailGrid(zeros).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ELAPSED,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.LENGTH
        ).inOrder()
        assertThat(TrailStatsFigures.trailGrid(zeros.copy(liveFix = null, walk = null))).isEmpty()
        assertThat(TrailStatsFigures.climbAndDescent(zeros)).isEmpty()
        // A level line along the profile's floor would say nothing either.
        assertThat(zeros.statsProfile).isNull()

        // A coast walk's heights wander around the sea's: they are its own, and stated.
        val coast = zeros.copy(
            elevationLowMeters = -1.4,
            elevationHighMeters = 2.3,
            elevationProfileMeters = listOf(0.4, -1.4, 2.3, 0.8),
            liveFix = walkingTrail.liveFix?.copy(elevationMeters = 0.0)
        )
        assertThat(TrailStatsFigures.trailGrid(coast.copy(liveFix = null, walk = null)).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.HIGH_POINT, TrailWidgetMetricKind.LOW_POINT)
            .inOrder()
        assertThat(TrailStatsFigures.trailGrid(coast).map { it.kind })
            .containsAtLeast(TrailWidgetMetricKind.CURRENT_ELEVATION, TrailWidgetMetricKind.HIGH_POINT)
        assertThat(coast.statsProfile).isNotNull()
    }

    @Test
    fun theGridKeepsToItsLimit() {
        assertThat(TrailStatsFigures.trailGrid(walkingTrail, limit = 2).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.ASCENT_LEFT, TrailWidgetMetricKind.CURRENT_ELEVATION)
            .inOrder()
    }

    @Test
    fun aRecordingsGridIsEverythingItMeasuresButItsClock() {
        val recording = SharedRecordingSnapshot(
            sessionId = "session",
            startedAtEpochMillis = NOW - 2_100_000L,
            distanceMeters = 3_420.0,
            pointCount = 185,
            polyline = emptyList(),
            elevationGainMeters = 240.0,
            averageSpeedMps = 1.35,
            updatedAtEpochMillis = NOW
        )

        assertThat(TrailStatsFigures.recordingGrid(recording).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.AVERAGE_SPEED,
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.POINTS
        ).inOrder()
        assertThat(
            TrailStatsFigures.recordingGrid(
                recording.copy(distanceMeters = 0.0, pointCount = 0, elevationGainMeters = null, averageSpeedMps = null)
            )
        ).isEmpty()
    }

    @Test
    fun aClimbThatRoundsToNothingIsNoClimbAhead() {
        assertThat(TrailStatsFigures.ascentLeftCandidate(0.4)).isNull()
        assertThat(TrailStatsFigures.ascentLeftCandidate(0.0)).isNull()
        assertThat(TrailStatsFigures.ascentLeftCandidate(Double.NaN)).isNull()
        assertThat(TrailStatsFigures.ascentLeftCandidate(null)).isNull()
        assertThat(TrailStatsFigures.ascentLeftCandidate(0.6)?.kind).isEqualTo(TrailWidgetMetricKind.ASCENT_LEFT)
    }

    @Test
    fun climbAndDescentLeaveOutWhatTheRouteDoesNotMeasure() {
        assertThat(TrailStatsFigures.climbAndDescent(idleTrail).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.ASCENT, TrailWidgetMetricKind.DESCENT)
            .inOrder()
        assertThat(TrailStatsFigures.climbAndDescent(idleTrail.copy(elevationLossMeters = 0.0)).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.ASCENT)
    }

    @Test
    fun anActiveWalkArrivesItsTimeLeftAfterItWasWritten() {
        assertThat(walkingTrail.arrivalEpochMillis).isEqualTo(NOW + 2_400_000L)
        assertThat(
            walkingTrail.copy(walk = walk.copy(state = SharedTrailSnapshot.Walk.State.PAUSED)).arrivalEpochMillis
        )
            .isNull()
        assertThat(
            walkingTrail.copy(walk = walk.copy(state = SharedTrailSnapshot.Walk.State.FINISHED)).arrivalEpochMillis
        )
            .isNull()
        assertThat(walkingTrail.copy(walk = walk.copy(secondsLeft = null)).arrivalEpochMillis).isNull()
        assertThat(idleTrail.arrivalEpochMillis).isNull()
    }

    @Test
    fun aTrailIsUnderWayWithAFixOrAWalk() {
        assertThat(idleTrail.isUnderWay).isFalse()
        assertThat(walkingTrail.isUnderWay).isTrue()
        assertThat(walkingTrail.copy(walk = null).isUnderWay).isTrue()
        assertThat(walkingTrail.copy(liveFix = null).isUnderWay).isTrue()
        assertThat(idleTrail.coveredMeters).isNull()
        assertThat(walkingTrail.copy(walk = walk.copy(coveredFraction = 1.7)).coveredMeters).isEqualTo(8_400.0)
    }

    private companion object {
        const val NOW = 1_750_000_000_000L
    }
}
