package app.openhikes.shell

import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.CapsulePauseControl
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.MapActivityCapsulePolicy
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        recorder.start()
        val draftId = HikeId(checkNotNull(recorder.state.value.sessionId))

        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()

        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(coordinator.recordingPrompt.value.isShowingAnyDialog).isFalse()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingDiscarded(draftId))
    }

    @Test
    fun stopAsksNameForDrawableRecordingAndSavesTypedTitle() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        val draftId = startDrawableRecording(recorder)

        coordinator.onStopRequested(recordingControls(recorder))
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

    /**
     * A launch that could not open the hike library keeps the stopped recording to save later: the
     * capsule's Stop ends it as kept, not saved, and the save it is not asks for no rating.
     */
    @Test
    fun aStopOnALaunchThatCannotOpenTheLibraryEndsTheRecordingKept() = runTest {
        val recorder = FakeRecordingController().apply { keepsStopsUnsaved = true }
        val reviewPrompt = FakeAppReviewPrompt()
        val coordinator = MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, reviewPrompt)
        val draftId = startDrawableRecording(recorder)

        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        coordinator.onRecordingNameDraftChanged("Summit Day")
        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()

        assertThat(recorder.lastCustomName).isEqualTo("Summit Day")
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(recorder.state.value.keptRecording?.sessionId).isEqualTo(draftId.value)
        assertThat(coordinator.recordingPrompt.value.isShowingAnyDialog).isFalse()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(ActivityEnding.RecordingKept)
        assertThat(reviewPrompt.asked).isEmpty()
    }

    @Test
    fun discardFromNameDialogAsksOnceMoreAndDiscardsOnlyWhenConfirmed() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        val draftId = startDrawableRecording(recorder)

        coordinator.onStopRequested(recordingControls(recorder))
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
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        recorder.start()
        val draftId = HikeId(checkNotNull(recorder.state.value.sessionId))

        coordinator.onStopRequested(recordingControls(recorder))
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
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        startDrawableRecording(recorder)

        coordinator.onStopRequested(recordingControls(recorder))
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
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        recorder.stop()
        val thirdId = startDrawableRecording(recorder)

        coordinator.onRecordingSaveConfirmed()
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(thirdId.value)
    }

    @Test
    fun replacementRecordingDuringSettlingOrBeforeDiscardOrStopLockIsNeverAffected() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )

        // 1. Session B replaces empty session A while settledStopDecision is suspended.
        recorder.start()
        val firstControls = recordingControls(recorder)
        val settleGate = CompletableDeferred<Unit>()
        recorder.settledStopGate = settleGate

        coordinator.onStopRequested(firstControls)
        runCurrent()
        recorder.discard()
        val secondId = startDrawableRecording(recorder)
        settleGate.complete(Unit)
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(secondId.value)
        assertThat(coordinator.endingEvent.value).isNull()

        // 2. Session C replaces empty session B2 after settledStopDecision returns END_EMPTY, before discard lock.
        recorder.settledStopGate = null
        recorder.discard()
        recorder.start()
        val emptyControls = recordingControls(recorder)
        val discardGate = CompletableDeferred<Unit>()
        recorder.discardGate = discardGate

        coordinator.onStopRequested(emptyControls)
        runCurrent()
        recorder.discard()
        val thirdId = startDrawableRecording(recorder)
        discardGate.complete(Unit)
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(thirdId.value)
        assertThat(coordinator.endingEvent.value).isNull()

        // 3. Session D replaces session C after save confirmation passes UI check, before stop lock.
        recorder.discardGate = null
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        val preStopGate = CompletableDeferred<Unit>()
        recorder.preStopGate = preStopGate

        coordinator.onRecordingSaveConfirmed()
        runCurrent()
        recorder.discard()
        val fourthId = startDrawableRecording(recorder)
        preStopGate.complete(Unit)
        advanceUntilIdle()

        assertThat(recorder.state.value.isActive).isTrue()
        assertThat(recorder.state.value.sessionId).isEqualTo(fourthId.value)
        assertThat(coordinator.endingEvent.value).isNull()
    }

    @Test
    fun togglePauseMovesRecordingAndIgnoresStaleSessionTap() = runTest {
        val recorder = FakeRecordingController()
        val coordinator = MapActivityCapsuleCoordinator(
            recorder,
            FakeTrailWalkController(),
            this,
            FakeAppReviewPrompt()
        )
        startDrawableRecording(recorder)
        val firstControls = recordingControls(recorder)

        coordinator.onTogglePause(firstControls)
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        coordinator.onTogglePause(recordingControls(recorder))
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        // Replace with a second recording and deliver a delayed Pause tap from the first session.
        recorder.discard()
        val secondId = startDrawableRecording(recorder)
        coordinator.onTogglePause(firstControls)
        advanceUntilIdle()

        assertThat(recorder.state.value.sessionId).isEqualTo(secondId.value)
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    @Test
    fun walkEndNeedsActiveWalkAndEmitsWalkKeptEnding() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(
            FakeRecordingController(),
            walkController,
            this,
            FakeAppReviewPrompt()
        )
        val trailId = HikeId("ridge-loop")

        coordinator.onStopRequested(
            MapActivityCapsuleControls(
                activity = MapActivity.Walk(trailId),
                offersStop = true,
                pause = CapsulePauseControl.PAUSE,
                walkKey = AskedWalkKey(trailId, 1_000L)
            )
        )
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isFalse()

        walkController.startByHand(trailId)
        coordinator.onStopRequested(walkControls(walkController))
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isTrue()
        val walkId = requireNotNull(walkController.sessionState.value.walkId)

        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(walkController.sessionState.value.lastEndedWalk).isNull()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()
        assertThat(coordinator.endingEvent.value?.ending).isEqualTo(
            ActivityEnding.WalkKept(hikeId = trailId, walkId = walkId)
        )
    }

    @Test
    fun shortWalkEndsWithoutSummaryOrRefusalAndRefusedEndShowsAlert() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(
            FakeRecordingController(),
            walkController,
            this,
            FakeAppReviewPrompt()
        )
        val trailId = HikeId("short-loop")

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Discarded
        coordinator.onStopRequested(walkControls(walkController))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isFalse()
        assertThat(coordinator.endingEvent.value).isNull()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()

        walkController.startByHand(trailId)
        walkController.nextEndResult = TrailWalkEnd.Refused
        coordinator.onStopRequested(walkControls(walkController))
        coordinator.onWalkEndConfirmed()
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isTrue()
        coordinator.onDismissWalkEndRefused()
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()
    }

    @Test
    fun staleWalkTapAndDelayedConfirmationLeaveReplacementWalkUntouched() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(
            FakeRecordingController(),
            walkController,
            this,
            FakeAppReviewPrompt()
        )
        val firstTrail = HikeId("ridge-loop")
        val secondTrail = HikeId("valley-loop")

        walkController.startByHand(firstTrail)
        val firstWalkControls = walkControls(walkController)

        // Replacement walk starts on another trail before taps from the old capsule arrive.
        walkController.endWalk()
        walkController.startByHand(secondTrail)

        coordinator.onStopRequested(firstWalkControls)
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isFalse()

        coordinator.onTogglePause(firstWalkControls)
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.walkedHikeId).isEqualTo(secondTrail)
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(coordinator.walkPrompt.value.refusedPhase).isNull()

        // Replacement walk starts on the SAME trail after End confirmation passes UI check, before endWalk lock.
        coordinator.onStopRequested(walkControls(walkController))
        assertThat(coordinator.walkPrompt.value.isAskingEnd).isTrue()
        val endGate = CompletableDeferred<Unit>()
        walkController.endWalkGate = endGate

        coordinator.onWalkEndConfirmed()
        runCurrent()
        walkController.endWalkGate = null
        walkController.endWalk()
        walkController.startByHand(secondTrail)
        val replacementKey = checkNotNull(walkController.sessionState.value.activeWalkKey)
        endGate.complete(Unit)
        advanceUntilIdle()

        assertThat(walkController.sessionState.value.isWalkActive).isTrue()
        assertThat(walkController.sessionState.value.activeWalkKey).isEqualTo(replacementKey)
        assertThat(coordinator.walkPrompt.value.isEndRefused).isFalse()
        assertThat(coordinator.endingEvent.value).isNull()
    }

    @Test
    fun aRecordingThatCannotResumeSaysSoAndStaysPaused() = runTest {
        val recorder = FakeRecordingController()
        val coordinator =
            MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, FakeAppReviewPrompt())
        recorder.start()
        recorder.pause()

        recorder.refusesNextResume = true
        coordinator.onTogglePause(recordingControls(recorder))
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(coordinator.walkPrompt.value.refusedPhase).isEqualTo(TrailWalkPhase.FOLLOWING)

        coordinator.onDismissWalkPhaseRefused()
        coordinator.onTogglePause(recordingControls(recorder))
        advanceUntilIdle()
        assertThat(recorder.state.value.phase).isNotEqualTo(RecordingPhase.PAUSED)
        assertThat(coordinator.walkPrompt.value.refusedPhase).isNull()
    }

    @Test
    fun walkTogglePauseMovesWalkAndReportsRefusalsOrPermissionIssues() = runTest {
        val walkController = FakeTrailWalkController()
        val coordinator = MapActivityCapsuleCoordinator(
            FakeRecordingController(),
            walkController,
            this,
            FakeAppReviewPrompt()
        )
        val trailId = HikeId("valley-trail")
        walkController.startByHand(trailId)

        coordinator.onTogglePause(walkControls(walkController))
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        walkController.nextResumeResult = false
        coordinator.onTogglePause(walkControls(walkController))
        advanceUntilIdle()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isEqualTo(TrailWalkPhase.FOLLOWING)
        coordinator.onDismissWalkPhaseRefused()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isNull()

        walkController.onLocationPermissionDenied(hasCoarse = true)
        walkController.nextResumeResult = false
        coordinator.onTogglePause(walkControls(walkController))
        advanceUntilIdle()
        assertThat(coordinator.walkPermissionIssue.value).isEqualTo(TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED)
        coordinator.onDismissWalkPermissionIssue()
        assertThat(coordinator.walkPermissionIssue.value).isNull()
        assertThat(walkController.sessionState.value.permissionIssue).isNull()

        coordinator.onTogglePause(walkControls(walkController))
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        walkController.nextPauseResult = false
        coordinator.onTogglePause(walkControls(walkController))
        advanceUntilIdle()
        assertThat(coordinator.walkPrompt.value.refusedPhase).isEqualTo(TrailWalkPhase.PAUSED)
    }

    @Test
    fun theNameQuestionGoesWithTheRecordingSavedFromTheTileUnderIt() = runTest {
        val recorder = FakeRecordingController()
        val coordinator =
            MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, FakeAppReviewPrompt())
        val closing = launch { coordinator.closeQuestionsAnsweredElsewhere() }
        startDrawableRecording(recorder)
        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()
        coordinator.onRecordingNameDraftChanged("Summit Day")
        advanceUntilIdle()
        assertThat(coordinator.recordingPrompt.value.nameDraft).isEqualTo("Summit Day")

        recorder.stop()
        advanceUntilIdle()

        assertThat(coordinator.recordingPrompt.value.isShowingAnyDialog).isFalse()
        closing.cancel()
    }

    @Test
    fun theNameQuestionAfterAFailedStopHoldsTheNameTypedBefore() = runTest {
        val recorder = FakeRecordingController()
        val coordinator =
            MapActivityCapsuleCoordinator(recorder, FakeTrailWalkController(), this, FakeAppReviewPrompt())
        startDrawableRecording(recorder)
        recorder.failsNextStopWrite = true
        recorder.stop(customName = "Summit Day", offeredTitle = "Morning Hike")
        recorder.dismissFailure()

        coordinator.onStopRequested(recordingControls(recorder))
        advanceUntilIdle()

        assertThat(coordinator.recordingPrompt.value.nameDraft).isEqualTo("Summit Day")
        assertThat(coordinator.recordingPrompt.value.offeredTitle).isNotEqualTo("Summit Day")
    }

    private fun recordingControls(recorder: FakeRecordingController): MapActivityCapsuleControls {
        val session = recorder.state.value
        return checkNotNull(
            MapActivityCapsulePolicy.resolveControls(
                recordingActive = session.isActive,
                recordingOnTop = false,
                recordingPhase = session.phase,
                recordingStoppable = session.isStoppable,
                recordingHasSession = session.sessionStartedAtEpochMillis != null,
                walkedHikeId = null,
                walkPhase = null,
                hikeOnTop = null,
                recordingSessionId = session.sessionId
            )
        )
    }

    private fun walkControls(walkController: FakeTrailWalkController): MapActivityCapsuleControls {
        val walk = walkController.sessionState.value
        return checkNotNull(
            MapActivityCapsulePolicy.resolveControls(
                recordingActive = false,
                recordingOnTop = false,
                recordingPhase = RecordingPhase.IDLE,
                recordingStoppable = false,
                recordingHasSession = false,
                walkedHikeId = walk.walkedHikeId,
                walkPhase = walk.phase,
                hikeOnTop = null,
                walkStartedAtEpochMillis = walk.walkStartedAtEpochMillis
            )
        )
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
