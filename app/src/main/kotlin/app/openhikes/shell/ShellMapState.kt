package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.map.MapOverlayState
import kotlinx.coroutines.flow.StateFlow

/**
 * Each part of the shell observes only what it draws. A route, library line or country selection
 * can change while the credits, panel and navigation stay exactly as they were.
 */
@Stable
internal class ShellMapState(source: State<MapChromeUiState>) {
    val temperatureUnit by derivedStateOf { source.value.temperatureUnit }
    val showAttributionDialog by derivedStateOf { source.value.showAttributionDialog }
    val mapStyleId by derivedStateOf { source.value.overlayState.mapStyleId }
    val overlay by derivedStateOf { source.value.overlayState }
    val controls by derivedStateOf {
        val map = source.value.overlayState
        MapOverlayState(
            mapStyleId = map.mapStyleId,
            showsHikingRoutes = map.showsHikingRoutes,
            distanceUnit = map.distanceUnit,
            attribution = map.attribution
        )
    }
}

@Composable
internal fun rememberShellMapState(flow: StateFlow<MapChromeUiState>): ShellMapState {
    val source = flow.collectAsStateWithLifecycle()
    return remember(source) { ShellMapState(source) }
}
