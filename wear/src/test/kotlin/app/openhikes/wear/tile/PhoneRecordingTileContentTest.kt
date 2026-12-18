package app.openhikes.wear.tile

import android.app.Application
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingTileContentTest {
    private val resources: Resources = ApplicationProvider.getApplicationContext<Application>().resources

    private fun held(state: WatchPhoneRecordingState, trail: String? = "Rinnkendlsteig", stale: Boolean = false) =
        WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = state,
                elapsedSeconds = 3_900.0,
                distanceMeters = 5_430.0,
                distanceUnit = DistanceUnit.METRIC,
                trailName = trail,
                isTrailNameStale = stale,
                updatedAtEpochMillis = 1L
            ),
            atMonotonicMillis = 0L
        )

    @Test
    fun aRecordingHikeShowsItsClockDistanceTrailAndPause() {
        val content = PhoneRecordingTileContent.from(resources, held(WatchPhoneRecordingState.RECORDING), 60_000L)

        assertThat(content.title).isEqualTo("Recording")
        assertThat(content.headline).isEqualTo("1\u00A0h 06\u00A0min")
        assertThat(content.detail).isEqualTo("5.4\u00A0km · Rinnkendlsteig")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(content.primaryLabel).isEqualTo("Pause")
        assertThat(content.primaryDescription).isEqualTo("Pause recording on your phone")
        assertThat(content.isClockRunning).isTrue()
    }

    @Test
    fun aPausedHikeOffersResumeAndHedgesAStaleTrail() {
        val content = PhoneRecordingTileContent.from(
            resources,
            held(WatchPhoneRecordingState.PAUSED, stale = true),
            nowMonotonicMillis = 600_000L
        )

        assertThat(content.title).isEqualTo("Paused")
        assertThat(content.headline).isEqualTo("1\u00A0h 05\u00A0min")
        assertThat(content.detail).isEqualTo("5.4\u00A0km · Last on Rinnkendlsteig")
        assertThat(content.primaryAction).isEqualTo(WatchRecordingAction.RESUME)
        assertThat(content.isClockRunning).isFalse()
    }

    @Test
    fun aWaitingPressShowsProgressAndOpensTheAppInstead() {
        val state = held(WatchPhoneRecordingState.RECORDING)
        val (wait, _) = checkNotNull(state.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = "s"))

        val content = PhoneRecordingTileContent.from(resources, state.copy(wait = wait), 0L)

        assertThat(content.primaryAction).isNull()
        assertThat(content.primaryLabel).isEqualTo("Pausing…")
    }

    @Test
    fun aRefusalReplacesTheFiguresUntilRead() {
        val state = held(WatchPhoneRecordingState.RECORDING)
            .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.FINISH_ON_PHONE))

        val content = PhoneRecordingTileContent.from(resources, state, 0L)

        assertThat(content.detail).isEqualTo("Finish this hike on your phone.")
    }

    @Test
    fun withoutAHikeTheTileExplainsAndOpensTheApp() {
        val notRecording = PhoneRecordingTileContent.from(resources, WatchPhoneLinkState().checking().silent(), 0L)
        val away = PhoneRecordingTileContent.from(resources, WatchPhoneLinkState().phoneLost(), 0L)

        assertThat(notRecording.title).isEqualTo("OpenHikes")
        assertThat(notRecording.headline)
            .isEqualTo("Start recording in OpenHikes on your phone, and it’ll show up here.")
        assertThat(notRecording.primaryAction).isNull()
        assertThat(notRecording.primaryLabel).isEqualTo("Open")
        assertThat(away.title).isEqualTo("OpenHikes")
        assertThat(away.headline).isEqualTo("Bring your phone closer to see its hike here.")
        assertThat(away.detail).isNull()
    }
}
