package app.openhikes.wear.surfaces

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSurfacesSyncTest {
    private class RecordingOngoingSurface : OngoingRecordingSurface {
        val shown = mutableListOf<WatchPhoneRecordingDisplay.Active>()
        var hideCount = 0

        override fun show(active: WatchPhoneRecordingDisplay.Active) {
            shown += active
        }

        override fun hide() {
            hideCount += 1
        }
    }

    private fun push(state: WatchPhoneRecordingState, at: Long) = WearableMessage(
        sourceNodeId = "phone",
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(WatchPhoneRecording(state = state, updatedAtEpochMillis = at))
    )

    @Test
    fun theOngoingActivityIsUpExactlyWhileThePhonesHikeIsActive() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val ongoing = RecordingOngoingSurface()
        var tileRefreshes = 0
        WatchSurfacesSync(repository, MutableStateFlow(WatchRecordingState.Idle()), ongoing, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()

        assertThat(ongoing.hideCount).isEqualTo(1)
        assertThat(tileRefreshes).isEqualTo(0)

        repository.receive(push(WatchPhoneRecordingState.RECORDING, at = 1L))
        runCurrent()
        assertThat(ongoing.shown.single().isPaused).isFalse()

        repository.receive(push(WatchPhoneRecordingState.PAUSED, at = 2L))
        runCurrent()
        assertThat(ongoing.shown.last().isPaused).isTrue()

        repository.receive(push(WatchPhoneRecordingState.IDLE, at = 3L))
        runCurrent()
        assertThat(ongoing.hideCount).isEqualTo(2)
        assertThat(tileRefreshes).isEqualTo(3)
    }

    @Test
    fun theWatchsOwnHikeOutranksThePhonesOnTheWatchFace() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
        val ongoing = RecordingOngoingSurface()
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, ongoing, { tileRefreshes += 1 }, backgroundScope).start()
        runCurrent()
        repository.receive(push(WatchPhoneRecordingState.RECORDING, at = 1L))
        runCurrent()
        assertThat(ongoing.shown).hasSize(1)
        val refreshesWithThePhone = tileRefreshes

        watch.value = WatchRecordingFixtures.active(walkId = "walk-1")
        runCurrent()
        assertThat(ongoing.hideCount).isEqualTo(2)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 1)

        // A new fix changes only the distance: the tile, which shows minutes, is not redrawn for it.
        watch.value = WatchRecordingFixtures.active(walkId = "walk-1", distanceMeters = 120.0)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 1)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(ongoing.shown).hasSize(2)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 2)
    }

    @Test
    fun aWalkFoundInterruptedRedrawsTheTile() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), { tileRefreshes += 1 }, backgroundScope).start()
        runCurrent()

        // The process the app died in left a journal; this one reads it.
        watch.value = WatchRecordingState.Interrupted(1_000.0, DistanceUnit.METRIC, 0L)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(1)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(2)
    }
}
