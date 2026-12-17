package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchTrailFollowerTest {
    /** A 2 km trail due north, sent as two points, with the hike's own length 10% longer. */
    private val trail = WatchTrail(
        hikeId = "hike",
        title = "Ridge",
        points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)),
        pauseIndices = emptyList(),
        junctions = listOf(TrailJunction(1_000.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)),
        lengthMeters = 2_200.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 0L
    )

    private var now = 1_000_000L

    private fun fixAt(metersNorth: Double, metersEast: Double = 0.0, accuracy: Double = 5.0): LocationFix {
        now += 10_000L
        return LocationFix(
            latitude = 46.0 + metersNorth / METERS_PER_DEGREE,
            longitude = 8.0 + metersEast / (METERS_PER_DEGREE * 0.6947),
            timestampEpochMillis = now,
            horizontalAccuracyMeters = accuracy,
            courseDegrees = 0.0,
            speedMps = 1.4
        )
    }

    private fun WatchTrailFollower.walk(from: Double, to: Double, warnings: Boolean = true): List<JunctionCue> {
        val cues = mutableListOf<JunctionCue>()
        var at = from
        while (at <= to) {
            onFix(fixAt(at), now, warnings)?.let(cues::add)
            at += 10.0
        }
        return cues
    }

    @Test
    fun walkingAlongTheLineReportsWhatIsLeftOnTheHikesScale() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        assertThat(follower.reading.isOnTrail).isNull()
        assertThat(follower.reading.metersLeft).isEqualTo(2_200.0)

        follower.walk(0.0, 500.0)

        assertThat(follower.reading.isOnTrail).isTrue()
        assertThat(follower.reading.metersLeft).isWithin(5.0).of(1_500.0 * 1.1)
        assertThat(follower.reading.coveredFraction).isWithin(0.01).of(0.25)
        assertThat(follower.reading.nextJunction?.maneuver).isEqualTo(JunctionManeuver.TURN_LEFT)
        assertThat(follower.reading.nextJunction!!.metersAhead).isWithin(5.0).of(500.0 * 1.1)
    }

    @Test
    fun aJunctionIsWarnedAheadAndAtItOnceEach() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        val cues = follower.walk(0.0, 1_100.0)

        assertThat(cues.map { it.isImminent }).containsExactly(false, true).inOrder()
        assertThat(cues.map { it.maneuver }).containsExactly(JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_LEFT)
    }

    @Test
    fun withWarningsOffNothingTaps() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        assertThat(follower.walk(0.0, 1_100.0, warnings = false)).isEmpty()
    }

    @Test
    fun aFixFarOffTheLineIsOffTrailAndShowsNoJunction() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 300.0)

        follower.onFix(fixAt(310.0, metersEast = 120.0), now, junctionWarningsEnabled = true)

        assertThat(follower.reading.isOnTrail).isFalse()
        assertThat(follower.reading.nextJunction).isNull()
    }

    @Test
    fun aFixThePhoneWouldRefuseChangesNothing() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)
        follower.walk(0.0, 300.0)
        val before = follower.reading

        follower.onFix(fixAt(800.0, accuracy = 120.0), now, junctionWarningsEnabled = true)
        val stale = fixAt(900.0)
        follower.onFix(stale, now + 120_000L, junctionWarningsEnabled = true)

        assertThat(follower.reading).isEqualTo(before)
    }

    @Test
    fun walkingTheWholeLineReachesTheEnd() {
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = now)

        follower.walk(0.0, 2_000.0)

        assertThat(follower.reading.hasReachedEnd).isTrue()
        assertThat(follower.reading.metersLeft).isEqualTo(0.0)
    }

    @Test
    fun aPausedLegIsNeverTrail() {
        val paused = trail.copy(
            points = listOf(
                GeoCoordinate(46.0, 8.0),
                GeoCoordinate(46.0 + 500.0 / METERS_PER_DEGREE, 8.0),
                GeoCoordinate(46.0 + 1_500.0 / METERS_PER_DEGREE, 8.0),
                GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)
            ),
            pauseIndices = listOf(2),
            junctions = emptyList()
        )
        val follower = WatchTrailFollower(paused, startedAtEpochMillis = now)

        follower.onFix(fixAt(1_000.0), now, junctionWarningsEnabled = true)

        assertThat(follower.reading.isOnTrail).isFalse()
        assertThat(follower.profile.totalDistanceMeters).isWithin(1.0).of(1_000.0)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_195.08
    }
}
