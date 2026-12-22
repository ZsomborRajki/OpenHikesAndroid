package app.openhikes.shell

import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.location.TrailWalkHandOff
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.EndWalkForRecordingPromptState
import app.openhikes.core.model.OffTrailSwitchPromptState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingSeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One request to open the recording screen and start, numbered so each is acted on once, with the
 * [seed] a *Record Instead* hands over travelling with it and no other request.
 */
internal data class ProceedToRecordingRequest(val token: Long, val seed: RecordingSeed?)

/**
 * Coordinates the map's Record button, and the *End Hike and Record* and off-trail *Record Instead*
 * transitions into recording, pinning each prompt and transition to [AskedWalkKey] so stale or
 * refused answers never end another walk or lose an unrelated walk result.
 *
 * *Record Instead* carries what the walk covered into the recording it starts
 * ([TrailWalkController.handOffToRecording]); *End Hike and Record* ends the walk into its trail's
 * History and starts a recording of its own, as on iOS.
 *
 * While a stopped hike waits unsaved ([RecordingSessionState.keptRecording]) no recording can
 * start, so neither ends the walk: each opens the recording screen, whose card says why.
 *
 * What a tap on Record comes to depends on what the last launch left open: a walk to ask about, a
 * recording to go back to, or a kept hike. [launchLook] brings those back, begun by whoever needs
 * it first; a tap before it is done waits for it ([isRecordWaiting]) and then does what a tap after
 * it does. An answer given while the recorder looks at its journal again waits in the same way
 * ([onceItHasLooked]).
 */
internal class WalkSwitchRecordingCoordinator(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val launchLook: Job,
    private val scope: CoroutineScope
) {
    private val endWalkPromptState = MutableStateFlow(EndWalkForRecordingPromptState())
    private val offTrailSwitchState = MutableStateFlow(OffTrailSwitchPromptState())
    private val offTrailQuestionState = MutableStateFlow<OffTrailQuestion?>(null)
    private val proceedToRecordingRequestState = MutableStateFlow<ProceedToRecordingRequest?>(null)
    private val recordWaitingState = MutableStateFlow(false)
    private var nextProceedToken: Long = 1L

    val endWalkForRecordingPrompt: StateFlow<EndWalkForRecordingPromptState> = endWalkPromptState.asStateFlow()
    val offTrailQuestion: StateFlow<OffTrailQuestion?> = offTrailQuestionState.asStateFlow()
    val proceedToRecordingRequest: StateFlow<ProceedToRecordingRequest?> =
        proceedToRecordingRequestState.asStateFlow()

    /** Record was tapped, and what it does waits for the launch's look to be done. */
    val isRecordWaiting: StateFlow<Boolean> = recordWaitingState.asStateFlow()

    init {
        scope.launch {
            combine(trailWalkController.sessionState, recordingController.state) { walk, recording ->
                walk to recording.holdsRecording
            }.collect { (walk, recordingActive) ->
                syncFromControllers(walk, recordingActive)
            }
        }
    }

    fun onRecordTapped() {
        when {
            recordWaitingState.value -> Unit

            launchLook.isCompleted -> openRecordingOrAsk()

            else -> {
                recordWaitingState.value = true
                scope.launch {
                    try {
                        launchLook.join()
                    } finally {
                        recordWaitingState.value = false
                    }
                    openRecordingOrAsk()
                }
            }
        }
    }

    private fun openRecordingOrAsk() {
        val isRecording = recordingController.state.value.holdsRecording
        if (!isRecording && trailWalkController.sessionState.value.isWalkActive) {
            onRequestEndWalkForRecording()
        } else {
            dispatchProceed(seed = null, onProceedToRecording = null)
        }
    }

    fun onRequestEndWalkForRecording() {
        val session = trailWalkController.sessionState.value
        val activeWalk = session.activeWalkKey
        when {
            recordingController.state.value.holdsRecording -> Unit
            recordingController.holdsKeptRecording -> dispatchProceed(seed = null, onProceedToRecording = null)
            activeWalk != null -> endWalkPromptState.update { it.openAsk(activeWalk, session.walkedHikeTitle) }
        }
    }

    fun onCancelEndWalkForRecording() {
        endWalkPromptState.update { it.dismissDialog() }
    }

    fun onConfirmEndWalkForRecording(
        expectedWalk: AskedWalkKey? = null,
        onProceedToRecording: ((RecordingSeed?) -> Unit)? = null
    ) = recordingController.onceItHasLooked(scope) { endWalkForRecording(expectedWalk, onProceedToRecording) }

    private fun endWalkForRecording(expectedWalk: AskedWalkKey?, onProceedToRecording: ((RecordingSeed?) -> Unit)?) {
        val recording = recordingController.state.value
        if (recording.isActive || recording.keptRecording != null) {
            endWalkPromptState.update { it.dismissDialog() }
            // A kept hike refuses every start: its card on the recording screen says why.
            if (!recording.isActive) dispatchProceed(seed = null, onProceedToRecording = onProceedToRecording)
            return
        }
        val currentWalk = trailWalkController.sessionState.value.activeWalkKey
        var confirmedWalk: AskedWalkKey? = null
        var confirmedTitle = ""
        endWalkPromptState.update { current ->
            val (next, target) = current.beginConfirm(currentWalk, expectedWalk)
            confirmedWalk = target
            confirmedTitle = current.trailTitle
            next
        }
        val targetWalk = confirmedWalk ?: return
        launchEndWalkTransition(
            transition = { TrailWalkHandOff(end = trailWalkController.endWalk(targetWalk), seed = null) },
            onProceedToRecording = onProceedToRecording,
            onSettled = { end ->
                if (end is TrailWalkEnd.Refused && trailWalkController.stillFollows(targetWalk, recordingController)) {
                    endWalkPromptState.update { it.showRefused(targetWalk, confirmedTitle) }
                } else {
                    endWalkPromptState.update { it.finishInFlight(targetWalk) }
                }
            }
        )
    }

    fun onKeepFollowingOffTrail(expectedWalk: AskedWalkKey? = null) {
        val currentSession = trailWalkController.sessionState.value
        val recordingActive = recordingController.state.value.holdsRecording
        val resolved = expectedWalk
            ?: resolveOffTrailQuestion(currentSession, recordingActive, offTrailSwitchState.value)?.walkKey
            ?: return
        offTrailSwitchState.update { it.clearFor(resolved) }
        trailWalkController.keepFollowingAfterOffTrail(resolved)
        publishOffTrailQuestion(trailWalkController.sessionState.value, recordingController.state.value.holdsRecording)
    }

    fun onRecordInsteadFromOffTrail(
        expectedWalk: AskedWalkKey? = null,
        onProceedToRecording: ((RecordingSeed?) -> Unit)? = null
    ) = recordingController.onceItHasLooked(scope) { recordInsteadOfWalk(expectedWalk, onProceedToRecording) }

    private fun recordInsteadOfWalk(expectedWalk: AskedWalkKey?, onProceedToRecording: ((RecordingSeed?) -> Unit)?) {
        val session = trailWalkController.sessionState.value
        val question = resolveOffTrailQuestion(
            walkSession = session,
            recordingActive = recordingController.state.value.isActive,
            switchState = offTrailSwitchState.value
        )?.takeIf { expectedWalk == null || it.walkKey == expectedWalk } ?: return
        if (recordingController.holdsKeptRecording) {
            dispatchProceed(seed = null, onProceedToRecording = onProceedToRecording)
            return
        }
        val targetWalk = question.walkKey

        offTrailSwitchState.update { it.beginInFlight(targetWalk) }
        publishOffTrailQuestion(session, recordingActive = false)
        launchEndWalkTransition(
            transition = { trailWalkController.handOffToRecording(targetWalk) },
            onProceedToRecording = onProceedToRecording,
            onSettled = { end ->
                if (end is TrailWalkEnd.Refused && trailWalkController.stillFollows(targetWalk, recordingController)) {
                    offTrailSwitchState.update { it.showRefused(targetWalk, question.trailTitle) }
                } else {
                    offTrailSwitchState.update { it.clearFor(targetWalk) }
                }
                publishOffTrailQuestion(
                    trailWalkController.sessionState.value,
                    recordingController.state.value.holdsRecording
                )
            }
        )
    }

    fun consumeProceedToRecordingRequest(token: Long) {
        if (proceedToRecordingRequestState.value?.token == token) {
            proceedToRecordingRequestState.value = null
        }
    }

    private fun launchEndWalkTransition(
        transition: suspend () -> TrailWalkHandOff,
        onProceedToRecording: ((RecordingSeed?) -> Unit)?,
        onSettled: (TrailWalkEnd?) -> Unit
    ) {
        scope.launch {
            var settledResult: TrailWalkEnd? = null
            try {
                val handOff = transition()
                val end = handOff.end
                settledResult = end
                onSettled(end)
                when (end) {
                    is TrailWalkEnd.Kept -> {
                        trailWalkController.consumeLastEndedWalk(end.walk.id)
                        dispatchProceed(handOff.seed, onProceedToRecording)
                    }
                    TrailWalkEnd.Discarded -> dispatchProceed(handOff.seed, onProceedToRecording)
                    TrailWalkEnd.Stale,
                    TrailWalkEnd.Refused -> Unit
                }
            } finally {
                if (settledResult == null) {
                    onSettled(null)
                }
            }
        }
    }

    private fun dispatchProceed(seed: RecordingSeed?, onProceedToRecording: ((RecordingSeed?) -> Unit)?) {
        if (onProceedToRecording != null) {
            onProceedToRecording(seed)
        } else {
            proceedToRecordingRequestState.value = ProceedToRecordingRequest(token = nextProceedToken++, seed = seed)
        }
    }

    private fun syncFromControllers(walkSession: TrailWalkSessionState, recordingActive: Boolean) {
        val activeWalk = if (recordingActive) null else walkSession.activeWalkKey
        endWalkPromptState.update { state ->
            if (recordingActive) state.dismissDialog() else state.syncActiveWalk(activeWalk)
        }
        offTrailSwitchState.update { it.syncActiveWalk(activeWalk) }
        publishOffTrailQuestion(walkSession, recordingActive)
    }

    private fun publishOffTrailQuestion(walkSession: TrailWalkSessionState, recordingActive: Boolean) {
        offTrailQuestionState.value = resolveOffTrailQuestion(walkSession, recordingActive, offTrailSwitchState.value)
    }

    private fun resolveOffTrailQuestion(
        walkSession: TrailWalkSessionState,
        recordingActive: Boolean,
        switchState: OffTrailSwitchPromptState
    ): OffTrailQuestion? {
        val activeWalk = walkSession.activeWalkKey
        return when {
            activeWalk == null || recordingActive || activeWalk in switchState.inFlightWalks -> null
            switchState.refusedWalk == activeWalk -> OffTrailQuestion(
                hikeId = activeWalk.hikeId,
                trailTitle = switchState.refusedTrailTitle.ifBlank { walkSession.walkedHikeTitle },
                walkStartedAtEpochMillis = activeWalk.startedAtEpochMillis,
                handOffFailed = true
            )
            else -> walkSession.offTrailQuestion?.takeIf { it.walkKey == activeWalk }
        }
    }
}

/** A stopped hike waits unsaved, and no recording can start until it is saved or discarded. */
private val RecordingController.holdsKeptRecording: Boolean
    get() = state.value.keptRecording != null

private fun TrailWalkController.stillFollows(walk: AskedWalkKey, recordingController: RecordingController): Boolean =
    !recordingController.state.value.holdsRecording && sessionState.value.activeWalkKey == walk

/**
 * Runs [action] at once, or once a look for an unfinished recording has ended: until then it is not
 * known whether a recording may start, and the question stays up for the answer to hold.
 */
private fun RecordingController.onceItHasLooked(scope: CoroutineScope, action: () -> Unit) {
    if (state.value.phase != RecordingPhase.RECOVERING) {
        action()
        return
    }
    scope.launch {
        state.first { it.phase != RecordingPhase.RECOVERING }
        action()
    }
}
