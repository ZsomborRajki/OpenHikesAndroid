package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Test

class WalkRecordingSeedTest {
    private val startMillis = 1_750_000_000_000L

    private val outAndBackRoute: List<RouteCoordinate> = buildList {
        for (step in 0..15) {
            add(
                RouteCoordinate(
                    latitude = 47.63 + step * 0.0005,
                    longitude = 12.86,
                    elevationMeters = 600.0 + step * 8.0
                )
            )
        }
        for (step in 14 downTo 0) {
            add(
                RouteCoordinate(
                    latitude = 47.63 + step * 0.0005,
                    longitude = 12.8604,
                    elevationMeters = 600.0 + step * 8.0
                )
            )
        }
    }
    private val profile = RouteProfile.from(outAndBackRoute)

    private fun walk(
        indices: List<Int>,
        offsetSeconds: Double = 0.0,
        continuing: TrailWalkRecord? = null
    ): TrailWalkRecord {
        var record = continuing ?: TrailWalkRecord(
            hikeId = "hike-1",
            startedAtEpochMillis = startMillis,
            routeDistanceMeters = profile.totalDistanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(outAndBackRoute)
        )
        indices.forEachIndexed { step, routeIndex ->
            val distance = profile.distances[routeIndex]
            val atMillis = startMillis + ((offsetSeconds + step * 60.0) * 1_000.0).toLong()
            record = record.copy(
                coverage = record.coverage.withRecordedMatch(distance),
                lastFollowedDistanceMeters = distance,
                lastMatchedAtEpochMillis = atMillis
            )
        }
        return record
    }

    private fun replayed(points: List<RecordingPoint>): RecordingDistanceAccumulator {
        val accumulator = RecordingDistanceAccumulator()
        for (point in points) {
            accumulator.append(point)
        }
        return accumulator
    }

    private fun isAt(point: RecordingPoint?, routeIndex: Int): Boolean {
        val coord = point?.coordinate ?: return false
        return RouteGeometry.distanceMeters(coord, outAndBackRoute[routeIndex].coordinate) < 0.5
    }

    @Test
    fun oneStretchCarriesLineInFullWithExactTimestampsHeightsAndDenseSpacing() {
        val seed = checkNotNull(RecordingSeed.carrying(walk((0..6).toList()), along = profile))

        assertThat(seed.startedAtEpochMillis).isEqualTo(startMillis)
        assertThat(isAt(seed.points.firstOrNull(), 0)).isTrue()
        assertThat(isAt(seed.points.lastOrNull(), 6)).isTrue()
        assertThat(seed.points.first().timestampEpochMillis).isEqualTo(startMillis)
        assertThat(seed.points.last().timestampEpochMillis).isEqualTo(startMillis + 360_000L)
        assertThat(seed.points.all { !it.hasFlag(RecordingPointFlags.RESUMED) }).isTrue()
        assertThat(seed.points.all { it.hasFlag(RecordingPointFlags.CARRIED) }).isTrue()

        for ((prev, next) in seed.points.zipWithNext()) {
            assertThat(next.timestampEpochMillis).isGreaterThan(prev.timestampEpochMillis)
            assertThat(next.timestampEpochMillis - prev.timestampEpochMillis)
                .isAtMost((RecordingSeed.MAXIMUM_LEG_SECONDS * 1_000.0).toLong() + 1L)
            assertThat(TrailMatcher.needsDistanceEvidence(prev, next)).isFalse()
        }

        assertThat(seed.points.first().elevationMeters).isWithin(0.05).of(600.0)
        assertThat(seed.points.last().elevationMeters).isWithin(0.05).of(648.0)
        val counted = replayed(seed.points)
        assertThat(counted.distanceMeters).isWithin(1.0).of(profile.distances[6])
        assertThat(counted.recordedDurationSeconds).isWithin(0.01).of(360.0)
        assertThat(counted.elevationGainMeters).isWithin(4.0).of(46.0)
    }

    @Test
    fun longDrawnLegsAreSubdividedBelowSparseThreshold() {
        val straightRoute = listOf(
            RouteCoordinate(47.630, 12.860),
            RouteCoordinate(47.639, 12.860)
        )
        val straight = RouteProfile.from(straightRoute)
        var record = TrailWalkRecord(
            hikeId = "straight",
            startedAtEpochMillis = startMillis,
            routeDistanceMeters = straight.totalDistanceMeters
        )
        listOf(0.0, 400.0, 800.0).forEachIndexed { step, distance ->
            record = record.copy(
                coverage = record.coverage.withRecordedMatch(distance),
                lastMatchedAtEpochMillis = startMillis + step * 300_000L
            )
        }

        val seed = checkNotNull(RecordingSeed.carrying(record, along = straight))
        for ((prev, next) in seed.points.zipWithNext()) {
            val legMeters = RouteGeometry.distanceMeters(prev.coordinate, next.coordinate)
            assertThat(legMeters).isAtMost(RecordingSeed.MAXIMUM_LEG_METERS + 0.5)
        }
        assertThat(replayed(seed.points).distanceMeters).isWithin(1.0).of(800.0)
    }

    @Test
    fun reverseAndOutAndBackStretchesPreserveDirectionWithoutFalseBreaks() {
        val reversedSeed = checkNotNull(RecordingSeed.carrying(walk((6 downTo 0).toList()), along = profile))
        assertThat(isAt(reversedSeed.points.firstOrNull(), 6)).isTrue()
        assertThat(isAt(reversedSeed.points.lastOrNull(), 0)).isTrue()
        assertThat(reversedSeed.points.all { !it.hasFlag(RecordingPointFlags.RESUMED) }).isTrue()

        val outAndBackRecord = walk((0..10).toList() + (9 downTo 4).toList())
        val outAndBackSeed = checkNotNull(RecordingSeed.carrying(outAndBackRecord, along = profile))
        assertThat(isAt(outAndBackSeed.points.firstOrNull(), 0)).isTrue()
        assertThat(isAt(outAndBackSeed.points.lastOrNull(), 4)).isTrue()
        assertThat(outAndBackSeed.points.all { !it.hasFlag(RecordingPointFlags.RESUMED) }).isTrue()
        val walkedMeters = profile.distances[10] + (profile.distances[10] - profile.distances[4])
        assertThat(replayed(outAndBackSeed.points).distanceMeters).isWithin(1.0).of(walkedMeters)
    }

    private val splitTrail = RouteProfile.from(
        listOf(
            RouteCoordinate(47.000, 12.0),
            RouteCoordinate(47.002, 12.0),
            RouteCoordinate(47.020, 12.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.026, 12.0)
        )
    )

    private fun seedOnSplitTrail(coverage: TrailWalkCoverage): RecordingSeed {
        val record = TrailWalkRecord(
            hikeId = "split",
            startedAtEpochMillis = startMillis,
            coverage = coverage,
            lastMatchedAtEpochMillis = startMillis + 420_000L,
            routeDistanceMeters = splitTrail.totalDistanceMeters
        )
        return checkNotNull(RecordingSeed.carrying(record, along = splitTrail))
    }

    @Test
    fun nearbyMatchesOnOppositeSidesOfPauseStaySeparateInBothDirections() {
        val pause = splitTrail.distances[1]
        val matches = listOf(
            listOf(0.0, pause - 0.25, pause + 0.25, pause + 150.0),
            listOf(0.0, pause, pause + 0.25, pause + 150.0),
            listOf(0.0, pause - 0.25, pause, pause + 150.0)
        )
        for (distances in matches + matches.map { it.reversed() }) {
            val coverage = TrailWalkCoverage()
                .withRecordedMatch(distances[0])
                .withRecordedMatch(distances[1])
                .withBrokenContinuity()
                .withRecordedMatch(distances[2])
                .withRecordedMatch(distances[3])
            val seed = seedOnSplitTrail(coverage)
            val resumed = seed.points.single { it.hasFlag(RecordingPointFlags.RESUMED) }
            val pauseEndpoint = if (distances.first() == 0.0) splitTrail.coordinates[2] else splitTrail.coordinates[1]
            val offset = RouteGeometry.distanceMeters(resumed.coordinate, pauseEndpoint)
            assertThat(offset).isWithin(0.01).of(abs(distances[2] - pause))
            assertThat(replayed(seed.points).distanceMeters).isWithin(0.01).of(coverage.walkedMeters)

            val saved = RecordingPreparation.prepare(seed.points, startMillis) as RecordingPreparationResult.Success
            assertThat(saved.prepared.route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
            assertThat(saved.prepared.routeLengthMeters).isWithin(0.01).of(coverage.walkedMeters)
        }
    }

    @Test
    fun turningAtAPauseOnTheSameSegmentKeepsTheRecordingContinuous() {
        val pause = splitTrail.distances[1]
        for (start in listOf(0.0, pause + 200.0)) {
            val coverage = TrailWalkCoverage()
                .withRecordedMatch(start)
                .withRecordedMatch(pause)
                .withRecordedMatch(start)
            val seed = seedOnSplitTrail(coverage)
            assertThat(seed.points.none { it.hasFlag(RecordingPointFlags.RESUMED) }).isTrue()
            assertThat(replayed(seed.points).distanceMeters).isWithin(0.01).of(coverage.walkedMeters)
        }
    }

    @Test
    fun separatedStretchesAndPausesPreserveBreaksAndExcludePauseClock() {
        var gapped = walk((0..4).toList())
        gapped = gapped.copy(coverage = gapped.coverage.withBrokenContinuity())
        gapped = walk((8..12).toList(), offsetSeconds = 300.0, continuing = gapped)

        val gappedSeed = checkNotNull(RecordingSeed.carrying(gapped, along = profile))
        val resumedPoints = gappedSeed.points.filter { it.hasFlag(RecordingPointFlags.RESUMED) }
        assertThat(resumedPoints).hasSize(1)
        assertThat(isAt(resumedPoints.firstOrNull(), 8)).isTrue()
        val coveredMeters = profile.distances[4] + (profile.distances[12] - profile.distances[8])
        assertThat(replayed(gappedSeed.points).distanceMeters).isWithin(1.0).of(coveredMeters)
        val prepared = RecordingPreparation.prepare(
            points = gappedSeed.points,
            startedAtEpochMillis = gappedSeed.startedAtEpochMillis
        ) as RecordingPreparationResult.Success
        assertThat(prepared.prepared.route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
        assertThat(prepared.prepared.routeLengthMeters).isWithin(1.0).of(coveredMeters)
        // With no trail graph nothing moves, so no raw line is kept. When matching moves points, the
        // raw line that undoing it goes back to is these same points, keeping the seed's break and clock.
        assertThat(prepared.prepared.rawRoute).isEmpty()
        val raw = gappedSeed.points.map { it.toRouteCoordinate() }
        assertThat(raw.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
        assertThat(raw.first().timestampEpochMillis).isEqualTo(gappedSeed.startedAtEpochMillis)
        assertThat(raw.last().timestampEpochMillis).isEqualTo(gappedSeed.points.last().timestampEpochMillis)
        assertThat(RouteGeometry.routeLengthMeters(raw)).isWithin(1.0).of(coveredMeters)

        // Explicit 10-minute pause across separated stretches puts pause duration into the break.
        var paused = walk((0..4).toList())
            .pausedAt(startMillis + 240_000L)
            .resumedAt(startMillis + 840_000L)
        paused = walk((8..12).toList(), offsetSeconds = 840.0, continuing = paused)
        val pausedSeed = checkNotNull(RecordingSeed.carrying(paused, along = profile))
        val openingIdx = pausedSeed.points.indexOfFirst { it.hasFlag(RecordingPointFlags.RESUMED) }
        assertThat(openingIdx).isGreaterThan(0)
        val breakMillis = pausedSeed.points[openingIdx].timestampEpochMillis -
            pausedSeed.points[openingIdx - 1].timestampEpochMillis
        assertThat(breakMillis).isWithin(10L).of(600_000L)
        assertThat(pausedSeed.points.last().timestampEpochMillis).isEqualTo(startMillis + 1_080_000L)
        assertThat(replayed(pausedSeed.points).recordedDurationSeconds).isWithin(0.05).of(480.0)
    }

    @Test
    fun pauseWithNoBreakWaitsAtStartAndPreservesEndpoints() {
        var record = walk((0..4).toList())
            .pausedAt(startMillis + 240_000L)
            .resumedAt(startMillis + 840_000L)
        record = walk((4..8).toList(), offsetSeconds = 840.0, continuing = record)
        assertThat(record.coverage.ranges).hasSize(1)

        val seed = checkNotNull(RecordingSeed.carrying(record, along = profile))

        assertThat(seed.points.first().timestampEpochMillis).isEqualTo(startMillis)
        assertThat(isAt(seed.points[0], 0)).isTrue()
        assertThat(seed.points[1].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        assertThat(isAt(seed.points[1], 0)).isTrue()
        assertThat(seed.points[1].timestampEpochMillis - startMillis).isEqualTo(600_000L)
        assertThat(seed.points.last().timestampEpochMillis).isEqualTo(startMillis + 1_080_000L)
        val counted = replayed(seed.points)
        assertThat(counted.recordedDurationSeconds).isWithin(0.05).of(480.0)
        assertThat(counted.distanceMeters).isWithin(1.0).of(profile.distances[8])
    }

    @Test
    fun longOffTrailWaitKeepsCarriedPaceMovingWhileEndingAtLastMatch() {
        val base = walk((0..4).toList())
        val record = base.copy(lastMatchedAtEpochMillis = startMillis + 3L * 3_600_000L)

        val seed = checkNotNull(RecordingSeed.carrying(record, along = profile))
        val counted = replayed(seed.points)
        assertThat(counted.distanceMeters).isWithin(1.0).of(profile.distances[4])
        assertThat(counted.isStationary).isFalse()
        assertThat(seed.points.last().timestampEpochMillis).isEqualTo(startMillis + 3L * 3_600_000L)
    }

    @Test
    fun unmatchedSingleMatchAndZeroDurationReturnNull() {
        val unmatched = TrailWalkRecord(
            hikeId = "empty",
            startedAtEpochMillis = startMillis,
            routeDistanceMeters = profile.totalDistanceMeters
        )
        assertThat(RecordingSeed.carrying(unmatched, along = profile)).isNull()

        val oneMatch = walk(listOf(3))
        assertThat(RecordingSeed.carrying(oneMatch, along = profile)).isNull()

        val zeroDuration = TrailWalkRecord(
            hikeId = "instant",
            startedAtEpochMillis = startMillis,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(200.0),
            lastMatchedAtEpochMillis = startMillis,
            routeDistanceMeters = profile.totalDistanceMeters
        )
        assertThat(RecordingSeed.carrying(zeroDuration, along = profile)).isNull()
    }

    @Test
    fun tightLoopIsCarriedInFullWithoutTriggeringStationary() {
        val cairn = loopProfile(radiusMeters = 5.0)
        var walk = TrailWalkRecord(
            hikeId = "cairn",
            startedAtEpochMillis = startMillis,
            routeDistanceMeters = cairn.totalDistanceMeters
        )
        for (d in cairn.distances) {
            walk = walk.copy(coverage = walk.coverage.withRecordedMatch(d))
        }
        walk = walk.copy(lastMatchedAtEpochMillis = startMillis + 300_000L)

        val cairnSeed = checkNotNull(RecordingSeed.carrying(walk, along = cairn))
        val cairnLive = replayed(cairnSeed.points)
        assertThat(cairnLive.distanceMeters).isWithin(0.5).of(walk.coverage.walkedMeters)
        assertThat(cairnLive.isStationary).isFalse()

        val cairnSaved = RecordingPreparation.prepare(
            points = cairnSeed.points,
            startedAtEpochMillis = cairnSeed.startedAtEpochMillis
        ) as RecordingPreparationResult.Success
        assertThat(cairnSaved.prepared.distanceMeters).isWithin(0.5).of(walk.coverage.walkedMeters)
    }

    @Test
    fun carriedMovingTimeIsKeptWhileSubsequentStationaryJitterIsRetracted() {
        val straight = RouteProfile.from(
            (0..120).map { step ->
                RouteCoordinate(47.0 + step * 5.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE, 12.0)
            }
        )
        var slowWalk = TrailWalkRecord(
            hikeId = "slow",
            startedAtEpochMillis = startMillis,
            routeDistanceMeters = straight.totalDistanceMeters
        )
        for (d in straight.distances) {
            slowWalk = slowWalk.copy(coverage = slowWalk.coverage.withRecordedMatch(d))
        }
        val walkingSeconds = straight.totalDistanceMeters / RecordingSeed.SLOWEST_WALKING_SPEED_MPS
        slowWalk = slowWalk.copy(lastMatchedAtEpochMillis = startMillis + (4.0 * walkingSeconds * 1_000.0).toLong())
        val slowSeed = checkNotNull(RecordingSeed.carrying(slowWalk, along = straight))
        val slowLive = replayed(slowSeed.points)
        val slowSaved = RecordingPreparation.prepare(
            points = slowSeed.points,
            startedAtEpochMillis = slowSeed.startedAtEpochMillis
        ) as RecordingPreparationResult.Success
        val stats = HikeRouteStatistics.from(slowSaved.prepared.distanceMeters, slowSaved.prepared.route)
        assertThat(slowLive.movingSeconds).isAtLeast(walkingSeconds * 0.95)
        val savedMovingSeconds = checkNotNull(stats.movingDurationSeconds)
        assertThat(savedMovingSeconds).isAtLeast(walkingSeconds * 0.95)
        assertThat(savedMovingSeconds).isAtMost(walkingSeconds + 0.05)

        val carried = (0..10).map { step ->
            RecordingPoint(
                latitude = 47.63 + (step * 20.0) / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                longitude = 12.86,
                timestampEpochMillis = startMillis + step * 20_000L,
                horizontalAccuracyMeters = 8.0,
                flags = if (step == 0) RecordingPointFlags.NONE else RecordingPointFlags.CARRIED
            )
        }
        val standing = (1..60).map { step ->
            RecordingPoint(
                latitude = 47.63 + (200.0 + ((step % 3) - 1) * 3.0) / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                longitude = 12.86,
                timestampEpochMillis = startMillis + 200_000L + step * 10_000L,
                horizontalAccuracyMeters = 8.0
            )
        }
        val combined = replayed(carried + standing)
        assertThat(combined.isStationary).isTrue()
        assertThat(combined.distanceMeters).isAtLeast(199.5)
        assertThat(combined.distanceMeters).isLessThan(205.0)
    }

    @Test
    fun matchedPointsBetweenCarriedPointsStayCarriedWhileMixedLegDoesNot() {
        val first = RecordingPoint(47.6300, 12.86, startMillis, 8.0, flags = RecordingPointFlags.CARRIED)
        val second = RecordingPoint(
            latitude = 47.63 + 40.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
            longitude = 12.86,
            timestampEpochMillis = startMillis + 40_000L,
            horizontalAccuracyMeters = 8.0,
            flags = RecordingPointFlags.CARRIED
        )
        val liveFix = RecordingPoint(
            latitude = 47.63 + 80.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
            longitude = 12.86,
            timestampEpochMillis = startMillis + 80_000L,
            horizontalAccuracyMeters = 8.0
        )
        fun bend(metersNorth: Double) = GeoCoordinate(
            latitude = 47.63 + metersNorth / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
            longitude = 12.8601
        )
        val carriedLeg = TrailMatcher.recordingPoints(listOf(bend(10.0), bend(30.0)), first, second)
        val mixedLeg = TrailMatcher.recordingPoints(listOf(bend(50.0), bend(70.0)), second, liveFix)
        assertThat(carriedLeg).hasSize(4)
        assertThat(carriedLeg.all { it.hasFlag(RecordingPointFlags.CARRIED) }).isTrue()
        assertThat(mixedLeg).hasSize(4)
        assertThat(mixedLeg.drop(1).all { !it.hasFlag(RecordingPointFlags.CARRIED) }).isTrue()
    }

    private fun loopProfile(radiusMeters: Double): RouteProfile {
        val cosLat = cos(47.0 * PI / 180.0)
        return RouteProfile.from(
            (0..90).map { step ->
                val angle = step.toDouble() / 90.0 * 2.0 * PI
                RouteCoordinate(
                    latitude = 47.0 + radiusMeters * sin(angle) / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                    longitude = 12.0 + radiusMeters * cos(angle) / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat)
                )
            }
        )
    }
}
