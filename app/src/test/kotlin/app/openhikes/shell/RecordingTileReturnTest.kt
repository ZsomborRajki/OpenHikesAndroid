package app.openhikes.shell

import android.os.Bundle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.ui.navigation.HoldBackWhileBusy
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.withRouteBackHandlers
import app.openhikes.quicksettings.QuickSettingsCommand
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingTileReturnTest {
    @get:Rule
    val compose = createComposeRule()

    private val restore = StateRestorationTester(compose)
    private val recorder = FakeRecordingController()
    private val focus = MapFocusGate()
    private val entry = RecordingEntryCoordinator()
    private val failed = RecordingSessionState(RecordingPhase.FAILED, sessionId = "A", canRetrySave = true)
    private val active = RecordingSessionState(RecordingPhase.RECORDING, sessionId = "A")
    private lateinit var shell: ShellNavControllers
    private var recordingTiles = RecordingTileRequests()
    private var request by mutableStateOf<OpenRecordingRequest?>(null)
    private var discarded = false

    @Test
    fun replacingTheSessionWithdrawsTheDialogAndEvenTheLastFramesClickKeepsTheEdits() {
        showForm(failed, QuickSettingsCommand.OPEN_SAVE_RETRY)
        val confirm = compose.onNodeWithText("Discard").fetchSemanticsNode().config[SemanticsActions.OnClick]
        compose.runOnIdle {
            recorder.setSessionState(failed.copy(sessionId = "B"))
            checkNotNull(confirm.action).invoke()
        }

        compose.onNodeWithText("Discard").assertDoesNotExist()
        compose.runOnIdle {
            assertThat(discarded).isFalse()
            assertThat(shell.navigator.currentRoute).isEqualTo(TrailMakerRoute)
            assertThat(shell.navigator.returnGuard).isNull()
            assertThat(saveRequest().isEmpty).isTrue()
        }
    }

    @Test
    fun aMatchingRequestIsRevalidatedAfterRotationAndStayingConsumesIt() {
        showForm(failed, QuickSettingsCommand.OPEN_SAVE_RETRY)
        recreate()
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle {
            assertThat(shell.navigator.currentRoute).isEqualTo(TrailMakerRoute)
            assertThat(saveRequest().isEmpty).isTrue()
        }
    }

    @Test
    fun aRejectedSecondTapCannotEraseThePendingRequestOnRotation() {
        showForm(failed, QuickSettingsCommand.OPEN_SAVE_RETRY)
        compose.runOnIdle { request = tile(QuickSettingsCommand.OPEN_SAVE_RETRY, "B") }
        compose.onNodeWithText("Discard").assertExists()

        recreate()

        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle {
            assertThat(discarded).isTrue()
            assertThat(shell.navigator.currentRoute).isEqualTo(RecordingRoute)
            assertThat(saveRequest().isEmpty).isTrue()
        }
    }

    @Test
    fun aReplacementWhileRecreatingCannotInheritTheQuestion() {
        showForm(failed, QuickSettingsCommand.OPEN_SAVE_RETRY)
        recreate { recorder.setSessionState(failed.copy(sessionId = "B")) }
        compose.onNodeWithText("Discard").assertDoesNotExist()
        compose.runOnIdle {
            assertThat(shell.navigator.currentRoute).isEqualTo(TrailMakerRoute)
            assertThat(saveRequest().isEmpty).isTrue()
        }
    }

    @Test
    fun aStopOnlyReachesTheRecorderWhenTheLastFormCloses() {
        showForm(active, QuickSettingsCommand.STOP_DISCARD_PROMPT)
        assertThat(entry.pendingStopPrompt.value).isNull()
        recreate()
        assertThat(entry.pendingStopPrompt.value).isNull()
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle {
            assertThat(entry.pendingStopPrompt.value).isEqualTo("A")
            assertThat(shell.navigator.currentRoute).isEqualTo(RecordingRoute)
            assertThat(saveRequest().isEmpty).isTrue()
        }
    }

    @Test
    fun aStopThatExpiresBehindTheFormNeverLeavesAQuestionForOrdinaryBack() {
        showForm(active, QuickSettingsCommand.STOP_DISCARD_PROMPT)
        compose.runOnIdle { recorder.setSessionState(active.copy(sessionId = "B")) }
        compose.onNodeWithText("Discard").assertDoesNotExist()
        compose.runOnIdle {
            assertThat(discarded).isFalse()
            shell.navigator.pop()
            assertThat(shell.navigator.currentRoute).isEqualTo(RecordingRoute)
            assertThat(entry.pendingStopPrompt.value).isNull()
        }
    }

    private fun showForm(state: RecordingSessionState, command: QuickSettingsCommand) {
        recorder.holdsKeepsakesForStop = true
        recorder.setSessionState(state)
        restore.setContent {
            shell = rememberShellNavControllers(true, ShellLayout.BOTTOM_SHEET)
            val navigator = shell.navigator
            ObserveRecordingReturn(navigator)
            LaunchedEffect(request) { request?.land(shell) {} }
            val entries: (NavKey) -> NavEntry<NavKey> = { route ->
                NavEntry(route) {
                    HoldBackWhileBusy(
                        isBusy = false,
                        hasChanges = true,
                        hasQuestion = false,
                        isBackRequested = navigator.backRequestedOn == route,
                        onBack = {
                            discarded = true
                            navigator.pop()
                        },
                        onBackRequestTaken = { navigator.onBackRequestTaken(TrailMakerRoute) }
                    )
                }
            }
            entries.withRouteBackHandlers(navigator)(TrailMakerRoute).Content()
        }
        compose.runOnIdle {
            shell.navigator.navigate(RecordingRoute)
            shell.navigator.navigate(TrailMakerRoute)
            request = tile(command, "A")
        }
        compose.onNodeWithText("Discard").assertExists()
    }

    private fun saveRequest() = Bundle().also { recordingTiles.saveTo(it, request) }

    private fun recreate(whileAway: () -> Unit = {}) {
        val saved = compose.runOnIdle { saveRequest().also { request = null } }
        recordingTiles = RecordingTileRequests()
        whileAway()
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            val restored = checkNotNull(OpenRecordingRequest.restoreTile(saved))
            request = tile(restored.command, (restored.target as LiveUpdateActionTarget.Recording).sessionId)
        }
    }

    private fun tile(command: QuickSettingsCommand, sessionId: String) = recordingTiles.request(
        RecordingTileTarget(command, sessionId, recorder, entry, focus, disableAutomaticRecovery = false)
    )
}
