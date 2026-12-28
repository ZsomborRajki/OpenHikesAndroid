package app.openhikes.shell

import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.quicksettings.QuickSettingsCommand
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpenRecordingRequestTest {
    private val recorder = FakeRecordingController()
    private val entry = RecordingEntryCoordinator()
    private val focus = MapFocusGate()
    private val failed = RecordingSessionState(RecordingPhase.FAILED, sessionId = "A", canRetrySave = true)
    private val active = RecordingSessionState(RecordingPhase.RECORDING, sessionId = "A")
    private val home = shellControllersOn(MapHomeRoute, detent = SheetDetent.PEEK)

    @Test
    fun aRetryWaitsForTheShellToRestoreTheFailedSave() = runTest {
        val gate = CompletableDeferred<Unit>()
        recorder.recoverGate = gate
        recorder.sessionRecoveredAtLaunch = failed
        val earlier = focus.claim(underWay = null)
        launch { recorder.recoverOpenSession() }
        runCurrent()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECOVERING)

        val retry = request(QuickSettingsCommand.OPEN_SAVE_RETRY)
        launch { retry.land(home) {} }
        runCurrent()
        assertThat(focus.holds(earlier, underWay = null)).isTrue()
        assertThat(home.backStack.toList()).containsExactly(MapHomeRoute)

        gate.complete(Unit)
        runCurrent()
        assertThat(home.backStack.toList()).containsExactly(MapHomeRoute, RecordingRoute).inOrder()
        assertThat(focus.holds(earlier, underWay = null)).isFalse()
        assertThat(entry.pendingStopPrompt.value).isNull()
    }

    @Test
    fun neitherTileCommandTakesFocusWhenRecoveryFindsNothingOrAnotherSession() = runTest {
        val earlier = focus.claim(underWay = null)
        recorder.holdsKeepsakesForStop = true
        for (recovered in listOf(null, failed.copy(sessionId = "B"), active.copy(sessionId = "B"))) {
            for (command in listOf(QuickSettingsCommand.OPEN_SAVE_RETRY, QuickSettingsCommand.STOP_DISCARD_PROMPT)) {
                recorder.setSessionState(RecordingSessionState())
                recorder.sessionRecoveredAtLaunch = recovered
                request(command).land(home) {}
                assertThat(recorder.state.value.recoverySettled).isTrue()
                assertThat(focus.holds(earlier, underWay = null)).isTrue()
                assertThat(home.backStack.toList()).containsExactly(MapHomeRoute)
                assertThat(home.sheetDetent).isEqualTo(SheetDetent.PEEK)
                assertThat(entry.pendingStopPrompt.value).isNull()
            }
        }
    }

    @Test
    fun aMatchingSessionThatCannotAskAQuestionDoesNotTakeFocus() = runTest {
        val earlier = focus.claim(underWay = null)
        for (state in listOf(active, failed, active.copy(phase = RecordingPhase.SAVING))) {
            recorder.setSessionState(state)
            request(QuickSettingsCommand.STOP_DISCARD_PROMPT).land(home) {}
            assertThat(entry.pendingStopPrompt.value).isNull()
            assertThat(home.backStack.toList()).containsExactly(MapHomeRoute)
            assertThat(focus.holds(earlier, underWay = null)).isTrue()
        }
    }

    @Test
    fun aCurrentQuestionCanStartRecoveryButDoesNotDisplaceANewerChoice() = runTest {
        recorder.holdsKeepsakesForStop = true
        recorder.sessionRecoveredAtLaunch = active
        val gate = CompletableDeferred<Unit>()
        recorder.recoverGate = gate
        launch { request(QuickSettingsCommand.STOP_DISCARD_PROMPT).land(home) {} }
        runCurrent()
        val newer = focus.claim(underWay = null)
        gate.complete(Unit)
        runCurrent()
        assertThat(entry.pendingStopPrompt.value).isNull()
        assertThat(focus.holds(newer, underWay = null)).isTrue()
        assertThat(home.backStack.toList()).containsExactly(MapHomeRoute)

        request(QuickSettingsCommand.STOP_DISCARD_PROMPT).land(home) {}
        assertThat(entry.pendingStopPrompt.value).isEqualTo("A")
        assertThat(home.backStack.last()).isEqualTo(RecordingRoute)
    }

    @Test
    fun retryRechecksItsTargetWhenTheShellTakesTheRequest() = runTest {
        recorder.setSessionState(failed)
        val earlier = focus.claim(underWay = null)
        val retry = request(QuickSettingsCommand.OPEN_SAVE_RETRY)
        recorder.setSessionState(failed.copy(sessionId = "B"))
        retry.land(home) {}
        assertThat(focus.holds(earlier, underWay = null)).isTrue()
        assertThat(home.backStack.toList()).containsExactly(MapHomeRoute)
        assertThat(home.sheetDetent).isEqualTo(SheetDetent.PEEK)
    }

    @Test
    fun aReturnThatOutlivesItsSessionCannotHandBackToAnotherForm() = runTest {
        val editor = RouteEditRoute(HikeId("trail"))
        val shell = shellControllersOn(MapHomeRoute, RecordingRoute, editor, TrailMakerRoute)
        recorder.setSessionState(failed)
        request(QuickSettingsCommand.OPEN_SAVE_RETRY).land(shell) {}
        assertThat(shell.navigator.backRequestedOn).isEqualTo(TrailMakerRoute)

        recorder.setSessionState(failed.copy(sessionId = "B"))
        shell.navigator.pop()
        assertThat(shell.navigator.currentRoute).isEqualTo(editor)
        assertThat(shell.navigator.backRequestedOn).isNull()
        assertThat(shell.navigator.returnedTo).isNull()

        // A subsequent ordinary request still gets through.
        OpenRecordingRequest().land(shell) {}
        assertThat(shell.navigator.backRequestedOn).isEqualTo(editor)
        shell.navigator.pop()
        assertThat(shell.navigator.returnedTo).isEqualTo(RecordingRoute)
    }

    private fun request(command: QuickSettingsCommand) = OpenRecordingRequest(
        RecordingTileTarget(command, "A", recorder, entry, focus, disableAutomaticRecovery = false)
    )
}
