package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class HikeReminderActionHandlerTest {
    @Test
    fun performPausesTheNamedRecordingAndRefusesEveryOtherButton() = runTest {
        val recording = LocalFakeRecordingController()
        recording.start()
        val reminded = LiveUpdateActionTarget.Recording(checkNotNull(recording.state.value.sessionId))
        val handler = handler(recording, backgroundScope)

        // Mismatched action/kind pairs, buttonless kinds and a Resume do nothing here.
        for (kind in HikeReminderKind.entries) {
            for (action in HikeReminderAction.entries) {
                if (kind == HikeReminderKind.PAUSE_RECORDING && action == HikeReminderAction.PAUSE) continue
                assertThat(handler.perform(action, kind, reminded)).isFalse()
            }
        }
        // Nor does a Pause that names no recording, another one, or a walk.
        val others = listOf(
            null,
            LiveUpdateActionTarget.Recording("another"),
            LiveUpdateActionTarget.Walk(HikeId("walk-1"), startedAtEpochMillis = 1L, walkId = "walk")
        )
        for (other in others) {
            assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.PAUSE_RECORDING, other)).isFalse()
        }
        assertThat(recording.pauseCount).isEqualTo(0)
        assertThat(recording.resumeCount).isEqualTo(0)

        assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.PAUSE_RECORDING, reminded)).isTrue()
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun aResumeAndroidRefusedShowsTheRecordingThatIsStillPaused() = runTest {
        val recording = LocalFakeRecordingController()
        recording.start()
        recording.pause()
        recording.refusesResume = true
        val reminded = LiveUpdateActionTarget.Recording(checkNotNull(recording.state.value.sessionId))

        assertThat(handler(recording, backgroundScope).resume(reminded)).isEqualTo(HikeReminderLanding.Recording)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    private fun handler(recording: RecordingController, scope: CoroutineScope): HikeReminderActionHandler {
        val store = SyncWidgetStore()
        val walk = NoTrailWalk()
        return HikeReminderActionHandler(
            recordingController = recording,
            trailWalkController = walk,
            recordingCoordinator = QuickSettingsRecordingCoordinator(
                recordingController = recording,
                trailWalkController = walk,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                snapshotStore = store,
                updateDispatcher = SyncWidgetDispatcher(store)
            ),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = LocalFakeUserSettingsRepository(),
                clock = HikeClock(TestClock()),
                applicationScope = scope
            ),
            libraryStorage = LibraryStorage.Durable,
            applicationScope = scope
        )
    }
}
