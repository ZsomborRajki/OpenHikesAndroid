package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The recording engine's [RecordingSessionState], which numbers a
 * [RecordingSessionState.hapticCue] into the state at the moment a phase change worth feeling is
 * written.
 *
 * The haptic table ([ActivityHaptic.forRecording]) is answered here, on every write, rather than by
 * whoever collects the published state, because a collector only sees what a conflated [StateFlow]
 * hands it. Read there, a save whose [RecordingPhase.SAVING] passed between two frames would feel
 * like a discard, and a recording restored at launch whose [RecordingPhase.RECOVERING] went unseen
 * like a new start. A collector that misses a write here loses at most an earlier cue, never reads
 * a wrong one.
 *
 * A save that a recovery finishes (a Stop the process died during) is part of that recovery and is
 * silent, as the recovery is; a failure out of it is still felt. So is a Resume that Android
 * refused, though the recording stays in the pause it was in.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class RecordingStateFlow private constructor(private val backing: MutableStateFlow<RecordingSessionState>) :
    StateFlow<RecordingSessionState> by backing {
    constructor() : this(MutableStateFlow(RecordingSessionState()))

    private var savingForRecovery = false

    override var value: RecordingSessionState
        get() = backing.value
        set(next) {
            synchronized(this) { backing.value = cued(backing.value, next) }
        }

    private fun cued(previous: RecordingSessionState, next: RecordingSessionState): RecordingSessionState {
        val from = if (previous.phase == RecordingPhase.SAVING && savingForRecovery) {
            RecordingPhase.RECOVERING
        } else {
            previous.phase
        }
        if (next.phase != previous.phase) {
            savingForRecovery = next.phase == RecordingPhase.SAVING && from == RecordingPhase.RECOVERING
        }
        val isResumeRefused = next.failure == RecordingFailure.ResumeRefused && previous.failure != next.failure
        val haptic = if (isResumeRefused) ActivityHaptic.FAILED else ActivityHaptic.forRecording(from, next.phase)
        val cue = haptic?.let { ActivityHapticCue(serial = (previous.hapticCue?.serial ?: 0L) + 1L, haptic = it) }
        return next.copy(hapticCue = cue ?: previous.hapticCue)
    }
}
