package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The recording screen on a launch that could not open the hike library: a recording under way has
 * no hike yet to take photos or places, and a stopped one kept for a later launch lets no new one
 * start.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingViewModelTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /**
     * The journal holds a recording kept for a launch that can open the library, which a new one
     * would replace: neither the screen's Start nor a Record from the map asks for location or
     * starts anything until it is saved.
     */
    @Test
    fun aKeptRecordingLetsNoStartThrough() = runTest {
        val controller = FakeRecordingController().apply {
            setSessionState(RecordingSessionState(libraryUnavailable = true, keptRecording = KeptRecording("kept")))
        }
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart() }
        val viewModel = recordingViewModel(controller, entryCoordinator)
        viewModel.takeStartsWhileResumed()
        val collector = launch { viewModel.uiState.collect {} }

        advanceUntilIdle()
        viewModel.onAction(RecordingAction.Start)
        advanceUntilIdle()

        assertThat(controller.startCount).isEqualTo(0)
        assertThat(viewModel.locationRequests.request.value).isNull()
        assertThat(controller.state.value.keptRecording?.sessionId).isEqualTo("kept")
        collector.cancel()
    }

    /** A recording on a launch that could not open the library has no hike to take a photo or place. */
    @Test
    fun aRecordingOnATemporaryLaunchOffersNoPhotoPlaceOrPlaceTip() = runTest {
        val controller = FakeRecordingController().apply { keepsStopsUnsaved = true }
        val photoCapture = PhotoCaptureController()
        val viewModel = recordingViewModel(
            controller,
            RecordingEntryCoordinator(),
            photoCapture,
            FakeFirstRunTipsRepository(initialEnabled = true)
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 10.0, pointCount = 1))
            advanceUntilIdle()

            val recording = expectMostRecentItem()
            assertThat(recording.session.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(recording.showAddPlaceTip).isFalse()
            assertThat(recording.sheetContextActions {}.showPhotoActions).isFalse()
            assertThat(photoCapture.activeSubject.value).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun recordingViewModel(
        controller: FakeRecordingController,
        entryCoordinator: RecordingEntryCoordinator,
        photoCapture: PhotoCaptureController = PhotoCaptureController(),
        tips: FakeFirstRunTipsRepository = FakeFirstRunTipsRepository()
    ) = RecordingViewModel(
        recordingController = controller,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        recordingEntryCoordinator = entryCoordinator,
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = tips,
        mapClaimCoordinator = MapClaimCoordinator(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = photoCapture,
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
        motionSensorAccess = FakeMotionSensorAccess(),
        savedState = SavedStateHandle()
    )
}
