package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingSummary
import app.openhikes.core.location.KeptRecordingWait
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.HikeExportFormat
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The kept hike's card through the screen's state holder: *Share GPX File* writes the file and
 * hands it to the share sheet, keeping the hike; *Discard* asks, then deletes only that hike and
 * lets recording start; *Try again* runs the save again. Whatever fails says so and keeps the hike.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingViewModelKeptRecordingTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeHikeRepository()

    @Test
    fun shareWritesTheKeptHikesGpxForTheShareSheetAndKeepsTheHike() = runTest {
        val controller = keptController()
        val viewModel = recordingViewModel(controller)
        val collector = collect(viewModel)

        viewModel.onAction(RecordingAction.ShareKeptRecording)
        advanceUntilIdle()

        val pending = checkNotNull(viewModel.uiState.value.keptCard.pendingShare)
        assertThat(pending.mimeType).isEqualTo(HikeExportFormat.GPX.mimeType)
        assertThat(repository.sharedGpxFiles.map { it.fileName }).containsExactly("Ridge Loop.gpx")
        assertThat(controller.keptDiscardCount).isEqualTo(0)
        assertThat(controller.state.value.keptRecording).isEqualTo(KEPT)

        viewModel.onKeptShareOpened(opened = true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.keptCard).isEqualTo(KeptRecordingCardState())
        collector.cancel()
    }

    @Test
    fun aShareThatCannotBeMadeOrHandedOverSaysSo() = runTest {
        val controller = keptController().apply { nextKeptExportFailure = IOException("unreadable") }
        val viewModel = recordingViewModel(controller)
        val collector = collect(viewModel)

        viewModel.onAction(RecordingAction.ShareKeptRecording)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.keptCard.problem).isEqualTo(KeptRecordingProblem.SHARE_FAILED)
        assertThat(repository.sharedGpxFiles).isEmpty()

        viewModel.onAction(RecordingAction.ShareKeptRecording)
        advanceUntilIdle()
        viewModel.onKeptShareOpened(opened = false)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.keptCard.problem).isEqualTo(KeptRecordingProblem.SHARE_FAILED)
        assertThat(controller.state.value.keptRecording).isEqualTo(KEPT)
        collector.cancel()
    }

    @Test
    fun discardAsksFirstThenDeletesTheHikeAndRecordingCanStart() = runTest {
        val controller = keptController()
        val viewModel = recordingViewModel(controller)
        val collector = collect(viewModel)

        viewModel.onAction(RecordingAction.RequestDiscardKeptRecording)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.keptCard.showDiscardDialog).isTrue()
        viewModel.onAction(RecordingAction.DismissDiscardKeptRecording)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.keptCard.showDiscardDialog).isFalse()
        assertThat(controller.keptDiscardCount).isEqualTo(0)

        viewModel.onAction(RecordingAction.RequestDiscardKeptRecording)
        viewModel.onAction(RecordingAction.ConfirmDiscardKeptRecording)
        advanceUntilIdle()
        assertThat(controller.keptDiscardCount).isEqualTo(1)
        assertThat(controller.state.value.keptRecording).isNull()
        assertThat(viewModel.uiState.value.keptCard).isEqualTo(KeptRecordingCardState())

        viewModel.onAction(RecordingAction.Start)
        advanceUntilIdle()
        assertThat(controller.startCount).isEqualTo(1)
        assertThat(controller.state.value.isActive).isTrue()
        collector.cancel()
    }

    @Test
    fun aDiscardThatFailsKeepsTheHikeAndSaysSo() = runTest {
        val controller = keptController().apply { failsNextKeptDiscard = true }
        val viewModel = recordingViewModel(controller)
        val collector = collect(viewModel)

        viewModel.onAction(RecordingAction.RequestDiscardKeptRecording)
        viewModel.onAction(RecordingAction.ConfirmDiscardKeptRecording)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.keptCard.problem).isEqualTo(KeptRecordingProblem.DISCARD_FAILED)
        assertThat(controller.state.value.keptRecording).isEqualTo(KEPT)
        collector.cancel()
    }

    @Test
    fun tryAgainRunsTheKeptHikesSaveAgain() = runTest {
        val controller = keptController(KEPT.copy(waitsFor = KeptRecordingWait.SAVE_RETRY))
        val viewModel = recordingViewModel(controller)
        val collector = collect(viewModel)
        advanceUntilIdle()
        val recoveriesBefore = controller.recoverCount

        viewModel.onAction(RecordingAction.TryAgainKeptRecording)
        advanceUntilIdle()

        assertThat(controller.recoverCount).isEqualTo(recoveriesBefore + 1)
        assertThat(controller.startCount).isEqualTo(0)
        collector.cancel()
    }

    private fun keptController(kept: KeptRecording = KEPT) = FakeRecordingController().apply {
        setSessionState(RecordingSessionState(libraryUnavailable = true, keptRecording = kept))
    }

    private fun TestScope.collect(viewModel: RecordingViewModel) = launch { viewModel.uiState.collect {} }

    private fun recordingViewModel(controller: FakeRecordingController) = RecordingViewModel(
        recordingController = controller,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        recordingEntryCoordinator = RecordingEntryCoordinator(),
        hikeRepository = repository,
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

    private companion object {
        val KEPT = KeptRecording(
            sessionId = "kept",
            summary = KeptRecordingSummary(
                name = "Ridge Loop",
                startedAtEpochMillis = 1_781_510_400_000L,
                distanceMeters = 8_412.0,
                recordedSeconds = 9_840.0
            )
        )
    }
}
