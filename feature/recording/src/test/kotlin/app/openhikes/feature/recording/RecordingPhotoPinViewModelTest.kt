package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.RecordingRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The pins of the photos taken while the recording runs. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingPhotoPinViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val photo = HikePhoto(
        id = "photo",
        hikeId = HikeId("rec"),
        capturedAtEpochMillis = 1_000L,
        coordinate = GeoCoordinate(47.7185, 12.8318)
    )
    private val draft = Hike(
        id = photo.hikeId,
        title = "Recording",
        distanceMeters = 0.0,
        dateEpochMillis = 0L,
        photos = listOf(photo)
    )

    @Test
    fun deletingTheSelectedPhotoClosesThePreviewAndKeepsTheOtherPin() = runTest {
        val other = photo.copy(id = "other", coordinate = GeoCoordinate(47.72, 12.83))
        val repository = FakeHikeRepository(listOf(draft.copy(photos = listOf(photo, other))))
        val overlay = TrailPhotosOverlayState()
        recordingViewModel(repository, overlay)
        advanceUntilIdle()
        requireNotNull(overlay.claimFor(RecordingRoute)?.handler).onTapPhotoPin(photo.id)
        assertThat(overlay.claimFor(RecordingRoute)?.overlay?.selectedPinId).isEqualTo(photo.id)

        repository.removePhoto(draft.id, photo.id).getOrThrow()
        advanceUntilIdle()
        val remaining = requireNotNull(overlay.claimFor(RecordingRoute)).overlay
        assertThat(remaining.pins.single().id).isEqualTo(other.id)
        assertThat(remaining.selectedPinId).isNull()
    }

    @Test
    fun photoPreviewStaysOpenAcrossClockChangesUntilTheSecondTap() = runTest {
        val photosOverlayState = TrailPhotosOverlayState()
        val repository = FakeHikeRepository(listOf(draft))
        val viewModel = recordingViewModel(repository, photosOverlayState)
        viewModel.onClockPreferenceChanged(false)
        advanceUntilIdle()
        val handler = requireNotNull(photosOverlayState.claimFor(RecordingRoute)?.handler)

        handler.onTapPhotoPin(photo.id)
        val opened = requireNotNull(photosOverlayState.claimFor(RecordingRoute)).overlay
        assertThat(opened.selectedPin?.id).isEqualTo(photo.id)

        viewModel.onClockPreferenceChanged(true)
        advanceUntilIdle()
        val refreshed = requireNotNull(photosOverlayState.claimFor(RecordingRoute)).overlay
        assertThat(refreshed.selectedPin?.id).isEqualTo(photo.id)
        assertThat(refreshed.selectionToken).isEqualTo(opened.selectionToken)
        assertThat(refreshed.selectedPin?.spokenLabel).isNotEqualTo(opened.selectedPin?.spokenLabel)

        handler.onTapPhotoPin(photo.id)
        assertThat(photosOverlayState.claimFor(RecordingRoute)?.overlay?.selectedPin).isNull()
    }

    private fun recordingViewModel(repo: FakeHikeRepository, overlay: TrailPhotosOverlayState) = RecordingViewModel(
        recordingController = FakeRecordingController().apply {
            setSessionState(RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = draft.id.value))
        },
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        recordingEntryCoordinator = RecordingEntryCoordinator(),
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = overlay,
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
        motionSensorAccess = FakeMotionSensorAccess(),
        savedState = SavedStateHandle()
    )
}
