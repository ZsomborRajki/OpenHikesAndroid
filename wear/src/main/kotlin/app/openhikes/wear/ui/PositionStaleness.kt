package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import app.openhikes.core.model.WatchFollowPosition
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Whether [position] is too old to say where the hiker is ([WatchFollowPosition.isStaleAt]), as when
 * the signal is lost in a gorge. No fix comes then to say so, so the clock is read again when it may be:
 *
 * - **With the wrist up**, by one wait, until the position there is turns stale. Each new position
 *   replaces it, and nothing waits once one is stale.
 * - **With it down**, at the ambient tick alone.
 * - **With the screen off**, never.
 * - **As the wrist or the screen comes up again**, before anything is drawn: the watch may have slept
 *   meanwhile, and a wait sleeps with it.
 *
 * A new position counts at once, in the frame that draws it. Reads as a state that changes only with
 * the answer, never with a fix.
 */
@Composable
internal fun isPositionStale(position: State<WatchFollowPosition?>, elapsedRealtimeMillis: () -> Long): State<Boolean> {
    val ambientModeManager = LocalAmbientModeManager.current
    val isAmbient = ambientModeManager?.currentAmbientMode is AmbientMode.Ambient
    val now by rememberUpdatedState(elapsedRealtimeMillis)
    val readAt = remember(position, isAmbient) { mutableLongStateOf(elapsedRealtimeMillis()) }
    val scope = rememberCoroutineScope()
    ambientModeManager?.AmbientTickEffect { readAt.longValue = now() }
    LifecycleStartEffect(position, readAt) {
        readAt.longValue = now()
        val wait = if (isAmbient) {
            null
        } else {
            scope.launch {
                snapshotFlow { position.value }.filterNotNull().collectLatest { latest ->
                    do {
                        readAt.longValue = now()
                        val left = latest.millisUntilStale(readAt.longValue)
                        delay(left)
                    } while (left > 0L)
                }
            }
        }
        onStopOrDispose { wait?.cancel() }
    }
    return remember(position, readAt) {
        derivedStateOf { position.value?.isStaleAt(readAt.longValue) == true }
    }
}
