package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailWidgetDirectionTest {
    @Test
    fun theMatchChoosesTheCorrectLegOfAnOutAndBackAtTheSameCoordinate() {
        val route = listOf(point(0.0, 0.0), point(0.0, 0.01), point(0.0, 0.0))
        val profile = RouteProfile.from(route)
        val outbound = glyph(snapshot(route, profile.totalDistanceMeters / 4))
        val inbound = glyph(snapshot(route, profile.totalDistanceMeters * 3 / 4))
        val dot = checkNotNull(outbound.liveFixPoint)
        val turn = outbound.walkedRuns.single()[1]
        val outward = checkNotNull(outbound.directedRuns)
        val returning = checkNotNull(inbound.directedRuns)

        val returnDot = checkNotNull(inbound.liveFixPoint)
        assertThat(returnDot.x).isWithin(1e-8).of(dot.x)
        assertThat(returnDot.y).isWithin(1e-8).of(dot.y)
        assertThat(outward.behind.single()).containsExactly(outbound.start, dot).inOrder()
        assertThat(outward.ahead.single()).containsExactly(dot, turn, outbound.end).inOrder()
        assertThat(returning.behind.single()).containsExactly(inbound.start, turn, returnDot).inOrder()
        assertThat(returning.ahead.single()).containsExactly(returnDot, inbound.end).inOrder()
    }

    @Test
    fun aSelfCrossingUsesTheMatchedPassThroughTheCrossing() {
        val route = listOf(point(-0.01, -0.01), point(0.01, 0.01), point(0.01, -0.01), point(-0.01, 0.01))
        val profile = RouteProfile.from(route)
        val first = glyph(snapshot(route, profile.distances[1] / 2))
        val second = glyph(snapshot(route, (profile.distances[2] + profile.distances[3]) / 2))

        assertThat(second.liveFixPoint?.x).isWithin(1e-8).of(checkNotNull(first.liveFixPoint).x)
        assertThat(second.liveFixPoint?.y).isWithin(1e-8).of(checkNotNull(first.liveFixPoint).y)
        assertThat(checkNotNull(first.directedRuns).behind.single()).hasSize(2)
        assertThat(checkNotNull(second.directedRuns).behind.single()).hasSize(4)
    }

    @Test
    fun reversingAroundAClosedLoopSwapsTheTwoStretchesWithoutChangingCoverage() {
        val origin = point(0.0, 0.0)
        val route = listOf(origin, point(0.0, 0.01), point(0.01, 0.01), origin)
        val position = RouteProfile.from(route).distances[1]
        val forward = snapshot(route, position)
        val reverse = snapshot(route, position, TrailWalkDirection.TOWARDS_START)
        val forwardGlyph = glyph(forward)
        val forwardRuns = checkNotNull(forwardGlyph.directedRuns)
        val reverseRuns = checkNotNull(glyph(reverse).directedRuns)

        assertThat(forwardGlyph.start).isEqualTo(forwardGlyph.end)
        assertThat(forwardRuns.behind).isEqualTo(reverseRuns.ahead)
        assertThat(forwardRuns.ahead).isEqualTo(reverseRuns.behind)
        assertThat(forward.progressFraction).isEqualTo(reverse.progressFraction)
    }

    @Test
    fun aPauseHasNoDistanceAndNeitherStrokeCrossesIt() {
        val route = listOf(
            point(0.0, 0.0),
            point(0.0, 0.01),
            point(0.5, 0.5).copy(boundary = RouteBoundary.PAUSED),
            point(0.5, 0.51)
        )
        val profile = RouteProfile.from(route)
        val pausedAt = profile.distances[1]
        val snapshot = snapshot(route, pausedAt)
        val shape = glyph(snapshot)
        val split = checkNotNull(shape.directedRuns)

        assertThat(snapshot.polylineDistancesMeters).containsExactly(0.0, pausedAt, pausedAt, profile.distances[3])
        assertThat(split.behind.single()).isEqualTo(shape.walkedRuns.first())
        assertThat(split.ahead.single()).isEqualTo(shape.walkedRuns.last())
        assertThat(shape.pausedStretches.single()).containsExactly(
            split.behind.single().last(),
            split.ahead.single().first()
        ).inOrder()
    }

    @Test
    fun aMatchOnAnOmittedBendStillJoinsBothWidthsAtTheDot() {
        val route = (0..400).map { index ->
            point(if (index == 1) 0.01 else 0.0, index * 0.0001)
        }
        val position = RouteProfile.from(route).distances[1]
        val snapshot = snapshot(route, position)
        val shape = glyph(snapshot)
        val split = checkNotNull(shape.directedRuns)

        assertThat(snapshot.polyline).doesNotContain(route[1].coordinate)
        assertThat(split.behind.single().last()).isEqualTo(shape.liveFixPoint)
        assertThat(split.ahead.single().first()).isEqualTo(shape.liveFixPoint)
    }

    @Test
    fun aMatchWithCoverageButWithNoDirectionDoesNotSplitTheLine() {
        val route = listOf(point(0.0, 0.0), point(0.0, 0.01))
        val snapshot = snapshot(route, position = 300.0, direction = null)
        val shape = glyph(snapshot)

        assertThat(snapshot.progressFraction).isEqualTo(0.45)
        assertThat(shape.liveFixPoint).isNotNull()
        assertThat(shape.walkedRuns).hasSize(1)
        assertThat(shape.directedRuns).isNull()
    }

    private fun point(latitude: Double, longitude: Double) = RouteCoordinate(latitude, longitude)

    private fun snapshot(
        route: List<RouteCoordinate>,
        position: Double,
        direction: TrailWalkDirection? = TrailWalkDirection.TOWARDS_END
    ): SharedTrailSnapshot {
        val profile = RouteProfile.from(route)
        return SharedTrailSnapshot.fromHike(
            hike = Hike(HikeId("trail"), "Trail", distanceMeters = 0.0, dateEpochMillis = 0L, route = route),
            updatedAtEpochMillis = 0L,
            profile = profile,
            liveFix = SharedTrailSnapshot.LiveFix(checkNotNull(profile.coordinateAt(position)), position, 0.0, 0L),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.45,
                furthestDistanceMeters = position,
                activeSeconds = 120.0,
                startedAtEpochMillis = 0L,
                direction = direction
            )
        )
    }

    private fun glyph(trail: SharedTrailSnapshot): ProjectedTrailGlyph = checkNotNull(
        TrailWidgetProjection.project(
            polyline = trail.polyline,
            pauseIndices = trail.pauseIndices,
            liveFix = trail.liveFix?.coordinate,
            widthPx = 200.0,
            heightPx = 200.0,
            insetPx = 10.0,
            position = trail.widgetPosition
        )
    )
}
