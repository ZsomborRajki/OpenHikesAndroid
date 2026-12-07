package app.openhikes.shell

import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapActivityCapsuleCoordinatorTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun stopEndsEmptyRecordingImmediatelyWithoutDialogAndEmitsDiscardedEnding() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        recorder.start()
        val draftId = HikeId(checkNotNull(recorder.state.value.sessionId))

        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(coordinator.recordingPrompt.value.isShowingAnyDialog).isFalse()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingDiscarded(draftId))
    }

    @Test
    fun stopAsksNameForDrawableRecordingAndSavesTypedTitle() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        val draftId = startDrawableRecording(recorder)

        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()

        val prompt = coordinator.recordingPrompt.value
        assertThat(prompt.step).isEqualTo(RecordingStopStep.ASK_NAME)
        assertThat(prompt.offeredTitle).isNotEmpty()
        assertThat(prompt.nameDraft).isEqualTo(prompt.offeredTitle)
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        coordinator.onRecordingNameDraftChanged("Summit Day")
        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()

        assertThat(recorder.lastCustomName).isEqualTo("Summit Day")
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(recorder.completedSave.value).isNull()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingSaved(draftId))
    }

    @Test
    fun discardFromNameDialogAsksOnceMoreAndDiscardsOnlyWhenConfirmed() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        val draftId = startDrawableRecording(recorder)

        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()
        coordinator.onRecordingDiscardFromNameDialog()

        assertThat(coordinator.recordingPrompt.value.step).isNull()
        assertThat(coordinator.recordingPrompt.value.isConfirmingDiscard).isTrue()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        coordinator.onRecordingDiscardConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingDiscarded(draftId))
    }

    @Test
    fun stopWithKeepsakesOnShortRecordingAsksBeforeDiscarding() = runTest {
        val recorder = FakeRecordingController().apply { holdsKeepsakesForStop = true }
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        recorder.start()
        val draftId = HikeId(checkNotNull(recorder.state.value.sessionId))

        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()

        assertThat(coordinator.recordingPrompt.value.step).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
        assertThat(recorder.state.value.isActive).isTrue()

        coordinator.onRecordingDiscardConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingDiscarded(draftId))
    }

    @Test
    fun staleRecordingStopAnswerLeavesReplacementSessionUntouched() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        startDrawableRecording(recorder)

        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()
        assertThat(coordinator.recordingPrompt.value.step).isEqualTo(RecordingStopStep.ASK_NAME)

        // Original session finishes externally and a replacement recording begins.
        recorder.stop()
        val replacementId = startDrawableRecording(recorder)

        coordinator.onRecordingDiscardFromNameDialog()
        coordinator.onRecordingDiscardConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(replacementId.value)

        // Re-verify stale save is also dropped.
        coordinator.onStopRequested(MapActivity.Recording)
        advanceUntilIdle()
        recorder.stop()
        val thirdId = startDrawableRecording(recorder)

        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(thirdId.value)
    }

    @Test
    fun togglePauseMovesRecordingBetweenActiveAndPaused() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this)
        startDrawableRecording(recorder)

        coordinator.onTogglePause(MapActivity.Recording)
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        coordinator.onTogglePause(MapActivity.Recording)
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun walkEndNeedsActiveWalkAndEmitsWalkKeptEnding() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(FakeRecordingController(), walkController, this)
        val trailId = HikeId("ridge-loop")

        coordinator.onStopRequested(MapActivity.Walk(trailId))
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isFalse()

        walkController.startByHand(trailId)
        coordinator.onStopRequested(MapActivity.Walk(trailId))
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isTrue()

        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(walkController.sessionState.value.lastEndedWalk).isNull()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(
            ActivityEnding.WalkKept(hikeId = trailId, walkId = "fake-walk-ridge-loop")
        )
    }

    @Test
    fun shortWalkEndsWithoutSummaryOrRefusalAndRefusedEndShowsAlert() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(FakeRecordingController(), walkController, this)
        val trailId = HikeId("short-loop")

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Discarded
        coordinator.onStopRequested(MapActivity.Walk(trailId))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(coordinator.endingEvent.value).isNull()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Refused
        coordinator.onStopRequested(MapActivity.Walk(trailId))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isTrue()
        coordinator.onDismissWalkEndRefused()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()
    }

    @Test
    fun staleWalkEndAnswerLeavesReplacementWalkUntouched() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(FakeRecordingController(), walkController, this)
        val trailId = HikeId("ridge-loop")

        walkController.startByHand(trailId)
        coordinator.onStopRequested(MapActivity.Walk(trailId))
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isTrue()

        // First walk ends externally and a second walk starts along the same trail.
        walkController.endWalk()
        walkController.startByHand(trailId)

        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(walkController.sessionState.value.walkedHikeId).isEqualTo(trailId)
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun walkTogglePauseMovesWalkAndReportsRefusalsOrPermissionIssues() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(FakeRecordingController(), walkController, this)
        val trailId = HikeId("valley-trail")
        walkController.startByHand(trailId)

        coordinator.onTogglePause(MapActivity.Walk(trailId))
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        walkController.nextResumeResult = false
        coordinator.onTogglePause(MapActivity.Walk(trailId))
        advanceUntilIdle()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isEqualTo(TrailWalkPhase.FOLLOWING)
        coordinator.onDismissWalkPhaseRefused()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isNull()

        walkController.onLocationPermissionDenied(hasCoarse = true)
        walkController.nextResumeResult = false
        coordinator.onTogglePause(MapActivity.Walk(trailId))
        advanceUntilIdle()
        assertThat(coordinator.walkPermissionIssue.value).isEqualTo(TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED)
        coordinator.onDismissWalkPermissionIssue()
        assertThat(coordinator.walkPermissionIssue.value).isNull()
        assertThat(walkController.sessionState.value.permissionIssue).isNull()

        coordinator.onTogglePause(MapActivity.Walk(trailId))
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        walkController.nextPauseResult = false
        coordinator.onTogglePause(MapActivity.Walk(trailId))
        advanceUntilIdle()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isEqualTo(TrailWalkPhase.PAUSED)
    }

    private suspend fun startDrawableRecording(recorder: FakeRecordingController): HikeId {
        recorder.start()
        val id = HikeId(checkNotNull(recorder.state.value.sessionId))
        recorder.emitStats(RecordingStatsSnapshot(distanceMeters = 180.0, pointCount = 2))
        recorder.emitTrace(
            RecordingTraceSnapshot(
                hikeId = id,
                points = listOf(
                    RouteCoordinate(latitude = 47.71842, longitude = 12.83177),
                    RouteCoordinate(latitude = 47.71920, longitude = 12.83090)
                )
            )
        )
        return id
    }
}
