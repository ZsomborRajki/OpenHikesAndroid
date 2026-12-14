package app.openhikes.wear.surfaces

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.link.PhoneRecordingRepository
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        WatchSurfacesSync(repository, ongoing, { tileRefreshes += 1 }, backgroundScope).start()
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
}
