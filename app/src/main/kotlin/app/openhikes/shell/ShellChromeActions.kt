package app.openhikes.shell

import androidx.compose.runtime.Immutable
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.model.GeoCoordinate

/**
 * Map callbacks the shell forwards to its ViewModel, grouped so the shell composables take one
 * stable parameter instead of a lambda per event.
 */
@Immutable
internal data class ShellMapCameraActions(
    val onCameraChanged: (MapCameraState) -> Unit = {},
    val onMapTap: (GeoCoordinate) -> Unit = {},
    val onCameraCommandHandled: (Long) -> Unit = {},
    val onUserCameraGesture: () -> Unit = {}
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
