package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.RecordingPhase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge

/**
 * The confirmed recording and walk changes for the phone to feel, from the moment it is collected.
 *
 * Whatever is true when collection starts is the baseline and is never played, so a rotation, a
 * return to the app, or a relaunch that reconnects to a recording or walk under way is silent; only
 * changes after that are felt, once each. A recording is read off its phase
 * ([ActivityHaptic.forRecording]); a walk off the cue its engine numbers
 * ([TrailWalkSessionState.hapticCue]). Neither stream carries per-fix or per-tick state, so this
 * reads nothing on the hot path: [RecordingSessionState] and [TrailWalkSessionState] only change on
 * coarse lifecycle events, and both are narrowed to one field before anything else is done.
 *
 * Changes from anywhere count: the screen's own buttons, the map controls, the notification, the
 * Quick Settings tile, the watch, auto-pause. Only one collector should play them, at the root of
 * the one activity that shows the map.
 */
fun activityHaptics(recording: Flow<RecordingSessionState>, walk: Flow<TrailWalkSessionState>): Flow<ActivityHaptic> =
    merge(recordingHaptics(recording), walkHaptics(walk))

private fun recordingHaptics(recording: Flow<RecordingSessionState>): Flow<ActivityHaptic> = flow {
    var previous: RecordingPhase? = null
    recording.map { it.phase }.distinctUntilChanged().collect { phase ->
        val from = previous
        previous = phase
        if (from != null) ActivityHaptic.forRecording(from, phase)?.let { emit(it) }
    }
}

private fun walkHaptics(walk: Flow<TrailWalkSessionState>): Flow<ActivityHaptic> = walk
    .map { it.hapticCue }
    .distinctUntilChanged()
    .drop(1)
    .mapNotNull { it?.haptic }
