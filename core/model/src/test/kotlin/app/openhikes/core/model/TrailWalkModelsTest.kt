package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

class TrailWalkModelsTest {
    @Test
    fun coverageMergesOverlappingIntervalsAndRespectsGapBound() {
        var coverage = TrailWalkCoverage()
        coverage = coverage.withRecordedMatch(0.0)
        coverage = coverage.withRecordedMatch(200.0)
        coverage = coverage.withRecordedMatch(450.0)
        // Jump of 600 m exceeds GAP_BOUND_METERS (500 m) and must not bridge 450..1050.
        coverage = coverage.withRecordedMatch(1050.0)
        coverage = coverage.withRecordedMatch(1200.0)

        assertThat(coverage.coveredMeters).isWithin(0.01).of(600.0)
        assertThat(coverage.furthestDistanceMeters).isWithin(0.01).of(1200.0)
        assertThat(coverage.ranges).hasSize(2)
        assertThat(coverage.meetsMinimum).isTrue()
    }

    @Test
    fun coverageSeparatesDirectionsAndIgnoresShortWobbleTurns() {
        var coverage = TrailWalkCoverage()
        coverage = coverage.withRecordedMatch(0.0, accuracyMeters = 10.0)
        coverage = coverage.withRecordedMatch(300.0, accuracyMeters = 10.0)
        // Small 20 m backward jitter inside a 300 m forward stretch must not count as a turn.
        coverage = coverage.withRecordedMatch(280.0, accuracyMeters = 10.0)
        coverage = coverage.withRecordedMatch(400.0, accuracyMeters = 10.0)

        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)
        assertThat(coverage.walkedTowardsStart).isEmpty()
        assertThat(coverage.walkedMeters).isWithin(0.01).of(400.0)
        assertThat(coverage.coveredMeters).isWithin(0.01).of(400.0)

        // Genuine 150 m turnaround reverses direction and counts walked meters both ways while ground counts once.
        coverage = coverage.withRecordedMatch(250.0, accuracyMeters = 10.0)
        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
        assertThat(coverage.walkedTowardsStart).hasSize(1)
        assertThat(coverage.walkedMeters).isWithin(0.01).of(550.0)
        assertThat(coverage.coveredMeters).isWithin(0.01).of(400.0)
    }

    @Test
    fun accuracyWeightsPreventStandingStillWobbleFromReversingDirection() {
        var coverage = TrailWalkCoverage()
        coverage = coverage.withRecordedMatch(0.0, accuracyMeters = 10.0)
        coverage = coverage.withRecordedMatch(200.0, accuracyMeters = 60.0)
        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)

        // 90 m backwards is > 75 m minimum turn, but < (60 + 60 = 120 m) combined fix accuracy.
        coverage = coverage.withRecordedMatch(110.0, accuracyMeters = 60.0)
        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)
    }

    /** An out-and-back of 3 km, left at 1450 m on the way home and matched at 1550 m on the way back. */
    @Test
    fun anotherLegCoversTheTurnOnlyWhenTheWalkCameNearIt() {
        fun home(reached: Double) = TrailWalkCoverage()
            .withRecordedMatch(0.0)
            .withRecordedMatch(450.0)
            .withRecordedMatch(900.0)
            .withRecordedMatch(1_300.0)
            .withRecordedMatch(reached)

        val fromTheTip = home(reached = 1_490.0).withFollowed(onAnotherLeg(1_550.0, leftLegAtMeters = 1_450.0), 5.0)
        assertThat(fromTheTip.ranges).containsExactly(0.0..1_550.0)

        val turnedEarly = home(reached = 1_400.0).withFollowed(onAnotherLeg(1_620.0, leftLegAtMeters = 1_380.0), 5.0)
        assertThat(turnedEarly.ranges).containsExactly(0.0..1_400.0, 1_600.0..1_620.0).inOrder()
        assertThat(turnedEarly.lastMatchedDistance).isEqualTo(1_620.0)
        assertThat(turnedEarly.withRecordedMatch(1_700.0).ranges)
            .containsExactly(0.0..1_400.0, 1_600.0..1_700.0).inOrder()
    }

    /** Back at the same place by a shortcut, the way back to it was never walked. */
    @Test
    fun anotherLegCoversNothingTheWalkDidNotGoBackOver() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(1_200.0)
            .withRecordedMatch(1_490.0)
            .withBrokenContinuity()
            .withRecordedMatch(1_310.0)
            .withRecordedMatch(1_300.0)
            .withFollowed(onAnotherLeg(1_710.0, leftLegAtMeters = 1_290.0), 5.0)

        assertThat(coverage.ranges).containsExactly(1_200.0..1_490.0, 1_690.0..1_710.0).inOrder()
    }

    @Test
    fun anotherLegCoversNothingOverABreak() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(1_200.0)
            .withRecordedMatch(1_490.0)
            .withBrokenContinuity()
            .withFollowed(onAnotherLeg(1_550.0, leftLegAtMeters = 1_450.0), 5.0)

        assertThat(coverage.ranges).containsExactly(1_200.0..1_490.0)
    }

    /** Round a loop of 1 km against the way it is stored: matched at its start, then 90 m before its end. */
    @Test
    fun aMatchPastTheEndsCoversTheGroundFromTheTrailhead() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(10.0)
            .withMatchPastTheEnds(910.0, PassedEnds(leftAtMeters = 0.0, enteredAtMeters = 1_000.0))

        assertThat(coverage.ranges).containsExactly(0.0..10.0, 910.0..1_000.0).inOrder()
        assertThat(coverage.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
    }

    @Test
    fun aMatchPastTheEndsCoversNothingOverABreak() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(10.0)
            .withBrokenContinuity()
            .withMatchPastTheEnds(910.0, PassedEnds(leftAtMeters = 0.0, enteredAtMeters = 1_000.0))

        assertThat(coverage.ranges).isEmpty()
        assertThat(coverage.lastMatchedDistance).isEqualTo(910.0)
    }

    @Test
    fun breakContinuityPreventsBridgingAfterPauseOrOffRoute() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(0.0)
            .withRecordedMatch(150.0)
            .withBrokenContinuity()
            .withRecordedMatch(350.0)
            .withRecordedMatch(450.0)

        assertThat(coverage.coveredMeters).isWithin(0.01).of(250.0)
        assertThat(coverage.ranges).hasSize(2)
    }

    @Test
    fun recordPauseResumeActiveSecondsAndAbandonRules() {
        val t0 = 1_000_000L
        var record = TrailWalkRecord(
            hikeId = "h1",
            startedAtEpochMillis = t0,
            routeDistanceMeters = 1_000.0
        )
        assertThat(record.activeSeconds(t0 + 60_000L)).isWithin(0.01).of(60.0)

        val cutoff = t0 + TrailWalkPolicy.ABANDON_AFTER_MILLIS
        assertThat(record.isStaleAtLaunch(cutoff)).isFalse()
        assertThat(record.isStaleAtLaunch(cutoff + 1L)).isTrue()
        record = record.pausedAt(t0 + 60_000L)
        assertThat(record.isStaleAtLaunch(cutoff + 1L)).isFalse()
        assertThat(record.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(record.activeSeconds(t0 + 300_000L)).isWithin(0.01).of(60.0)
        // Paused walks are never abandoned during active session (stale-at-launch handles >24h).
        assertThat(record.isAbandoned(t0 + TrailWalkPolicy.ABANDON_AFTER_MILLIS + 60_000L)).isFalse()
        assertThat(record.isStaleAtLaunch(t0 + TrailWalkPolicy.STALE_AT_LAUNCH_AFTER_MILLIS + 1L)).isTrue()

        record = record.resumedAt(t0 + 300_000L)
        assertThat(record.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(record.activeSeconds(t0 + 330_000L)).isWithin(0.01).of(90.0)
    }

    @Test
    fun onlyAStillAutomaticWaitExpiresAtSixHoursAcrossRestart() {
        val walk = TrailWalkRecord(hikeId = "h1", startedAtEpochMillis = 0L, routeDistanceMeters = 1_000.0)
        val waiting = walk.pausedAt(10_000L, forLocation = true)
        val restored = Json.decodeFromString<TrailWalkRecord>(Json.encodeToString(waiting))
        val limit = TrailWalkPolicy.ABANDON_AFTER_MILLIS
        assertThat(restored.isStaleAtLaunch(limit)).isFalse()
        assertThat(restored.isStaleAtLaunch(limit + 1)).isTrue()
        val byHand = restored.pausedAt(20_000L)
        assertThat(byHand.isStaleAtLaunch(limit + 1)).isFalse()
        assertThat(byHand.bankedActiveSeconds).isEqualTo(restored.bankedActiveSeconds)
        assertThat(restored.resumedAt(20_000L).pausedAt(30_000L).isStaleAtLaunch(limit + 60_000L)).isFalse()
    }

    @Test
    fun aWalkCarriedOnByAnotherProcessCountsNeitherTheTimeNorTheGroundBetween() {
        val t0 = 1_000_000L
        val left = TrailWalkRecord(
            hikeId = "h1",
            startedAtEpochMillis = t0,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(100.0),
            lastMatchedAtEpochMillis = t0 + 50_000L,
            routeDistanceMeters = 1_000.0,
            clockMark = HikeClockMark(
                epochMillis = t0 + 60_000L,
                elapsedRealtimeMillis = 0L,
                wallEpochMillis = t0 + 60_000L,
                bootCount = 1
            )
        )

        val carriedOn = left.carriedOnAt(t0 + 3_600_000L)

        assertThat(carriedOn.activeSeconds(t0 + 3_600_000L)).isWithin(0.01).of(60.0)
        assertThat(carriedOn.activeSeconds(t0 + 3_610_000L)).isWithin(0.01).of(70.0)
        assertThat(carriedOn.coverage.withRecordedMatch(300.0).walkedMeters).isWithin(1.0).of(100.0)
        // Brought back again and again without a match, it is abandoned all the same.
        assertThat(carriedOn.isAbandoned(t0 + 50_000L + TrailWalkPolicy.ABANDON_AFTER_MILLIS + 1L)).isTrue()
        val paused = left.pausedAt(t0 + 60_000L)
        assertThat(paused.carriedOnAt(t0 + 3_600_000L)).isEqualTo(paused)
    }

    @Test
    fun aSecondRelaunchBeforeAnotherMatchKeepsTheOriginalActiveTime() {
        val left = TrailWalkRecord(hikeId = "h1", startedAtEpochMillis = 0L, routeDistanceMeters = 1_000.0)
            .pausedAt(30_000L)
            .resumedAt(90_000L)
            .copy(
                lastMatchedAtEpochMillis = 120_000L,
                clockMark = HikeClockMark(150_000L, 0L, 150_000L, 1)
            )
        val carried = left.carriedOnAt(300_000L)
        val restored = Json.decodeFromString<TrailWalkRecord>(Json.encodeToString(carried))
        val paused = restored.carriedOnAt(600_000L).pausedAt(630_000L)

        assertThat(paused.activeSeconds(120_000L)).isEqualTo(60.0)
        assertThat(paused.activeSeconds(630_000L)).isEqualTo(120.0)
    }

    @Test
    fun reachesEndWorksInBothDirections() {
        val coverage = TrailWalkCoverage()
            .withRecordedMatch(0.0)
            .withRecordedMatch(480.0)
            .withRecordedMatch(960.0)
        val record = TrailWalkRecord(
            hikeId = "h1",
            startedAtEpochMillis = 0L,
            coverage = coverage,
            routeDistanceMeters = 1_000.0
        )
        assertThat(record.reachesEnd(970.0)).isTrue()
        assertThat(record.reachesEnd(20.0)).isTrue()
        assertThat(record.reachesEnd(500.0)).isFalse()
    }

    @Test
    fun pendingWalkStartConfirmsAfterTwoOutwardStepsPastMinimum() {
        val t0 = 10_000L
        var pending = PendingWalkStart.start(
            hikeId = "h1",
            routeDistanceMeters = 2_000.0,
            endsApartMeters = 1_500.0,
            routeRevision = "rev1",
            distanceMeters = 0.0,
            atEpochMillis = t0
        )
        assertThat(pending.isConfirmed).isFalse()

        // Single jump past 100 m is only 1 step -> not confirmed yet.
        pending = pending.withRecordedMatch(110.0, t0 + 5_000L)
        assertThat(pending.isConfirmed).isFalse()

        // Second step further out confirms.
        pending = pending.withRecordedMatch(140.0, t0 + 10_000L)
        assertThat(pending.isConfirmed).isTrue()
        assertThat(pending.confirmedRecord.startedAtEpochMillis).isEqualTo(t0)
    }

    @Test
    fun routeRevisionIgnoresElevationChangesButDetectsPauseAndCoordinateEdits() {
        val base = listOf(
            RouteCoordinate(47.7000, 12.8000, elevationMeters = 500.0),
            RouteCoordinate(47.7010, 12.8000, elevationMeters = 520.0),
            RouteCoordinate(47.7020, 12.8000, elevationMeters = 540.0)
        )
        val differentElev = base.map { it.copy(elevationMeters = (it.elevationMeters ?: 0.0) + 10.0) }
        val withPause = listOf(base[0], base[1].copy(boundary = RouteBoundary.PAUSED), base[2])
        val reversed = base.reversed()

        assertThat(TrailWalkRecord.routeRevision(base)).isEqualTo(TrailWalkRecord.routeRevision(differentElev))
        assertThat(TrailWalkRecord.routeRevision(base)).isNotEqualTo(TrailWalkRecord.routeRevision(withPause))
        assertThat(TrailWalkRecord.routeRevision(base)).isNotEqualTo(TrailWalkRecord.routeRevision(reversed))
    }

    private fun onAnotherLeg(distanceMeters: Double, leftLegAtMeters: Double) = FollowStep(
        anchor = null,
        match = RouteProjection(distanceMeters, offRouteMeters = 0.0, GeoCoordinate(47.0, 12.0)),
        leftLegAtMeters = leftLegAtMeters
    )
}
