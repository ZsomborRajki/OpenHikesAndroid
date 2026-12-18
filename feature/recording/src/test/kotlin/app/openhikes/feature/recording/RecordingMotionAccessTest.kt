package app.openhikes.feature.recording

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.UserSettings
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

/**
 * The recording screen asks once, in context, for the physical activity permission Auto-Pause's
 * motion sensors need, and never where it would not help.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingMotionAccessTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun asksForMotionAccessOnceWhileRecordingWithAutoPauseOn() = runTest {
        val controller = FakeRecordingController()
        val settings = FakeUserSettingsRepository()
        val access = FakeMotionSensorAccess(granted = false)
        val viewModel = recordingViewModel(controller, settings, access)

        viewModel.uiState.test {
            assertThat(awaitItem().askForMotionAccess).isFalse()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().askForMotionAccess).isTrue()

            viewModel.onAction(RecordingAction.MotionAccessAsked)
            advanceUntilIdle()
            assertThat(settings.currentSettings.motionAccessAsked).isTrue()
            assertThat(expectMostRecentItem().askForMotionAccess).isFalse()

            viewModel.onAction(RecordingAction.MotionAccessAnswered)
            assertThat(access.refreshCount).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun neverAsksForMotionAccessWithAutoPauseOffOrAccessAlreadyGiven() = runTest {
        val autoPauseOff = recordingViewModel(
            controller = FakeRecordingController(),
            settings = FakeUserSettingsRepository(UserSettings(autoPauseEnabled = false)),
            access = FakeMotionSensorAccess(granted = false)
        )
        val alreadyGiven = recordingViewModel(
            controller = FakeRecordingController(),
            settings = FakeUserSettingsRepository(),
            access = FakeMotionSensorAccess(granted = true)
        )
        val noStepCounter = recordingViewModel(
            controller = FakeRecordingController(),
            settings = FakeUserSettingsRepository(),
            access = FakeMotionSensorAccess(granted = false, isSupported = false)
        )

        for (viewModel in listOf(autoPauseOff, alreadyGiven, noStepCounter)) {
            viewModel.uiState.test {
                awaitItem()
                viewModel.onAction(RecordingAction.Start)
                advanceUntilIdle()
                assertThat(expectMostRecentItem().askForMotionAccess).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    private fun recordingViewModel(
        controller: FakeRecordingController,
        settings: FakeUserSettingsRepository,
        access: FakeMotionSensorAccess
    ) = RecordingViewModel(
        recordingController = controller,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        recordingEntryCoordinator = RecordingEntryCoordinator(),
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = settings,
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        motionSensorAccess = access
    )
}
