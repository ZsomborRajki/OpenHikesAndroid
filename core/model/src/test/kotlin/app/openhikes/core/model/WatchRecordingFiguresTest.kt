package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The climb and the average speed of a walk recorded on the watch: the numbers the phone has of the
 * same hike once it is saved there, and none while there is nothing to say them from.
 */
class WatchRecordingFiguresTest {
    private val startMillis = 1_767_225_600_000L
    private val entries = mutableListOf<WatchJournalEntry>(WatchJournalEntry.Began("walk-1", startMillis, null))
    private val session = WatchRecordingSession.begin(entries.first() as WatchJournalEntry.Began)

    private fun apply(entry: WatchJournalEntry) {
        assertThat(session.apply(entry)).isTrue()
        entries += entry
    }

    /** A fix every five seconds, seven meters on, which the walk keeps. */
    private fun walk(fixes: IntRange, elevationMeters: (Int) -> Double?, verticalAccuracyMeters: Double? = 4.0) {
        for (count in fixes) {
            val at = startMillis + count * 5_000L
            val fix = LocationFix(
                latitude = 47.0 + count * 7.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                longitude = 19.0,
                timestampEpochMillis = at,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = elevationMeters(count),
                verticalAccuracyMeters = verticalAccuracyMeters
            )
            apply(WatchJournalEntry.Point(checkNotNull(session.admit(fix, at))))
        }
    }

    private fun pauseAfter(count: Int) = apply(checkNotNull(session.pauseEntry(startMillis + count * 5_000L + 1_000L)))

    private fun resumeBefore(count: Int) =
        apply(checkNotNull(session.resumeEntry(startMillis + count * 5_000L - 1_000L)))

    /** The walk as the phone saves it. */
    private fun saved(): PreparedRecording {
        val walk = session.finish(session.lastRecordedAtEpochMillis)
        val result = RecordingPreparation.prepare(walk.points, walk.startedAtEpochMillis)
        return (result as RecordingPreparationResult.Success).prepared
    }

    @Test
    fun theFiguresAreThoseOfTheHikeSavedOnThePhoneAndOfTheReplayedJournal() {
        // Up a meter a fix with a dip of two now and then, then 200 m higher after a pause, and down.
        walk(1..40, elevationMeters = { 500.0 + it - if (it % 6 == 0) 2.0 else 0.0 })
        pauseAfter(40)
        resumeBefore(400)
        walk(400..430, elevationMeters = { 740.0 - (it - 400) + if (it % 6 == 0) 2.0 else 0.0 })
        walk(431..450, elevationMeters = { 710.0 + (it - 430) })

        // 39 up before the pause, and 20 at the end: neither the dips nor the 200 across the pause.
        assertThat(session.climbMeters).isWithin(1e-9).of(59.0)
        // 39 and 50 steps of seven meters in five seconds each: the pause is no part of it.
        assertThat(session.averageSpeedMps).isWithin(0.005).of(1.4)

        val saved = saved()
        assertThat(session.climbMeters).isEqualTo(saved.elevationGainMeters)
        assertThat(session.averageSpeedMps).isEqualTo(saved.distanceMeters / saved.recordedSeconds)

        val replayed = checkNotNull(WatchRecordingSession.replay(entries))
        assertThat(replayed.climbMeters).isEqualTo(session.climbMeters)
        assertThat(replayed.averageSpeedMps).isEqualTo(session.averageSpeedMps)
    }

    @Test
    fun withoutHeightsToTrustThereIsNoClimbRatherThanNone() {
        assertThat(session.climbMeters).isNull()
        walk(1..5, elevationMeters = { null })
        walk(6..10, elevationMeters = { 500.0 + 10 * it }, verticalAccuracyMeters = 40.0)
        assertThat(session.climbMeters).isNull()

        // The first height compares with nothing.
        walk(11..11, elevationMeters = { 500.0 })
        assertThat(session.climbMeters).isNull()
        walk(12..12, elevationMeters = { 501.0 })
        assertThat(session.climbMeters).isEqualTo(1.0)
    }

    @Test
    fun aLevelWalkThatHasHeightsClimbedNothing() {
        walk(1..20, elevationMeters = { 112.0 })

        assertThat(session.climbMeters).isEqualTo(0.0)
    }

    @Test
    fun heightsThatAreAllExactlyZeroAreNoneAsInTheSavedHike() {
        walk(1..20, elevationMeters = { 0.0 })

        assertThat(session.climbMeters).isNull()
        assertThat(saved().elevationGainMeters).isNull()

        // One height that is not: the hike is at the sea.
        walk(21..21, elevationMeters = { 2.0 })
        assertThat(session.climbMeters).isEqualTo(2.0)
        assertThat(saved().elevationGainMeters).isEqualTo(2.0)
    }

    @Test
    fun thereIsNoAverageSpeedInTheFirstMinuteRecordedWhichAPauseDoesNotCountTowards() {
        assertThat(session.averageSpeedMps).isNull()
        walk(1..12, elevationMeters = { 500.0 })
        assertThat(session.averageSpeedMps).isNull()
        pauseAfter(12)
        resumeBefore(100)
        walk(100..100, elevationMeters = { 500.0 })
        // 55 seconds on foot, though the hike began eight minutes ago.
        assertThat(session.averageSpeedMps).isNull()

        walk(101..101, elevationMeters = { 500.0 })

        assertThat(session.averageSpeedMps).isWithin(0.005).of(1.4)
    }
}
