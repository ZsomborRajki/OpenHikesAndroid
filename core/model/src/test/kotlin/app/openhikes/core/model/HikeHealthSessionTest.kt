package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeHealthSessionTest {
    @Test
    fun runsFromStartToStopAndPausesEveryStretchTheLineWasNotRecording() {
        val hike = hike(
            route = listOf(
                point(at = 10_000L, latitude = 47.0000),
                point(at = 70_000L, latitude = 47.0010),
                point(at = 670_000L, latitude = 47.0020, boundary = RouteBoundary.PAUSED),
                point(at = 730_000L, latitude = 47.0030)
            ),
            distanceMeters = 345.0
        )
        val walk = recordedWalk(startedAt = 0L, endedAt = 790_000L)

        val session = HikeHealthSession.of(hike, walk, climbMeters = 42.0)!!

        assertThat(session.hikeId).isEqualTo(hike.id)
        assertThat(session.startedAtEpochMillis).isEqualTo(0L)
        assertThat(session.endedAtEpochMillis).isEqualTo(790_000L)
        assertThat(session.pauses).containsExactly(
            HealthSessionPause(0L, 10_000L),
            HealthSessionPause(70_000L, 670_000L),
            HealthSessionPause(730_000L, 790_000L)
        ).inOrder()
        assertThat(session.activeMillis).isEqualTo(120_000L)
        assertThat(session.distanceMeters).isEqualTo(345.0)
        assertThat(session.elevationGainMeters).isEqualTo(42.0)
        assertThat(session.route.map { it.epochMillis })
            .containsExactly(10_000L, 70_000L, 670_000L, 730_000L).inOrder()
        assertThat(session.route.first().altitudeMeters).isEqualTo(540.0)
    }

    @Test
    fun endsJustAfterTheLastPointSoEveryRoutePointFallsInsideTheSession() {
        val hike = hike(route = listOf(point(at = 1_000L), point(at = 61_000L, latitude = 47.001)))

        val session = HikeHealthSession.of(hike, recordedWalk = null, climbMeters = null)!!

        assertThat(session.startedAtEpochMillis).isEqualTo(1_000L)
        assertThat(session.endedAtEpochMillis).isEqualTo(61_001L)
        assertThat(session.pauses).isEmpty()
        assertThat(session.route.last().epochMillis).isLessThan(session.endedAtEpochMillis)
        assertThat(session.elevationGainMeters).isNull()
    }

    @Test
    fun widensTheRecordedWalkToALineThatRunsPastIt() {
        val hike = hike(route = listOf(point(at = 5_000L), point(at = 95_000L, latitude = 47.001)))
        val walk = recordedWalk(startedAt = 10_000L, endedAt = 90_000L)

        val session = HikeHealthSession.of(hike, walk, climbMeters = 3.0)!!

        assertThat(session.startedAtEpochMillis).isEqualTo(5_000L)
        assertThat(session.endedAtEpochMillis).isEqualTo(95_001L)
    }

    @Test
    fun leavesOutUntimedAndRepeatedPointsAndPausesShorterThanASecond() {
        val hike = hike(
            route = listOf(
                point(at = 0L),
                point(at = null, latitude = 47.0005),
                point(at = 0L, latitude = 47.0006),
                point(at = 30_000L, latitude = 47.001),
                point(at = 30_400L, latitude = 47.002, boundary = RouteBoundary.PAUSED),
                point(at = 60_000L, latitude = 47.003)
            )
        )

        val session = HikeHealthSession.of(hike, recordedWalk = null, climbMeters = Double.NaN)!!

        assertThat(session.route.map { it.epochMillis }).containsExactly(0L, 30_000L, 30_400L, 60_000L).inOrder()
        assertThat(session.pauses).isEmpty()
        assertThat(session.elevationGainMeters).isNull()
    }

    @Test
    fun aHikeStillRecordingOrALineWithNoClockIsNoSession() {
        val recording = hike(route = listOf(point(at = 0L), point(at = 1_000L)), isRecording = true)
        val untimed = hike(route = listOf(point(at = null), point(at = null, latitude = 47.001)))

        assertThat(HikeHealthSession.of(recording, recordedWalk = null, climbMeters = null)).isNull()
        assertThat(HikeHealthSession.of(untimed, recordedWalk = null, climbMeters = null)).isNull()
    }

    private fun hike(route: List<RouteCoordinate>, distanceMeters: Double = 100.0, isRecording: Boolean = false) = Hike(
        id = HikeId("hike-1"),
        title = "Morning hike",
        distanceMeters = distanceMeters,
        dateEpochMillis = 0L,
        isRecording = isRecording,
        route = route
    )

    private fun recordedWalk(startedAt: Long, endedAt: Long) = HikeWalk(
        id = "walk-1",
        hikeId = HikeId("hike-1"),
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = endedAt,
        distanceMeters = 100.0,
        durationSeconds = 60.0,
        endReason = TrailWalkEndReason.RECORDED
    )

    private fun point(at: Long?, latitude: Double = 47.0, boundary: RouteBoundary? = null) = RouteCoordinate(
        latitude = latitude,
        longitude = 12.0,
        elevationMeters = 540.0,
        timestampEpochMillis = at,
        boundary = boundary
    )
}
