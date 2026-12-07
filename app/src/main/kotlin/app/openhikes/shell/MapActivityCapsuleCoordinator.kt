package app.openhikes.shell

import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopPromptState
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.WalkEndPromptState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Pause/Resume and Stop/End confirmation flows triggered from the floating Map Activity
 * Capsule, preserving stale-session and stale-walk guards and emitting consumed [ActivityEndingEvent]
 * navigation outcomes for the adaptive shell.
 */
@Suppress("TooManyFunctions")
internal class MapActivityCapsuleCoordinator(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val scope: CoroutineScope
) {
    private val recordingPromptState = MutableStateFlow(RecordingStopPromptState())
    private val walkPromptState = MutableStateFlow(WalkEndPromptState())
    private val walkPermissionIssueState = MutableStateFlow<TrailWalkPermissionIssue?>(null)
    private val endingEventState = MutableStateFlow<ActivityEndingEvent?>(null)
    private var isSettlingRecordingStop: Boolean = false
    private var nextEndingToken: Long = 1L

    val recordingPrompt: StateFlow<RecordingStopPromptState> = recordingPromptState.asStateFlow()
    val walkPrompt: StateFlow<WalkEndPromptState> = walkPromptState.asStateFlow()
    val walkPermissionIssue: StateFlow<TrailWalkPermissionIssue?> = walkPermissionIssueState.asStateFlow()
    val endingEvent: StateFlow<ActivityEndingEvent?> = endingEventState.asStateFlow()

    fun onStopRequested(activity: MapActivity) {
        when (activity) {
            MapActivity.Recording -> requestRecordingStop()
            is MapActivity.Walk -> requestWalkEnd()
        }
    }

    fun onTogglePause(activity: MapActivity) {
        when (activity) {
            MapActivity.Recording -> scope.launch {
                if (recordingController.state.value.phase == RecordingPhase.PAUSED) {
                    recordingController.resume()
                } else {
                    recordingController.pause()
                }
            }
            is MapActivity.Walk -> toggleWalkPause()
        }
    }

    fun onRecordingNameDraftChanged(value: String) {
        recordingPromptState.update { it.updateNameDraft(value) }
    }

    fun onRecordingSaveConfirmed() {
        val prompt = recordingPromptState.value
        recordingPromptState.value = prompt.dismiss()
        if (!prompt.isStillAskedFor(recordingController.state.value.sessionId)) return
        scope.launch {
            recordingController.stop(
                customName = prompt.nameDraft,
                offeredTitle = prompt.offeredTitle
            ).onSuccess { saved ->
                recordingController.consumeCompletedSave(saved.id)
                emitEnding(ActivityEnding.RecordingSaved(saved.id))
            }
        }
    }

    fun onRecordingDiscardFromNameDialog() {
        recordingPromptState.update { it.discardInstead() }
    }

    fun onRecordingDiscardConfirmed() {
        val prompt = recordingPromptState.value
        recordingPromptState.value = prompt.dismiss()
        val currentSessionId = recordingController.state.value.sessionId
        if (!prompt.isStillAskedFor(currentSessionId)) return
        scope.launch {
            val discardedId = currentSessionId?.let(::HikeId)
            recordingController.discard()
            if (recordingController.state.value.phase == RecordingPhase.IDLE) {
                emitEnding(ActivityEnding.RecordingDiscarded(discardedId))
            }
        }
    }

    fun onDismissRecordingPrompt() {
        recordingPromptState.value = RecordingStopPromptState()
    }

    fun onWalkEndConfirmed() {
        val prompt = walkPromptState.value
        walkPromptState.update { it.dismissAskEnd() }
        if (!prompt.isStillAskedFor(trailWalkController.sessionState.value.activeWalkKey)) return
        scope.launch {
            when (val end = trailWalkController.endWalk()) {
                is TrailWalkEnd.Kept -> {
                    trailWalkController.consumeLastEndedWalk()
                    emitEnding(ActivityEnding.WalkKept(end.walk.hikeId, end.walk.id))
                }
                TrailWalkEnd.Discarded -> Unit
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

    fun onDismissWalkPhaseRefused() {
        walkPromptState.update { it.dismissRefusedPhase() }
    }

    fun onDismissWalkPermissionIssue() {
        walkPermissionIssueState.value = null
        trailWalkController.dismissPermissionIssue()
    }

    fun consumeEnding(token: Long) {
        if (endingEventState.value?.token == token) {
            endingEventState.value = null
        }
    }

    private fun requestRecordingStop() {
        if (isSettlingRecordingStop) return
        scope.launch {
            isSettlingRecordingStop = true
            try {
                val step = recordingController.settledStopStep()
                val sessionId = recordingController.state.value.sessionId
                when (step) {
                    RecordingStopStep.ASK_NAME -> {
                        val offered = recordingController.suggestedTitle()
                        if (recordingController.state.value.sessionId == sessionId) {
                            recordingPromptState.value = RecordingStopPromptState().openForName(sessionId, offered)
                        }
                    }
                    RecordingStopStep.CONFIRM_DISCARD -> {
                        recordingPromptState.value =
                            RecordingStopPromptState().openConfirmDiscardForShortRecording(sessionId)
                    }
                    RecordingStopStep.END_EMPTY -> {
                        val discardedId = sessionId?.let(::HikeId)
                        recordingController.discard()
                        if (recordingController.state.value.phase == RecordingPhase.IDLE) {
                            emitEnding(ActivityEnding.RecordingDiscarded(discardedId))
                        }
                    }
                    null -> Unit
                }
            } finally {
                isSettlingRecordingStop = false
            }
        }
    }

    private fun requestWalkEnd() {
        val currentKey = trailWalkController.sessionState.value.activeWalkKey ?: return
        walkPromptState.update { it.openAskEnd(currentKey) }
    }

    private fun toggleWalkPause() {
        scope.launch {
            val phase = trailWalkController.sessionState.value.phase ?: return@launch
            when (phase) {
                TrailWalkPhase.FOLLOWING -> if (!trailWalkController.pause()) {
                    walkPromptState.update { it.showRefusedPhase(TrailWalkPhase.PAUSED) }
                }
                TrailWalkPhase.PAUSED -> if (!trailWalkController.resume()) {
                    val permissionIssue = trailWalkController.sessionState.value.permissionIssue
                    if (permissionIssue != null) {
                        walkPermissionIssueState.value = permissionIssue
                    } else {
                        walkPromptState.update { it.showRefusedPhase(TrailWalkPhase.FOLLOWING) }
                    }
                }
            }
        }
    }

    private fun emitEnding(ending: ActivityEnding) {
        val token = nextEndingToken++
        endingEventState.value = ActivityEndingEvent(token = token, ending = ending)
    }
}
