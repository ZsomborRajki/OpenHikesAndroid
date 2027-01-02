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
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** *Try again* does again what failed: a Stop is stopped again, a recording that broke off goes on. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingTryAgainViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controller = FakeRecordingController()
    private val reviewPrompt = FakeAppReviewPrompt()
    private val store = ViewModelStore()

    @After
    fun clearScreen() {
        store.clear()
    }

    @Test
    fun aStopThatCouldNotBeWrittenIsStoppedAgainUnderTheNameGivenTheFirstTime() = runTest {
        val viewModel = openScreen()
        val sessionId = startRecordingWithALine()
        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()
        val offeredTitle = viewModel.uiState.value.offeredTitle
        viewModel.onAction(RecordingAction.StopNameChanged("Ridge Loop"))
        controller.failsNextStopWrite = true
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)

        // A second tap in the same moment changes nothing.
        repeat(2) { viewModel.onAction(RecordingAction.TryAgain) }
        advanceUntilIdle()

        assertThat(controller.resumeCount).isEqualTo(0)
        assertThat(controller.stopCount).isEqualTo(2)
        assertThat(controller.lastCustomName).isEqualTo("Ridge Loop")
        assertThat(controller.lastOfferedTitle).isEqualTo(offeredTitle)
        assertThat(viewModel.uiState.value.savedHikeId).isEqualTo(HikeId(sessionId))
        assertThat(reviewPrompt.asked).isEmpty()
    }

    @Test
    fun aStopFromTheTileOrTheWatchIsStoppedAgainWithoutAName() = runTest {
        val viewModel = openScreen()
        val sessionId = startRecordingWithALine()
        controller.failsNextStopWrite = true
        controller.stop(expectedSessionId = sessionId)

        viewModel.onAction(RecordingAction.TryAgain)
        advanceUntilIdle()

        assertThat(controller.resumeCount).isEqualTo(0)
        assertThat(controller.lastCustomName).isNull()
        assertThat(controller.lastOfferedTitle).isNull()
        assertThat(viewModel.uiState.value.savedHikeId).isEqualTo(HikeId(sessionId))
    }

    @Test
    fun aStopThatFailsAgainCanBeTriedAgainOrDismissedToAPausedRecording() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine()
        controller.failsNextStopWrite = true
        controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike")
        val first = controller.state.value.failure

        controller.failsNextStopWrite = true
        viewModel.onAction(RecordingAction.TryAgain)
        advanceUntilIdle()
        assertThat(controller.state.value.failure).isEqualTo(first)

        viewModel.onAction(RecordingAction.DismissFailure)
        advanceUntilIdle()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(controller.resumeCount).isEqualTo(0)
    }

    @Test
    fun theNameQuestionAfterADismissedFailureHoldsTheNameTypedBefore() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine()
        controller.failsNextStopWrite = true
        controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike")
        viewModel.onAction(RecordingAction.DismissFailure)

        viewModel.onAction(RecordingAction.Stop)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.offeredTitle).isNotEqualTo("Ridge Loop")
        viewModel.onAction(RecordingAction.ConfirmStopSave)
        advanceUntilIdle()

        assertThat(controller.lastCustomName).isEqualTo("Ridge Loop")
    }

    @Test
    fun aRecordingThatBrokeOffGoesOn() = runTest {
        val viewModel = openScreen()
        startRecordingWithALine()
        controller.simulateFailure(RecordingFailure.Storage("Journal flush failed"))

        viewModel.onAction(RecordingAction.TryAgain)
        advanceUntilIdle()

        assertThat(controller.stopCount).isEqualTo(0)
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    private suspend fun startRecordingWithALine(): String {
        controller.start()
        val sessionId = checkNotNull(controller.state.value.sessionId)
        controller.emitTrace(
            RecordingTraceSnapshot(
                hikeId = HikeId(sessionId),
                points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
            )
        )
        return sessionId
    }

    private fun TestScope.openScreen(): RecordingViewModel {
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = reviewPrompt,
            recordingEntryCoordinator = RecordingEntryCoordinator(),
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
}
