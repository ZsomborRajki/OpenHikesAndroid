package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchGlanceAskTest {
    private val recording = WatchGlance.Recording(
        isOnPhone = false,
        phase = WatchGlancePhase.RECORDING,
        elapsedMillis = 60 * MINUTE,
        distanceMeters = 5_000.0,
        distanceUnit = DistanceUnit.METRIC,
        validForMillis = WatchGlance.UNDER_WAY_VALID_MILLIS
    )
    private val paused = recording.copy(
        phase = WatchGlancePhase.PAUSED,
        validForMillis = WatchGlance.PAUSED_VALID_MILLIS
    )
    private val following = WatchGlance.Following("ridge", 3_000.0, 0.4, DistanceUnit.METRIC)
    private val waiting = WatchGlance.Waiting(isUnsaved = false, distanceMeters = 5_000.0)

    private fun WatchGlance.next(next: WatchGlance, after: Long, wallMovedBy: Long = 0L): Long? =
        WatchGlanceAsk(this, atMonotonicMillis = 1_000L, wallAheadMillis = 7_000L)
            .millisUntilNext(next, 1_000L + after, 7_000L + wallMovedBy)

    private fun WatchGlance.Recording.later(after: Long, meters: Double = 0.0) =
        copy(elapsedMillis = elapsedMillis + after, distanceMeters = distanceMeters + meters)

    @Test
    fun everyChangeOfStateGoesAtOnce() {
        val states = listOf(
            WatchGlance.Idle,
            recording,
            recording.copy(isOnPhone = true),
            recording.copy(distanceUnit = DistanceUnit.IMPERIAL),
            paused,
            paused.copy(phase = WatchGlancePhase.AUTO_PAUSED),
            following,
            following.copy(hikeId = "lake"),
            waiting,
            waiting.copy(isUnsaved = true)
        )
        for (shown in states) {
            for (next in states - shown) {
                assertWithMessage("$shown to $next").that(shown.next(next, after = 0L)).isEqualTo(0L)
            }
        }
    }

    @Test
    fun aDistanceThatMovedWaitsForFiveMinutesSinceTheLastRequest() {
        val after = 2 * MINUTE

        assertThat(recording.next(recording.later(after, meters = 250.0), after)).isEqualTo(3 * MINUTE)
        assertThat(recording.next(recording.later(9 * MINUTE, meters = 250.0), 9 * MINUTE)).isEqualTo(0L)
        assertThat(following.next(following.copy(metersLeft = 2_750.0), after)).isEqualTo(3 * MINUTE)
        // Less than that is not worth a request of its own; the next is the renewal.
        assertThat(recording.next(recording.later(after, meters = 249.0), after)).isEqualTo(10 * MINUTE)
    }

    @Test
    fun aHikeUnderWayIsRenewedWellBeforeItWouldEndOnTheFace() {
        assertThat(recording.next(recording, after = 0L)).isEqualTo(12 * MINUTE)
        assertThat(recording.next(recording.later(12 * MINUTE), after = 12 * MINUTE)).isEqualTo(0L)
        assertThat(following.next(following, after = 0L)).isEqualTo(12 * MINUTE)
        assertThat(paused.next(paused, after = 60 * MINUTE)).isEqualTo(84 * MINUTE)
    }

    /** The face lets go of a phone gone silent when the tile does; asking again would change nothing. */
    @Test
    fun aPhonesReadingIsRenewedByANewerReadingOnly() {
        val phone = recording.copy(isOnPhone = true, validForMillis = HeldPhoneRecording.EXPIRY_MILLIS)
        val after = WatchMirrorPublication.KEEPALIVE_MILLIS
        assertThat(phone.next(phone, after = 0L)).isNull()
        val sameReading = phone.later(after).copy(validForMillis = HeldPhoneRecording.EXPIRY_MILLIS - after)

        assertThat(phone.next(sameReading, after)).isNull()
        assertThat(phone.next(phone.later(after), after)).isEqualTo(0L)
    }

    /** With the watch app or the tile open, the phone reports every 20 seconds. */
    @Test
    fun readingsThatComeOftenRenewThePhonesHikeNoSoonerThanEveryFiveMinutes() {
        val phone = recording.copy(isOnPhone = true, validForMillis = HeldPhoneRecording.EXPIRY_MILLIS)

        for (after in 20_000L until 5 * MINUTE step 20_000L) {
            assertThat(phone.next(phone.later(after), after)).isEqualTo(5 * MINUTE - after)
        }
    }

    @Test
    fun aRequestCloseOnAnotherGoesOnceMoreWhenBothAreAnswered() {
        val pause = WatchGlanceAsk(recording, atMonotonicMillis = 0L, wallAheadMillis = 0L)
            .followedBy(paused, nowMonotonicMillis = 60_000L, nowWallAheadMillis = 0L)
        assertThat(pause.isCloseOnAnother).isFalse()

        val stop = pause.followedBy(WatchGlance.Idle, nowMonotonicMillis = 62_000L, nowWallAheadMillis = 0L)
        assertThat(stop.millisUntilNext(WatchGlance.Idle, 65_000L, 0L)).isEqualTo(7_000L)
        assertThat(stop.millisUntilNext(WatchGlance.Idle, 72_000L, 0L)).isEqualTo(0L)

        val last = stop.followedBy(WatchGlance.Idle, nowMonotonicMillis = 72_000L, nowWallAheadMillis = 0L)
        assertThat(last.millisUntilNext(WatchGlance.Idle, 72_000L, 0L)).isNull()
    }

    @Test
    fun nothingUnderWayAndAHikeThatWaitsAreNeverAskedAgain() {
        assertThat(WatchGlance.Idle.next(WatchGlance.Idle, after = 600 * MINUTE)).isNull()
        assertThat(waiting.next(waiting, after = 600 * MINUTE)).isNull()
    }

    @Test
    fun aClockTheFaceCountsWrongGoesAtOnce() {
        val after = 2 * MINUTE

        // The watch's own clock was set, which the face counts by.
        assertThat(recording.next(recording.later(after), after, wallMovedBy = 60 * MINUTE)).isEqualTo(0L)
        // Another hike took the place of the one shown.
        assertThat(recording.next(recording.copy(elapsedMillis = 0L, distanceMeters = 5_000.0), after)).isEqualTo(0L)
        // A pause and a resume between two looks.
        assertThat(recording.next(recording, after)).isEqualTo(0L)
        assertThat(paused.next(paused, after)).isNotEqualTo(0L)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
