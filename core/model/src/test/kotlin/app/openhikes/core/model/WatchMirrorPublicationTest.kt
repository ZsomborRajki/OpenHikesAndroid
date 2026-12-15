package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchMirrorPublicationTest {
    private fun reading(
        state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING,
        distanceMeters: Double = 100.0,
        at: Long = 0L
    ) = WatchPhoneRecording(state = state, distanceMeters = distanceMeters, updatedAtEpochMillis = at)

    private val idle = WatchPhoneRecording.idle(atEpochMillis = 0L)

    @Test
    fun anIdlePhoneSaysNothingToAWatchItNeverToldOfARecording() {
        val publication = WatchMirrorPublication()

        assertThat(publication.shouldPublish(idle, null, 0L, WatchMirrorTrigger.STATE_CHANGE)).isFalse()
        assertThat(publication.shouldPublish(reading(), "s1", 0L, WatchMirrorTrigger.STATE_CHANGE)).isTrue()
    }

    @Test
    fun stateChangesAndNewSessionsGoAtOnceEvenToAWatchThatIsNotLooking() {
        val sent = WatchMirrorPublication().published(reading(), "s1", 0L)

        val paused = reading(state = WatchPhoneRecordingState.PAUSED)
        assertThat(sent.shouldPublish(paused, "s1", 1L, WatchMirrorTrigger.STATE_CHANGE)).isTrue()
        assertThat(sent.shouldPublish(idle, null, 1L, WatchMirrorTrigger.STATE_CHANGE)).isTrue()
        assertThat(sent.shouldPublish(reading(), "s2", 1L, WatchMirrorTrigger.STATE_CHANGE)).isTrue()
    }

    @Test
    fun figuresGoAtTheFloorOnlyWhileTheWatchIsLooking() {
        val moved = reading(distanceMeters = 180.0)
        val pocket = WatchMirrorPublication().published(reading(), "s1", 0L)

        assertThat(pocket.shouldPublish(moved, "s1", 60_000L, WatchMirrorTrigger.TICK)).isFalse()

        val looking = WatchMirrorPublication().watchRequested(0L).published(reading(), "s1", 0L)
        assertThat(looking.isWatching(1L)).isTrue()
        assertThat(looking.shouldPublish(moved, "s1", 19_999L, WatchMirrorTrigger.TICK)).isFalse()
        assertThat(looking.shouldPublish(moved, "s1", 20_000L, WatchMirrorTrigger.TICK)).isTrue()
        assertThat(looking.shouldPublish(reading(), "s1", 20_000L, WatchMirrorTrigger.TICK)).isFalse()
        assertThat(looking.isWatching(WatchMirrorPublication.WATCHING_LEASE_MILLIS)).isFalse()
    }

    @Test
    fun anUnchangedWalkIsRenewedAtTheKeepalive() {
        val sent = WatchMirrorPublication().published(reading(), "s1", 0L)

        assertThat(
            sent.shouldPublish(reading(), "s1", WatchMirrorPublication.KEEPALIVE_MILLIS - 1, WatchMirrorTrigger.TICK)
        ).isFalse()
        assertThat(
            sent.shouldPublish(reading(), "s1", WatchMirrorPublication.KEEPALIVE_MILLIS, WatchMirrorTrigger.TICK)
        ).isTrue()
        assertThat(
            sent.shouldPublish(
                reading(),
                "s1",
                WatchMirrorPublication.KEEPALIVE_MILLIS,
                WatchMirrorTrigger.STATE_CHANGE
            )
        ).isFalse()
    }

    @Test
    fun aMovingWalkIsRenewedAtTheKeepaliveEvenWithNobodyLooking() {
        val sent = WatchMirrorPublication().published(reading(), "s1", 0L)
        val moved = reading(distanceMeters = 900.0)

        assertThat(
            sent.shouldPublish(moved, "s1", WatchMirrorPublication.KEEPALIVE_MILLIS - 1, WatchMirrorTrigger.TICK)
        )
            .isFalse()
        assertThat(sent.shouldPublish(moved, "s1", WatchMirrorPublication.KEEPALIVE_MILLIS, WatchMirrorTrigger.TICK))
            .isTrue()
    }

    @Test
    fun anIdlePhoneSendsNoKeepalive() {
        val sent = WatchMirrorPublication().published(idle, null, 0L)

        assertThat(
            sent.shouldPublish(idle, null, WatchMirrorPublication.KEEPALIVE_MILLIS * 2, WatchMirrorTrigger.TICK)
        ).isFalse()
    }

    @Test
    fun aWatchRequestAndACommandBothForgetWhatWasSent() {
        val sent = WatchMirrorPublication().published(idle, null, 0L)

        assertThat(sent.shouldPublish(idle, null, 1L, WatchMirrorTrigger.WATCH_REQUEST)).isTrue()
        val afterCommand = sent.afterCommand()
        assertThat(afterCommand.shouldPublish(idle, null, 1L, WatchMirrorTrigger.STATE_CHANGE)).isTrue()
        assertThat(afterCommand.published(idle, null, 1L).shouldPublish(idle, null, 2L, WatchMirrorTrigger.TICK))
            .isFalse()
    }
}
