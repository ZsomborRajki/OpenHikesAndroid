package app.openhikes.core.location

import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge

/**
 * The confirmed recording and walk changes for the phone to feel, from the moment it is collected.
 *
 * Whatever is true when collection starts is the baseline and is never played, so a rotation, a
 * return to the app, or a relaunch that reconnects to a recording or walk under way is silent; only
 * changes after that are felt, once each. Both are read off the cue their engine numbers as it
 * writes the change ([RecordingSessionState.hapticCue], [TrailWalkSessionState.hapticCue]), never
 * off a phase seen here, since a conflated collector can miss the phase a change passed through.
 * Neither stream carries per-fix or per-tick state, so this reads nothing on the hot path:
 * [RecordingSessionState] and [TrailWalkSessionState] only change on coarse lifecycle events, and
 * both are narrowed to one field before anything else is done.
 *
 * Changes from anywhere count: the screen's own buttons, the map controls, the notification, the
 * Quick Settings tile, the watch, auto-pause. Only one collector should play them, at the root of
 * the one activity that shows the map.
 */
fun activityHaptics(recording: Flow<RecordingSessionState>, walk: Flow<TrailWalkSessionState>): Flow<ActivityHaptic> =
    merge(recordingHaptics(recording), walkHaptics(walk))

private fun recordingHaptics(recording: Flow<RecordingSessionState>): Flow<ActivityHaptic> =
    recording.map { it.hapticCue }.newCues()

private fun walkHaptics(walk: Flow<TrailWalkSessionState>): Flow<ActivityHaptic> = walk.map { it.hapticCue }.newCues()

/** The cues numbered after the first one read, which is the baseline. */
private fun Flow<ActivityHapticCue?>.newCues(): Flow<ActivityHaptic> = distinctUntilChanged()
    .drop(1)
    .mapNotNull { it?.haptic }
