package app.openhikes.shell

import androidx.compose.runtime.Immutable
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.model.GeoCoordinate

/**
 * Map callbacks the shell forwards to its ViewModel, grouped so the shell composables take one
 * stable parameter instead of a lambda per event. [onMapTap] answers whether the tap was used: it
 * landed on something (a hike's line, a community trail) that it opened, or it closed a photo's
 * preview. [mapCenter] reads where the camera points only when asked, so camera frames never
 * recompose the shell.
 */
@Immutable
internal data class ShellMapCameraActions(
    val onCameraChanged: (MapCameraState) -> Unit = {},
    val onVisibleRegionChanged: (MapVisibleRegion?) -> Unit = {},
    val onMapTap: (GeoCoordinate) -> Boolean = { false },
    val onCameraCommandHandled: (Long) -> Unit = {},
    val onUserCameraGesture: () -> Unit = {},
    val onPinDropped: (coordinate: GeoCoordinate, name: String) -> Unit = { _, _ -> },
    val mapCenter: () -> GeoCoordinate? = { null }
)

/**
 * Callbacks for the map attribution pill and its dialog.
 */
@Immutable
internal data class ShellAttributionActions(
    val onOpenAttributionDialog: () -> Unit = {},
    val onDismissAttributionDialog: () -> Unit = {},
    val onOpenUrl: (String) -> Unit = {}
)
