package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest

/**
 * Lets [retries] ask for tiles only while the hiker can see this map: the app is on screen, and
 * nothing the shell draws over the map hides all of it ([isMapCovered]). The map stays composed under
 * a full-window screen, so it has to be told. The answer is read in the effect and not in
 * composition, so covering the map does not make the map itself recompose.
 */
@Composable
internal fun TileRetriesWhileMapIsSeenEffect(retries: LiveMapTileRetries, isMapCovered: () -> Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentIsMapCovered by rememberUpdatedState(isMapCovered)
    LaunchedEffect(lifecycle, retries) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { currentIsMapCovered() }.collectLatest { covered ->
                if (!covered) retries.keepInSight()
            }
        }
    }
}
