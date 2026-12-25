package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchFollowPositionTest {
    private val position = WatchFollowPosition(
        coordinate = GeoCoordinate(46.0, 8.0),
        courseDegrees = null,
        fixEpochMillis = 1_781_518_200_000L,
        takenAtMillis = TAKEN_AT,
        nearestOnTrail = GeoCoordinate(46.0, 8.0),
        offTrailMeters = 0.0
    )

    /** To the millisecond, so that a screen waiting for it finds it stale when its wait is over. */
    @Test
    fun aPositionIsTheHikersForThirtySecondsAndStaleAfterThem() {
        assertThat(position.isStaleAt(TAKEN_AT)).isFalse()
        assertThat(position.isStaleAt(TAKEN_AT + 30_000L)).isFalse()
        assertThat(position.isStaleAt(TAKEN_AT + 30_001L)).isTrue()

        val left = position.millisUntilStale(TAKEN_AT + 12_000L)
        assertThat(position.isStaleAt(TAKEN_AT + 12_000L + left - 1L)).isFalse()
        assertThat(position.isStaleAt(TAKEN_AT + 12_000L + left)).isTrue()
        assertThat(position.millisUntilStale(TAKEN_AT + 600_000L)).isEqualTo(0L)
    }

    /** The follow takes no fix that would be stale at once. */
    @Test
    fun theOldestFixTheFollowTakesIsNotStaleYet() {
        val trail = WatchTrail(
            hikeId = "hike",
            title = "Ridge",
            points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.01, 8.0)),
            pauseIndices = emptyList(),
            junctions = emptyList(),
            lengthMeters = 1_112.0,
            toleranceMeters = 2.0,
            sentAtEpochMillis = 0L
        )
        val follower = WatchTrailFollower(trail, startedAtEpochMillis = 0L)
        val fix = LocationFix(46.0, 8.0, timestampEpochMillis = TAKEN_AT, horizontalAccuracyMeters = 5.0)

        follower.onFix(fix, nowEpochMillis = TAKEN_AT + 30_001L, junctionWarningsEnabled = false)
        assertThat(follower.position).isNull()

        follower.onFix(fix, nowEpochMillis = TAKEN_AT + 30_000L, junctionWarningsEnabled = false)
        assertThat(checkNotNull(follower.position).isStaleAt(TAKEN_AT + 30_000L)).isFalse()
    }

    private companion object {
        const val TAKEN_AT = 5_000_000L
    }
}
