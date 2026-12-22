package app.openhikes.core.location

import android.content.Intent
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The buttons that reach the app as a broadcast, over an outing its process has not recovered yet. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeReminderActionReceiverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun pauseRecoversTheOpenRecordingItIsAboutAndLeavesItPaused() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val recordings = LocalFakeHikeRepository()
        val closed = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        val reminded = closed.startRecording()
        closed.end()

        val app = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        app.tap(HikeReminderKind.PAUSE_RECORDING, HikeReminderAction.PAUSE, reminded)

        assertThat(app.recording.state.value.sessionId).isEqualTo(reminded.sessionId)
        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        app.end()
    }

    /** Recovery alone writes nothing down: without the Pause the third process would go on recording. */
    @Test
    fun aPausedRecordingIsStillPausedInTheProcessAfterNext() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val recordings = LocalFakeHikeRepository()
        val closed = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        val reminded = closed.startRecording()
        closed.end()
        val tapped = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        tapped.tap(HikeReminderKind.PAUSE_RECORDING, HikeReminderAction.PAUSE, reminded)
        tapped.end()

        val reopened = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        reopened.openShell()

        assertThat(reopened.recording.state.value.sessionId).isEqualTo(reminded.sessionId)
        assertThat(reopened.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        reopened.end()
    }

    @Test
    fun pauseLeavesAnotherRecordingThatWasCutOffToTheAppsOwnStart() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val recordings = LocalFakeHikeRepository()
        val closed = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        val other = closed.startRecording()
        closed.end()

        val app = HikeReminderLaunch(dispatcher, journalDir, clock, recordings = recordings)
        app.tap(HikeReminderKind.PAUSE_RECORDING, HikeReminderAction.PAUSE, LiveUpdateActionTarget.Recording("earlier"))
        app.openShell()

        assertThat(app.recording.state.value.sessionId).isEqualTo(other.sessionId)
        assertThat(app.recording.state.value.isRunning).isTrue()
        app.end()
    }

    @Test
    fun pauseLeavesAnotherRecordingRunning() = runTest {
        val app = HikeReminderLaunch(UnconfinedTestDispatcher(testScheduler), tempFolder.newFolder(), clock)
        val current = app.startRecording()

        app.tap(HikeReminderKind.PAUSE_RECORDING, HikeReminderAction.PAUSE, LiveUpdateActionTarget.Recording("earlier"))
        app.tap(HikeReminderKind.PAUSE_RECORDING, HikeReminderAction.PAUSE, target = null)

        assertThat(app.recording.state.value.sessionId).isEqualTo(current.sessionId)
        assertThat(app.recording.state.value.isCapturingFixes).isTrue()
        app.end()
    }

    /** *Resume* opens the app, so a broadcast asking for it is not one of this version's buttons. */
    @Test
    fun resumeIsNotTakenFromABroadcast() = runTest {
        val walk = PausedWalkFixture(clock)
        val app =
            HikeReminderLaunch(UnconfinedTestDispatcher(testScheduler), tempFolder.newFolder(), clock, walk.library)
        app.walk.restoreAtLaunch()

        app.tap(HikeReminderKind.RESUME_WALK, HikeReminderAction.RESUME, walk.target)

        assertThat(app.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        app.end()
    }

    private fun HikeReminderLaunch.tap(
        kind: HikeReminderKind,
        action: HikeReminderAction,
        target: LiveUpdateActionTarget?
    ) {
        val receiver = HikeReminderActionReceiver().apply {
            actionHandler = handler
            applicationScope = engine.scope
        }
        val button = Intent(HikeReminderActionReceiver.ACTION_REMINDER_BUTTON)
            .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_KIND, kind.storageKey)
            .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_ACTION, action.wireValue)
        receiver.deliver(
            target?.let {
                NotificationActionDispatch.writeTarget(button, it)
            } ?: button,
            pendingResult = null
        )
    }
}
