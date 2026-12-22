package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The start that waits while Android asks for location. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingLocationRequestViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controller = FakeRecordingController()

    @Test
    fun aStartWaitingForLocationOutlivesTheProcessAndIsAnsweredOnce() = runTest {
        val savedState = SavedStateHandle()
        viewModel(savedState).onAction(RecordingAction.Start)
        advanceUntilIdle()
        assertThat(controller.startCount).isEqualTo(0)

        val restored = viewModel(SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) }))
        repeat(2) {
            restored.onAction(RecordingAction.PermissionResult(grantedFine = true))
            advanceUntilIdle()
        }

        assertThat(controller.startCount).isEqualTo(1)
    }

    @Test
    fun tappingStartWhileAHandedOverWalkWaitsKeepsItsSeed() = runTest {
        val seed = RecordingSeed(
            startedAtEpochMillis = 1_000L,
            points = listOf(RecordingPoint(47.0, 12.0, 1_000L, 10.0, flags = RecordingPointFlags.CARRIED))
        )
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart(carrying = seed) }
        val viewModel = viewModel(SavedStateHandle(), entryCoordinator)
        advanceUntilIdle()

        viewModel.onAction(RecordingAction.Start)
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()

        assertThat(controller.startSeeds).containsExactly(seed)
    }

    @Test
    fun aStartTheHikerLeftForSomethingElseIsOverAndTheNextOneKeepsItsSeed() = runTest {
        val seed = RecordingSeed(
            startedAtEpochMillis = 1_000L,
            points = listOf(RecordingPoint(47.0, 12.0, 1_000L, 10.0, flags = RecordingPointFlags.CARRIED))
        )
        val gate = MapFocusGate()
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart(carrying = seed) }
        val viewModel = viewModel(SavedStateHandle(), entryCoordinator, gate)
        advanceUntilIdle()
        assertThat(viewModel.locationRequests.takeQuestion()).isTrue()

        gate.noteChoice()
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()
        assertThat(controller.startCount).isEqualTo(0)

        viewModel.onAction(RecordingAction.Start)
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()
        assertThat(controller.startSeeds).containsExactly(seed)
    }

    private fun viewModel(
        savedState: SavedStateHandle,
        entryCoordinator: RecordingEntryCoordinator = RecordingEntryCoordinator(),
        mapFocusGate: MapFocusGate = MapFocusGate()
    ) = RecordingViewModel(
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
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        motionSensorAccess = FakeMotionSensorAccess(),
        savedState = savedState,
        mapFocusGate = mapFocusGate
    )
}
