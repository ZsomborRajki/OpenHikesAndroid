package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test

/**
 * The recording screen asks for the store's rating prompt after one moment only, as iOS does: the
 * hiker's Save in its name question, whatever put that question up. The screen's own Stop, the
 * Quick Settings tile's prompt and an exported link's ask-stop all reach the same question; the
 * request alone asks nothing, the hiker's Save does. A failed save, its *Retry Save*, and a
 * discard never ask.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingViewModelReviewPromptTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controller = FakeRecordingController()
    private val entryCoordinator = RecordingEntryCoordinator()
    private val reviewPrompt = FakeAppReviewPrompt()
    private val store = ViewModelStore()

    @After
    fun clearScreen() {
        store.clear()
    }

    @Test
    fun aSaveFromTheNameQuestionTheScreensStopPutUpAsksOnce() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)

        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)
        assertThat(reviewPrompt.asked).isEmpty() // asking for a name is not a finish

        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
    }

    /**
     * The saved hike's screen replaces this one as soon as the save is published, which clears
     * this ViewModel; a `stop` whose answer has not reached the main thread by then must not take
     * the rating's ask down with it.
     */
    @Test
    fun aSaveStillAsksWhenTheSavedHikesScreenTakesOverBeforeStopAnswers() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)
        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()

        val answer = CompletableDeferred<Unit>()
        controller.savedAnswerGate = answer
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.savedHikeId).isNotNull()

        store.clear() // the hand-over to the saved hike
        answer.complete(Unit)
        advanceUntilIdle()

        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
    }

    @Test
    fun aFailedSaveAndItsRetryAskNothing() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)
        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()

        controller.nextStopFailure = IOException("Disk full")
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()
        assertThat(controller.state.value.canRetrySave).isTrue()

        viewModel.onAction(RecordingAction.RetrySave)
        advanceUntilIdle()

        assertThat(controller.retrySaveCount).isEqualTo(1)
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    /**
     * On a launch that could not open the hike library the Save keeps the recording for a later
     * launch to save, and that launch saves it silently: nothing asks here or then.
     */
    @Test
    fun aSaveThatKeepsTheRecordingForALaterLaunchAsksNothing() = runTest {
        controller.keepsStopsUnsaved = true
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)
        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()

        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()

        assertThat(controller.state.value.keptRecording).isNotNull()
        assertThat(viewModel.uiState.value.savedHikeId).isNull()
        assertThat(reviewPrompt.asked).isEmpty()
    }

    @Test
    fun aSaveFromTheQuestionAnExportedLinkPutUpAsksOnceTheHikerSaves() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)

        entryCoordinator.requestStopQuestion()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)
        assertThat(reviewPrompt.asked).isEmpty() // the link only asks the question
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
    }

    @Test
    fun aSaveFromTheQuestionTheQuickSettingsTilePutUpAsksOnceTheHikerSaves() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)

        entryCoordinator.requestStopPrompt(checkNotNull(controller.state.value.sessionId))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)
        assertThat(reviewPrompt.asked).isEmpty()
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
    }

    @Test
    fun aRecordingDiscardedFromTheNameQuestionAsksNothing() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine(viewModel)
        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()

        viewModel.onAction(RecordingAction.ConfirmStopDiscard)
        viewModel.onAction(RecordingAction.ConfirmDiscard)
        advanceUntilIdle()

        assertThat(controller.discardCount).isEqualTo(1)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    private fun TestScope.openScreen(): RecordingViewModel {
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = reviewPrompt,
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
        store.put("recording", viewModel)
        backgroundScope.launch { viewModel.uiState.collect {} }
        return viewModel
    }

    /** Starts a recording that has walked a line, so its Stop asks for a name. */
    private fun TestScope.startRecordingWithALine(viewModel: RecordingViewModel) {
        viewModel.onAction(RecordingAction.Start)
        advanceUntilIdle()
        val sessionId = checkNotNull(controller.state.value.sessionId)
        controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
        controller.emitTrace(
            RecordingTraceSnapshot(
                hikeId = HikeId(sessionId),
                points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
            )
        )
    }
}
