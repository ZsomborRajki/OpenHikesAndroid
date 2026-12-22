package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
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
 * The recording screen offers Auto-Pause's motion sensors from a chip once a recording is under
 * way, explains them in the app, and puts up Android's prompt only after the hiker chooses to
 * continue: never by itself, and never alongside the location and notification prompts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingMotionAccessTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theChipWaitsForTheFirstFixAndNothingIsPutUpByItself() = runTest {
        val controller = FakeRecordingController()
        val viewModel =
            recordingViewModel(controller, FakeUserSettingsRepository(), FakeMotionSensorAccess(granted = false))

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            val waiting = expectMostRecentItem()
            assertThat(waiting.offerMotionAccess).isFalse()
            assertThat(waiting.requestMotionAccess).isFalse()

            controller.emitStats(RecordingStatsSnapshot(pointCount = 1))
            advanceUntilIdle()
            val recording = expectMostRecentItem()
            assertThat(recording.offerMotionAccess).isTrue()
            assertThat(recording.sheetContextActions {}.showMotionSensors).isTrue()
            assertThat(recording.showMotionAccessDisclosure).isFalse()
            assertThat(recording.requestMotionAccess).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun nothingIsOfferedWhileTheLocationPromptIsUpOrBeforeTheRecordingIsUnderWay() = runTest {
        val controller = FakeRecordingController()
        val viewModel = recordingViewModel(
            controller = controller,
            settings = FakeUserSettingsRepository(),
            access = FakeMotionSensorAccess(granted = false),
            simulatedLocation = false
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            val locationPrompt = viewModel.uiState.value
            assertThat(viewModel.locationRequests.request.value).isNotNull()
            assertThat(locationPrompt.offerMotionAccess).isFalse()
            assertThat(locationPrompt.requestMotionAccess).isFalse()

            // The location (and notification) prompt is answered: the recording starts, and no
            // further prompt follows it.
            viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
            advanceUntilIdle()
            val started = expectMostRecentItem()
            assertThat(viewModel.locationRequests.request.value).isNull()
            assertThat(started.offerMotionAccess).isFalse()
            assertThat(started.requestMotionAccess).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun androidsPromptComesOnlyAfterTheHikerContinuesFromTheExplanation() = runTest {
        val controller = FakeRecordingController()
        val settings = FakeUserSettingsRepository()
        val access = FakeMotionSensorAccess(granted = false)
        val viewModel = recordingViewModel(controller, settings, access)

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            controller.emitStats(RecordingStatsSnapshot(pointCount = 1))
            advanceUntilIdle()

            viewModel.onAction(RecordingAction.OpenMotionAccess)
            advanceUntilIdle()
            val explaining = expectMostRecentItem()
            assertThat(explaining.showMotionAccessDisclosure).isTrue()
            assertThat(explaining.requestMotionAccess).isFalse()

            viewModel.onAction(RecordingAction.MotionAccessContinue)
            advanceUntilIdle()
            val asking = expectMostRecentItem()
            assertThat(asking.showMotionAccessDisclosure).isFalse()
            assertThat(asking.requestMotionAccess).isTrue()
            assertThat(asking.offerMotionAccess).isFalse()
            assertThat(settings.currentSettings.motionAccessAsked).isTrue()
            assertThat(settings.currentSettings.motionDisclosureAcceptedVersion)
                .isEqualTo(MotionSensorsDisclosure.CURRENT_VERSION)

            viewModel.onAction(RecordingAction.MotionAccessPromptShown)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().requestMotionAccess).isFalse()
            viewModel.onAction(RecordingAction.MotionAccessAnswered)
            assertThat(access.refreshCount).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun notNowDeclinesWithoutAPromptAndTheRecordingGoesOnAsItIs() = runTest {
        val controller = FakeRecordingController()
        val settings = FakeUserSettingsRepository()
        val viewModel = recordingViewModel(controller, settings, FakeMotionSensorAccess(granted = false))

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            controller.emitStats(RecordingStatsSnapshot(pointCount = 1))
            advanceUntilIdle()
            viewModel.onAction(RecordingAction.OpenMotionAccess)
            viewModel.onAction(RecordingAction.MotionAccessNotNow)
            advanceUntilIdle()

            val declined = expectMostRecentItem()
            assertThat(declined.showMotionAccessDisclosure).isFalse()
            assertThat(declined.requestMotionAccess).isFalse()
            assertThat(declined.offerMotionAccess).isFalse()
            assertThat(declined.session.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(settings.currentSettings.motionAccessAsked).isTrue()
            assertThat(settings.currentSettings.motionDisclosureAcceptedVersion).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun closingTheExplanationIsNoAnswerEitherWay() = runTest {
        val controller = FakeRecordingController()
        val settings = FakeUserSettingsRepository()
        val viewModel = recordingViewModel(controller, settings, FakeMotionSensorAccess(granted = false))

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            controller.emitStats(RecordingStatsSnapshot(pointCount = 1))
            advanceUntilIdle()
            viewModel.onAction(RecordingAction.OpenMotionAccess)
            viewModel.onAction(RecordingAction.DismissMotionAccess)
            advanceUntilIdle()

            val closed = expectMostRecentItem()
            assertThat(closed.showMotionAccessDisclosure).isFalse()
            assertThat(closed.requestMotionAccess).isFalse()
            assertThat(closed.offerMotionAccess).isTrue()
            assertThat(settings.currentSettings.motionAccessAsked).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun neverOfferedWithAutoPauseOffAccessAlreadyGivenOrNoStepCounter() = runTest {
        val cases = listOf(
            FakeUserSettingsRepository(UserSettings(autoPauseEnabled = false)) to
                FakeMotionSensorAccess(granted = false),
            FakeUserSettingsRepository() to FakeMotionSensorAccess(granted = true),
            FakeUserSettingsRepository() to FakeMotionSensorAccess(granted = false, isSupported = false)
        )

        for ((settings, access) in cases) {
            val controller = FakeRecordingController()
            val viewModel = recordingViewModel(controller, settings, access)
            viewModel.uiState.test {
                awaitItem()
                viewModel.onAction(RecordingAction.Start)
                advanceUntilIdle()
                controller.emitStats(RecordingStatsSnapshot(pointCount = 1))
                advanceUntilIdle()
                assertThat(expectMostRecentItem().offerMotionAccess).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    private fun recordingViewModel(
        controller: FakeRecordingController,
        settings: FakeUserSettingsRepository,
        access: FakeMotionSensorAccess,
        simulatedLocation: Boolean = true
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
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = simulatedLocation)),
        motionSensorAccess = access,
        savedState = SavedStateHandle()
    )
}
