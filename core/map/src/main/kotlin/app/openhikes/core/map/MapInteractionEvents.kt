package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate

/**
 * Callbacks emitted by [TrailMapHost] into the hosting map shell or active route owner.
 */
@Immutable
data class MapInteractionEvents(
    val onMapTap: (GeoCoordinate) -> Unit = {},
    val onCameraChanged: (MapCameraState) -> Unit = {},
    val onVisibleRegionChanged: (MapVisibleRegion?) -> Unit = {},
    val onStyleReady: () -> Unit = {},
    /**
     * The hiker moved the camera by hand (pan, zoom, rotate, or tilt). Never fired for camera
     * commands or for the camera following the hiker, so it is safe to release tracking on it.
     */
    val onUserCameraGesture: () -> Unit = {},
    /** A long press (or secondary click) on the map, at the pressed spot. */
    val onMapLongPress: (GeoCoordinate) -> Unit = {}
)
