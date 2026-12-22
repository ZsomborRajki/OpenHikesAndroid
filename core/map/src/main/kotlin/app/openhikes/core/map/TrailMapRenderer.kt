package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over the map rendering engine so production binds MapLibre Compose and
 * JVM/Compose tests bind a lightweight semantic fake without native GL setup.
 */
interface TrailMapRenderer {
    @Composable
    fun Render(
        cameraState: MapCameraState,
        cameraCommand: MapCameraCommand?,
        overlayState: MapOverlayState,
        viewportPadding: PaddingValues,
        interactions: MapInteractionEvents,
        onCameraCommandHandled: (Long) -> Unit,
        highlightState: StateFlow<MapRouteHighlight?>,
        liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
        modifier: Modifier,
        walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?> = remember { MutableStateFlow(null) },
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?> = remember { MutableStateFlow(null) },
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler? = { null },
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?> = remember { MutableStateFlow(null) },
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler? = { null },
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?> = remember { MutableStateFlow(null) },
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler? = { null },
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?> = remember { MutableStateFlow(null) },
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler? = { null },
        communityOverlayState: StateFlow<MapCommunityOverlay?> = remember { MutableStateFlow(null) },
        communityHandlerProvider: () -> CommunityMapInteractionHandler? = { null },
        hikerPositionState: StateFlow<HikerPosition?> = remember { MutableStateFlow(null) },
        hikerTrackingModeState: StateFlow<HikerTrackingMode> = remember { MutableStateFlow(HikerTrackingMode.FREE) },
        cameraFocusPadding: PaddingValues = NoCameraFocusPadding,
        placeMarkerState: StateFlow<MapPlaceMarker?> = remember { MutableStateFlow(null) },
        sheetTopProvider: () -> Float = NoSheetTop,
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?> = remember { MutableStateFlow(null) },
        isMapCovered: () -> Boolean = MapNeverCovered
    )
}

/** No sheet covers the map from below: [TrailMapHost]'s `sheetTopProvider` when none is showing. */
val NoSheetTop: () -> Float = { Float.POSITIVE_INFINITY }

/** Nothing ever hides the whole map: [TrailMapHost]'s `isMapCovered` where no screen can. */
val MapNeverCovered: () -> Boolean = { false }

/** No extra room beyond the viewport padding: camera moves frame into the whole viewport. */
val NoCameraFocusPadding: PaddingValues = PaddingValues(0.dp)
