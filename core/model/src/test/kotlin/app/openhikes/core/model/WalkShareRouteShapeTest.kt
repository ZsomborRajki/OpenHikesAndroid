package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareRouteShapeTest {
    private val tall = listOf(
        GeoCoordinate(latitude = 0.0, longitude = 0.0),
        GeoCoordinate(latitude = 0.02, longitude = 0.01)
    )

    @Test
    fun longerSideSpansUnitSquareAndShorterKeepsAspectRatio() {
        val shape = WalkShareRouteShape.fit(trail = tall, walked = emptyList())
        val line = shape.trail.single()
        val start = line.first()
        val end = line.last()

        assertThat(start.y - end.y).isWithin(1e-9).of(1.0)
        assertThat(end.x - start.x).isWithin(1e-6).of(0.5)
    }

    @Test
    fun northIsUpAndNarrowSideIsCentered() {
        val shape = WalkShareRouteShape.fit(trail = tall, walked = emptyList())
        val line = shape.trail.single()
        val south = line.first()
        val north = line.last()

        assertThat(north.y).isLessThan(south.y)
        assertThat((south.x + north.x) / 2.0).isWithin(1e-9).of(0.5)
    }

    @Test
    fun walkedStretchSharesTrailFrame() {
        val middle = GeoCoordinate(latitude = 0.01, longitude = 0.005)
        val shape = WalkShareRouteShape.fit(trail = tall, walked = listOf(listOf(tall.first(), middle)))
        val stretchEnd = shape.walked.single().last()

        assertThat(stretchEnd.x).isWithin(1e-9).of(0.5)
        assertThat(stretchEnd.y).isWithin(1e-9).of(0.5)
    }

    @Test
    fun antimeridianTrailDrawsIdenticallyToGreenwichBothDirections() {
        for (reversed in listOf(false, true)) {
            fun drawn(west: Double): WalkShareRouteShape {
                val u = letterU(west)
                val ordered = if (reversed) u.reversed() else u
                val bottom = ordered.subList(1, 3)
                return WalkShareRouteShape.fit(trail = ordered, walked = listOf(bottom))
            }

            val greenwich = drawn(0.0)
            val dateLine = drawn(179.99)

            assertThat(greenwich.trail).hasSize(1)
            assertThat(dateLine.trail).hasSize(1)
            assertPointsClose(dateLine.trail.single(), greenwich.trail.single())
            assertThat(dateLine.walked).hasSize(1)
            assertPointsClose(dateLine.walked.single(), greenwich.walked.single())
        }
    }

    @Test
    fun thinningDropsCloseInteriorPointsWhileKeepingEndpoints() {
        val points = (0..100).map { WalkSharePoint(x = it * 0.0001, y = 0.0) } + WalkSharePoint(x = 1.0, y = 1.0)
        val thinned = WalkShareRouteShape.thin(points)

        assertThat(thinned.size).isLessThan(points.size)
        assertThat(thinned.first()).isEqualTo(points.first())
        assertThat(thinned.last()).isEqualTo(points.last())
    }

    @Test
    fun emptyAndStationaryDegenerateTrailsAreHandled() {
        assertThat(WalkShareRouteShape.fit(trail = emptyList(), walked = emptyList()))
            .isEqualTo(WalkShareRouteShape.Empty)

        val still = GeoCoordinate(latitude = 47.0, longitude = 12.0)
        val shape = WalkShareRouteShape.fit(trail = listOf(still, still), walked = emptyList())
        assertThat(shape.trail.single().first()).isEqualTo(WalkSharePoint(x = 0.5, y = 0.5))
    }

    @Test
    fun pausedRunsSplitIntoSeparateLinesSharingOneFrameAndExcludeLoneFixes() {
        val side = 0.02
        val west = listOf(
            RouteCoordinate(0.0, 0.0),
            RouteCoordinate(side / 2.0, 0.0),
            RouteCoordinate(side, 0.0)
        )
        val loneFix = RouteCoordinate(side / 2.0, 1.0, boundary = RouteBoundary.PAUSED)
        val east = listOf(
            RouteCoordinate(0.0, side, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(side / 2.0, side),
            RouteCoordinate(side, side)
        )
        val route = west + loneFix + east
        val profile = RouteProfile.from(route)
        val walk = HikeWalk(
            id = "w-paused",
            hikeId = HikeId("h-paused"),
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1_800_000L,
            distanceMeters = profile.totalDistanceMeters,
            durationSeconds = 1_800.0,
            coveredIntervals = listOf(0.0, profile.totalDistanceMeters),
            furthestDistanceMeters = profile.totalDistanceMeters,
            routeDistanceMeters = profile.totalDistanceMeters,
            endReason = TrailWalkEndReason.REACHED_END
        )

        val shape = WalkShareRouteShape.fromProfile(profile = profile, walk = walk, trailMatchesWalk = true)

        assertThat(shape.trail).hasSize(2)
        for (point in shape.trail[0]) {
            assertThat(point.x).isWithin(1e-6).of(0.0)
        }
        for (point in shape.trail[1]) {
            assertThat(point.x).isWithin(1e-6).of(1.0)
        }
        for (line in shape.trail) {
            assertThat(line.first().y).isWithin(1e-6).of(1.0)
            assertThat(line.last().y).isWithin(1e-6).of(0.0)
        }
        assertThat(shape.walked).hasSize(2)
        for (point in shape.walked[0]) {
            assertThat(point.x).isWithin(1e-6).of(0.0)
        }
        for (point in shape.walked[1]) {
            assertThat(point.x).isWithin(1e-6).of(1.0)
        }
    }

    @Test
    fun mismatchedTrailOmitsWalkedStretches() {
        val route = listOf(
            RouteCoordinate(0.0, 0.0),
            RouteCoordinate(0.01, 0.0),
            RouteCoordinate(0.02, 0.0)
        )
        val profile = RouteProfile.from(route)
        val walk = HikeWalk(
            id = "w-stale",
            hikeId = HikeId("h-stale"),
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1_800_000L,
            distanceMeters = profile.totalDistanceMeters,
            durationSeconds = 1_800.0,
            coveredIntervals = listOf(0.0, profile.totalDistanceMeters),
            furthestDistanceMeters = profile.totalDistanceMeters,
            routeDistanceMeters = profile.totalDistanceMeters,
            endReason = TrailWalkEndReason.ENDED
        )

        val shape = WalkShareRouteShape.fromProfile(profile = profile, walk = walk, trailMatchesWalk = false)

        assertThat(shape.trail).hasSize(1)
        assertThat(shape.walked).isEmpty()
    }

    private fun letterU(west: Double): List<GeoCoordinate> = listOf(
        0.0 to 0.01,
        0.0 to 0.0,
        0.02 to 0.0,
        0.02 to 0.01
    ).map { (east, north) ->
        GeoCoordinate(
            latitude = -16.8 + north,
            longitude = RouteGeometry.normalizedLongitude(west + east)
        )
    }

    private fun assertPointsClose(actual: List<WalkSharePoint>, expected: List<WalkSharePoint>) {
        assertThat(actual).hasSize(expected.size)
        for (index in actual.indices) {
            assertThat(actual[index].x).isWithin(1e-9).of(expected[index].x)
            assertThat(actual[index].y).isWithin(1e-9).of(expected[index].y)
        }
    }
}
