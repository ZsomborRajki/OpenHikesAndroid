package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock

/**
 * [state] as the screen draws it now: as it is while the wrist is up, and with it down no more often
 * than [RecordingClock] reads its clock. A hike under way publishes its distance, climb and speed with
 * every fix; in ambient they wait together for the next ambient tick, so that no fix redraws the
 * display. Anything else that changes, such as a pause, by hand or by itself, is drawn at once.
 */
@Composable
internal fun atAmbientCadence(state: WatchRecordingState): WatchRecordingState {
    val ambientModeManager = LocalAmbientModeManager.current
    return if (ambientModeManager?.currentAmbientMode is AmbientMode.Ambient &&
        state is WatchRecordingState.Active &&
        !state.isPaused
    ) {
        var tick by remember { mutableIntStateOf(0) }
        ambientModeManager.AmbientTickEffect { tick += 1 }
        remember(state.withoutFigures(), tick) { state }
    } else {
        state
    }
}

/** What is left of a running hike when the figures each fix changes are taken out. */
private fun WatchRecordingState.Active.withoutFigures() = copy(
    clock = WatchWalkClock(activeMillisAtAnchor = 0L, anchorEpochMillis = 0L, isRunning = true),
    distanceMeters = 0.0,
    climbMeters = null,
    averageSpeedMps = null
)
