package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Single public map surface entry point hosted permanently underneath adaptive sheets/panels.
 *
 * [viewportPadding] is the part of the map that chrome covers for good: the top search bar, a docked
 * side panel, the peeking sheet. [cameraFocusPadding] is extra room that only camera moves framing
 * something keep clear, such as a bottom sheet raised above its peek height. Camera commands and
 * following the hiker apply it with each move instead of to the viewport, so raising or lowering
 * the sheet never shifts a map the hiker is just browsing. [sheetTopProvider] reads, in pixels from
 * the map's top, where a bottom sheet showing over the map begins right now, or [NoSheetTop]. Place
 * pins count both paddings and the sheet as covered map: a pin offers itself to accessibility
 * services only while its whole target shows clear of them. The camera insets alone are not enough
 * for that, since an expanded sheet covers more of the map than the half height it frames for.
 * [walkTimeLeftState] is the walk's time left, drawn on the walked line itself; see [MapWalkTimeLeft].
 * [isMapCovered] reads whether a screen over the map hides all of it right now. The map stays as it is
 * under one, but asks for no tile again until the hiker can see it.
 */
@Composable
fun TrailMapHost(
    renderer: TrailMapRenderer,
    cameraState: MapCameraState,
    cameraCommand: MapCameraCommand?,
    overlayState: MapOverlayState,
    viewportPadding: PaddingValues,
    interactions: MapInteractionEvents,
    onCameraCommandHandled: (Long) -> Unit,
    modifier: Modifier = Modifier,
    highlightState: StateFlow<MapRouteHighlight?> = remember { MutableStateFlow(null) },
    liveRecordingOverlayState: StateFlow<MapRouteOverlay?> = remember { MutableStateFlow(null) },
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
    isMapCovered: () -> Boolean = MapNeverCovered,
    tapOrder: MapTapOrder = remember { MapTapOrder() }
) {
    CompositionLocalProvider(LocalMapTapOrder provides tapOrder) {
        renderer.Render(
            cameraState = cameraState,
            cameraCommand = cameraCommand,
            overlayState = overlayState,
            viewportPadding = viewportPadding,
            interactions = interactions,
            onCameraCommandHandled = onCameraCommandHandled,
            highlightState = highlightState,
            liveRecordingOverlayState = liveRecordingOverlayState,
            modifier = modifier.observeMarkerTouches(tapOrder),
            walkCoverageOverlayState = walkCoverageOverlayState,
            routeEditOverlayState = routeEditOverlayState,
            routeEditHandlerProvider = routeEditHandlerProvider,
            trailDraftOverlayState = trailDraftOverlayState,
            trailDraftHandlerProvider = trailDraftHandlerProvider,
            trailPlacesOverlayState = trailPlacesOverlayState,
            trailPlacesHandlerProvider = trailPlacesHandlerProvider,
            trailPhotosOverlayState = trailPhotosOverlayState,
            trailPhotosHandlerProvider = trailPhotosHandlerProvider,
            communityOverlayState = communityOverlayState,
            communityHandlerProvider = communityHandlerProvider,
            hikerPositionState = hikerPositionState,
            hikerTrackingModeState = hikerTrackingModeState,
            cameraFocusPadding = cameraFocusPadding,
            placeMarkerState = placeMarkerState,
            sheetTopProvider = sheetTopProvider,
            walkTimeLeftState = walkTimeLeftState,
            isMapCovered = isMapCovered
        )
    }
}
