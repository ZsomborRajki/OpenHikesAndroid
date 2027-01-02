package app.openhikes.shell

import app.openhikes.core.common.AppReviewPrompt
import app.openhikes.core.common.walkWasEndedAndSaved
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingKeptException
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkPhaseChange
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.CapsulePauseControl
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapActivityCapsuleControls
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopPromptState
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.WalkEndPromptState
import app.openhikes.core.ui.navigation.HoldsBackRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Pause/Resume and Stop/End confirmation flows triggered from the floating Map Activity
 * Capsule, preserving stale-session and stale-walk guards and emitting consumed [ActivityEndingEvent]
 * navigation outcomes for the adaptive shell. A walk that ended by itself comes the same way,
 * whatever screen is open ([followWalksThatEndThemselves]).
 *
 * A recording the hiker saves from the capsule's name question, and a walk its *End and Save Hike*
 * kept once it covered its trail, ask [appReviewPrompt] for the store's rating prompt. An open form
 * outlasts the activity it was opened during and may put up a question at any moment, such as a photo
 * that could not be attached, so nothing is asked while there is one ([onScreensShown]), or later.
 */
@Suppress("TooManyFunctions")
internal class MapActivityCapsuleCoordinator(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val scope: CoroutineScope,
    private val appReviewPrompt: AppReviewPrompt
) {
    private val recordingPromptState = MutableStateFlow(RecordingStopPromptState())
    private val walkPromptState = MutableStateFlow(WalkEndPromptState())
    private val walkPermissionIssueState = MutableStateFlow<TrailWalkPermissionIssue?>(null)
    private val endingEventState = MutableStateFlow<ActivityEndingEvent?>(null)
    private var isSettlingRecordingStop: Boolean = false
    private var nextEndingToken: Long = 1L
    var isFormOpen: Boolean = false
        private set

    val recordingPrompt: StateFlow<RecordingStopPromptState> = recordingPromptState.asStateFlow()
    val walkPrompt: StateFlow<WalkEndPromptState> = walkPromptState.asStateFlow()
    val walkPermissionIssue: StateFlow<TrailWalkPermissionIssue?> = walkPermissionIssueState.asStateFlow()
    val endingEvent: StateFlow<ActivityEndingEvent?> = endingEventState.asStateFlow()

    /** The shell shows [screens] now, the open ones that are covered included. */
    fun onScreensShown(screens: List<Any>) {
        isFormOpen = screens.any { it is HoldsBackRoute }
    }

    /**
     * Runs for as long as the shell does. An [ENDED][TrailWalkEndReason.ENDED] walk is left to
     * whoever ended it. The engine keeps the walk until its [endingEvent] is consumed, so one that
     * finished behind a closed shell is told by the next.
     */
    suspend fun followWalksThatEndThemselves() {
        trailWalkController.sessionState.map { it.lastEndedWalk }.distinctUntilChanged().collect { walk ->
            val ending = when (walk?.endReason) {
                TrailWalkEndReason.REACHED_END -> ActivityEnding.TrailFinished(walk.hikeId, walk.id)
                TrailWalkEndReason.ROUTE_CHANGED -> ActivityEnding.TrailRedrawn(walk.hikeId, walk.id)
                else -> return@collect
            }
            // Its End question has nothing left to end.
            val endedWalk = AskedWalkKey(walk.hikeId, walk.startedAtEpochMillis)
            walkPromptState.update { if (it.isStillAskedFor(endedWalk)) it.dismissAskEnd() else it }
            emitEnding(ending)
        }
    }

    /**
     * Runs for as long as the shell does, and takes down a question about a recording that was stopped
     * or discarded elsewhere, such as from the Quick Settings tile or the watch: its Save would do nothing.
     */
    suspend fun closeQuestionsAnsweredElsewhere() {
        merge(recordingController.state, recordingPromptState).collect {
            // Read now: a state that waited for its turn may be older than the question.
            val session = recordingController.state.value
            recordingPromptState.update { prompt -> prompt.whileAnswerable(session.sessionId, session.isStoppable) }
        }
    }

    fun onStopRequested(controls: MapActivityCapsuleControls) {
        when (controls.activity) {
            MapActivity.Recording -> requestRecordingStop(controls.recordingSessionId)
            is MapActivity.Walk -> requestWalkEnd(controls.walkKey)
        }
    }

    fun onTogglePause(controls: MapActivityCapsuleControls) {
        when (controls.activity) {
            MapActivity.Recording -> toggleRecordingPause(controls)
            is MapActivity.Walk -> toggleWalkPause(controls)
        }
    }

    fun onRecordingNameDraftChanged(value: String) {
        recordingPromptState.update { it.updateNameDraft(value) }
    }

    fun onRecordingSaveConfirmed() {
        val prompt = recordingPromptState.value
        recordingPromptState.value = prompt.dismiss()
        val askedSessionId = prompt.askedSessionId ?: return
        if (!prompt.isStillAskedFor(recordingController.state.value.sessionId)) return
        scope.launch {
            recordingController.stop(
                customName = prompt.nameDraft,
                offeredTitle = prompt.offeredTitle,
                expectedSessionId = askedSessionId
            ).onSuccess { saved ->
                recordingController.consumeCompletedSave(saved.id)
                emitEnding(ActivityEnding.RecordingSaved(saved.id))
                if (!isFormOpen) appReviewPrompt.ask(AppReviewMoment.RECORDING_NAMED)
            }.onFailure { error ->
                // Kept for a launch that can open the library: no hike to open, and no rating asked
                // after a Save that saved nothing yet.
                if (error is RecordingKeptException) emitEnding(ActivityEnding.RecordingKept)
            }
        }
    }

    fun onRecordingDiscardFromNameDialog() {
        recordingPromptState.update { it.discardInstead() }
    }

    fun onRecordingDiscardConfirmed() {
        val prompt = recordingPromptState.value
        recordingPromptState.value = prompt.dismiss()
        val askedSessionId = prompt.askedSessionId ?: return
        if (!prompt.isStillAskedFor(recordingController.state.value.sessionId)) return
        scope.launch {
            if (recordingController.discardSession(askedSessionId)) {
                emitEnding(ActivityEnding.RecordingDiscarded(HikeId(askedSessionId)))
            }
        }
    }

    fun onDismissRecordingPrompt() {
        recordingPromptState.value = RecordingStopPromptState()
    }

    fun onWalkEndConfirmed() {
        val prompt = walkPromptState.value
        walkPromptState.update { it.dismissAskEnd() }
        val expectedWalk = prompt.askedWalk ?: return
        if (!prompt.isStillAskedFor(trailWalkController.sessionState.value.activeWalkKey)) return
        scope.launch {
            when (val end = trailWalkController.endWalk(expectedWalk)) {
                is TrailWalkEnd.Kept -> {
                    trailWalkController.consumeLastEndedWalk(end.walk.id)
                    emitEnding(ActivityEnding.WalkKept(end.walk.hikeId, end.walk.id))
                    if (!isFormOpen) appReviewPrompt.walkWasEndedAndSaved(end.walk)
                }
                TrailWalkEnd.Discarded,
                TrailWalkEnd.Stale -> Unit
                TrailWalkEnd.Refused -> walkPromptState.update { it.showEndRefused() }
            }
        }
    }

    fun onDismissWalkEndAsk() {
        walkPromptState.update { it.dismissAskEnd() }
    }

    fun onDismissWalkEndRefused() {
        walkPromptState.update { it.dismissEndRefused() }
    }

    /** A Resume did not go through, here or on a reminder: the outing is still paused. */
    fun onResumeRefused() {
        walkPromptState.update { it.showRefusedPhase(TrailWalkPhase.FOLLOWING) }
    }

    fun onDismissWalkPhaseRefused() {
        walkPromptState.update { it.dismissRefusedPhase() }
    }

    fun onDismissWalkPermissionIssue() {
        walkPermissionIssueState.value = null
        trailWalkController.dismissPermissionIssue()
    }

    fun consumeEnding(token: Long) {
        val event = endingEventState.value?.takeIf { it.token == token } ?: return
        endingEventState.value = null
        forgetEndedWalk(event.ending)
    }

    private fun forgetEndedWalk(ending: ActivityEnding?) {
        if (ending is ActivityEnding.WalkEndedItself) trailWalkController.consumeLastEndedWalk(ending.walkId)
    }

    private fun requestRecordingStop(expectedSessionId: String?) {
        if (expectedSessionId == null || isSettlingRecordingStop) return
        scope.launch {
            isSettlingRecordingStop = true
            try {
                val decision = recordingController.settledStopDecision(expectedSessionId) ?: return@launch
                when (decision.step) {
                    RecordingStopStep.ASK_NAME -> {
                        val offered = recordingController.suggestedTitleForSession(decision.sessionId) ?: return@launch
                        if (recordingController.state.value.sessionId == decision.sessionId) {
                            recordingPromptState.value =
                                RecordingStopPromptState().openForName(decision.sessionId, offered, decision.typedName)
                        }
                    }
                    RecordingStopStep.CONFIRM_DISCARD -> {
                        if (recordingController.state.value.sessionId == decision.sessionId) {
                            recordingPromptState.value =
                                RecordingStopPromptState().openConfirmDiscardForShortRecording(decision.sessionId)
                        }
                    }
                    RecordingStopStep.END_EMPTY -> {
                        if (recordingController.discardSession(decision.sessionId)) {
                            emitEnding(ActivityEnding.RecordingDiscarded(HikeId(decision.sessionId)))
                        }
                    }
                }
            } finally {
                isSettlingRecordingStop = false
            }
        }
    }

    private fun toggleRecordingPause(controls: MapActivityCapsuleControls) {
        val expectedSessionId = controls.recordingSessionId ?: return
        val pauseControl = controls.pause ?: return
        scope.launch {
            when (pauseControl) {
                CapsulePauseControl.PAUSE -> recordingController.pause(expectedSessionId)
                CapsulePauseControl.RESUME -> {
                    val refusal = recordingController.resume(expectedSessionId)
                    if (refusal != null && recordingController.state.value.phase == RecordingPhase.PAUSED) {
                        onResumeRefused()
                    }
                }
            }
        }
    }

    private fun requestWalkEnd(expectedWalk: AskedWalkKey?) {
        if (expectedWalk == null || trailWalkController.sessionState.value.activeWalkKey != expectedWalk) return
        walkPromptState.update { it.openAskEnd(expectedWalk) }
    }

    private fun toggleWalkPause(controls: MapActivityCapsuleControls) {
        val expectedWalk = controls.walkKey ?: return
        val pauseControl = controls.pause ?: return
        scope.launch {
            when (pauseControl) {
                CapsulePauseControl.PAUSE -> {
                    if (trailWalkController.pause(expectedWalk) == TrailWalkPhaseChange.REFUSED) {
                        walkPromptState.update { it.showRefusedPhase(TrailWalkPhase.PAUSED) }
                    }
                }
                CapsulePauseControl.RESUME -> when (trailWalkController.resume(expectedWalk)) {
                    TrailWalkPhaseChange.CHANGED,
                    TrailWalkPhaseChange.STALE -> Unit
                    TrailWalkPhaseChange.PERMISSION_DENIED -> {
                        walkPermissionIssueState.value = trailWalkController.sessionState.value.permissionIssue
                    }
                    TrailWalkPhaseChange.REFUSED -> {
                        onResumeRefused()
                    }
                }
            }
        }
    }

    private fun emitEnding(ending: ActivityEnding) {
        // One still waiting gives way to the newer, and must not come back with the next shell.
        forgetEndedWalk(endingEventState.value?.ending)
        val token = nextEndingToken++
        endingEventState.value = ActivityEndingEvent(token = token, ending = ending)
    }
}
