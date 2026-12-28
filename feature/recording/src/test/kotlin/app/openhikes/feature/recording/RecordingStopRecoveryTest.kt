package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingStopRecoveryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aColdStopQuestionWaitsForTheRecordingItsJournalRestores() = runTest {
        val controller = FakeRecordingController().apply {
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-cold")
        }
        val entryCoordinator = RecordingEntryCoordinator()
        // The link queues its question before the screen opens, ahead of the shell's recovery.
        entryCoordinator.requestStopQuestion()
        val viewModel = coldLaunchViewModel(controller, entryCoordinator)

        viewModel.uiState.test {
            advanceUntilIdle()

            assertThat(controller.state.value.sessionId).isEqualTo("rec-cold")
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.discardCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStopQuestionWaitsForRecoveryAlreadyStartedByTheShell() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = FakeRecordingController().apply {
            recoverGate = gate
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "restored")
        }
        val entryCoordinator = RecordingEntryCoordinator()
        entryCoordinator.requestStopQuestion()
        launch { controller.recoverOpenSession() }
        runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECOVERING)

        coldLaunchViewModel(controller, entryCoordinator).uiState.test {
            runCurrent()
            assertThat(entryCoordinator.pendingStopQuestion.value).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.recoverCount).isEqualTo(1)
            assertThat(controller.state.value.sessionId).isEqualTo("restored")
            assertThat(controller.discardCount).isEqualTo(0)
            assertThat(controller.stopCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStopQuestionExpiresWhenRecoveryFindsNoRecording() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = FakeRecordingController().apply { recoverGate = gate }
        val entryCoordinator = RecordingEntryCoordinator()
        entryCoordinator.requestStopQuestion()
        launch { controller.recoverOpenSession() }
        runCurrent()

        coldLaunchViewModel(controller, entryCoordinator).uiState.test {
            runCurrent()
            assertThat(entryCoordinator.pendingStopQuestion.value).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(controller.recoverCount).isEqualTo(1)
            assertThat(expectMostRecentItem().stopDialogStep).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aDelayedTileQuestionLeavesTheNextRecordingAlone() = runTest {
        val controller = FakeRecordingController()
        val entry = RecordingEntryCoordinator()
        controller.start()
        controller.holdsKeepsakesForStop = true
        val decision = checkNotNull(controller.settledStopDecision())
        assertThat(decision.step).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
        entry.requestStopPrompt(decision.sessionId)
        controller.discard()
        controller.holdsKeepsakesForStop = false
        controller.start()
        val nextId = checkNotNull(controller.state.value.sessionId)
        assertThat(nextId).isNotEqualTo(decision.sessionId)

        coldLaunchViewModel(controller, entry).uiState.test {
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            assertThat(controller.state.value.sessionId).isEqualTo(nextId)
            assertThat(expectMostRecentItem().stopDialogStep).isNull()

            // The replacement recording must not get the earlier recording's question either.
            controller.holdsKeepsakesForStop = true
            entry.requestStopPrompt(decision.sessionId)
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun replacingTheRecordingAfterTheTileQuestionWasShownWithdrawsIt() = runTest {
        val controller = FakeRecordingController()
        val entry = RecordingEntryCoordinator()
        controller.start()
        controller.holdsKeepsakesForStop = true
        entry.requestStopPrompt(checkNotNull(controller.state.value.sessionId))
        coldLaunchViewModel(controller, entry).uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            controller.discard()
            controller.start()
            advanceUntilIdle()
            val replacement = expectMostRecentItem()
            assertThat(replacement.stopDialogStep).isNull()
            assertThat(replacement.showDiscardDialog).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTileQuestionForTheRestoredRecordingOnlyAsksEvenIfItBecomesEmpty() = runTest {
        val controller = FakeRecordingController().apply {
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-cold")
        }
        val entry = RecordingEntryCoordinator()
        entry.requestStopPrompt("rec-cold")
        val screen = coldLaunchViewModel(controller, entry)

        screen.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entry.pendingStopPrompt.value).isNull()
            screen.onAction(RecordingAction.DismissStopDialog)

            entry.requestStopPrompt("rec-cold")
            controller.holdsKeepsakesForStop = false
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            assertThat(expectMostRecentItem().stopDialogStep).isNull()
            assertThat(controller.state.value.sessionId).isEqualTo("rec-cold")
            assertThat(controller.discardCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun coldLaunchViewModel(controller: FakeRecordingController, entryCoordinator: RecordingEntryCoordinator) =
        RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
}
