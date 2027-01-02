package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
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

/** The start, or the resume of a paused recording, that waits while Android asks for location. */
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
        viewModel.takeStartsWhileResumed()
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
        viewModel.takeStartsWhileResumed()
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

    @Test
    fun aClosingEntryLeavesTheQuestionToTheScreenOpenedForIt() = runTest {
        val entry = RecordingEntryCoordinator()
        val closing = viewModel(SavedStateHandle(), entry)
        val starts = closing.takeStartsWhileResumed()
        advanceUntilIdle()
        starts.cancel()
        entry.requestAutoStart()
        advanceUntilIdle()
        assertThat(entry.pendingAutoStart.value).isTrue()
        assertThat(closing.locationRequests.request.value).isNull()

        val opened = viewModel(SavedStateHandle(), entry)
        opened.takeStartsWhileResumed()
        advanceUntilIdle()
        assertThat(opened.locationRequests.request.value).isNotNull()
        assertThat(entry.pendingAutoStart.value).isFalse()
        opened.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()
        assertThat(controller.startCount).isEqualTo(1)
    }

    @Test
    fun resumeAndTryAgainAskForTheLocationAPausedRecordingHasLostAndOnlyWhenTapped() = runTest {
        for (action in listOf(RecordingAction.Resume, RecordingAction.TryAgain)) {
            pausedWithoutLocation("rec-paused")
            val viewModel = viewModel(SavedStateHandle())
            advanceUntilIdle()
            assertThat(viewModel.locationRequests.request.value).isNull()

            viewModel.onAction(action)
            advanceUntilIdle()
            assertThat(viewModel.locationRequests.request.value).isNotNull()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

            controller.grantedFinePermission = true
            viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
            advanceUntilIdle()
            assertThat(controller.state.value.isCapturingFixes).isTrue()
            assertThat(controller.state.value.sessionId).isEqualTo("rec-paused")
            assertThat(controller.startCount).isEqualTo(0)
        }
    }

    @Test
    fun aRefusedResumeStaysPausedAndSaysWhyUntilTheHikerTapsAgain() = runTest {
        pausedWithoutLocation("rec-paused")
        val viewModel = viewModel(SavedStateHandle())
        viewModel.onAction(RecordingAction.TryAgain)
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = false))
        advanceUntilIdle()

        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(controller.state.value.failure).isEqualTo(RecordingFailure.LocationDenied)
        assertThat(controller.startCount).isEqualTo(0)
        assertThat(viewModel.locationRequests.request.value).isNull()
    }

    @Test
    fun anAnswerThatOutlivedTheProcessResumesTheRecordingTheLaunchBringsBack() = runTest {
        pausedWithoutLocation("rec-paused")
        val restoredState = askedToResumeBeforeTheProcessEnded()
        controller.setSessionState(RecordingSessionState())
        controller.sessionRecoveredAtLaunch =
            RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "rec-paused")

        controller.grantedFinePermission = true
        viewModel(restoredState).onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()

        assertThat(controller.state.value.isCapturingFixes).isTrue()
        assertThat(controller.startCount).isEqualTo(0)
    }

    @Test
    fun anAnswerForOneRecordingNeitherResumesAnotherNorStartsOne() = runTest {
        pausedWithoutLocation("rec-asked")
        val restoredState = askedToResumeBeforeTheProcessEnded()
        controller.grantedFinePermission = true
        for (now in listOf(RecordingSessionState(RecordingPhase.PAUSED, "rec-other"), RecordingSessionState())) {
            controller.setSessionState(now)
            viewModel(SavedStateHandle(restoredState.keys().associateWith { restoredState.get<Any>(it) }))
                .onAction(RecordingAction.PermissionResult(grantedFine = true))
            advanceUntilIdle()
            assertThat(controller.state.value.isCapturingFixes).isFalse()
        }
        assertThat(controller.resumeCount).isEqualTo(0)
        assertThat(controller.startCount).isEqualTo(0)
    }

    private fun pausedWithoutLocation(sessionId: String) {
        controller.grantedFinePermission = false
        controller.setSessionState(
            RecordingSessionState(
                phase = RecordingPhase.PAUSED,
                sessionId = sessionId,
                failure = RecordingFailure.LocationDenied
            )
        )
    }

    /** What the system keeps of a screen whose process ended behind Android's dialog. */
    private fun askedToResumeBeforeTheProcessEnded(): SavedStateHandle {
        val savedState = SavedStateHandle()
        viewModel(savedState).onAction(RecordingAction.Resume)
        return SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) })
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
