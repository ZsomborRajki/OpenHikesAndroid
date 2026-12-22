package app.openhikes.core.testing.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCommonsPhotoPinItem
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapInteractionEvents
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapPlaceMarker
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.WalkTimeLeftBubble
import app.openhikes.core.map.projectCameraVisibleRegion
import app.openhikes.core.map.visibleSearchPadding
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MyLocationPolicy
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.ui.components.displayName
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.TrailPhotoTestTags
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

/**
 * Lightweight Compose semantic fake for [TrailMapRenderer] used in JVM, screenshot, and UI tests.
 *
 * Records camera state, overlay configuration, route highlights, route-edit handles, viewport padding,
 * and applied commands without initializing MapLibre native libraries or OpenGL surfaces.
 */
@Suppress("TooManyFunctions", "LargeClass")
@Singleton
class FakeTrailMapRenderer @Inject constructor() : TrailMapRenderer {
    private val cameraStateFlow = MutableStateFlow(MapCameraState())
    private val overlayStateFlow = MutableStateFlow<MapOverlayState?>(null)
    private val highlightStateFlow = MutableStateFlow<MapRouteHighlight?>(null)
    private val liveRecordingOverlayFlow = MutableStateFlow<MapRouteOverlay?>(null)
    private val walkCoverageOverlayFlow = MutableStateFlow<MapWalkCoverageOverlay?>(null)
    private val routeEditOverlayFlow = MutableStateFlow<MapRouteEditOverlay?>(null)
    private val trailDraftOverlayFlow = MutableStateFlow<MapTrailDraftOverlay?>(null)
    private val trailPlacesOverlayFlow = MutableStateFlow<MapTrailPlacesOverlay?>(null)
    private val trailPhotosOverlayFlow = MutableStateFlow<MapTrailPhotosOverlay?>(null)
    private val communityOverlayFlow = MutableStateFlow<MapCommunityOverlay?>(null)
    private val viewportPaddingFlow = MutableStateFlow<PaddingValues?>(null)
    private val cameraFocusPaddingFlow = MutableStateFlow<PaddingValues?>(null)
    private val commandFocusPaddingsFlow = MutableStateFlow<Map<Long, PaddingValues>>(emptyMap())
    private val appliedCameraPaddingFlow = MutableStateFlow<PaddingValues?>(null)
    private val handledCommandsFlow = MutableStateFlow<List<MapCameraCommand>>(emptyList())
    private val hikerPositionFlow = MutableStateFlow<HikerPosition?>(null)
    private val hikerTrackingModeFlow = MutableStateFlow(HikerTrackingMode.FREE)
    private val placeMarkerFlow = MutableStateFlow<MapPlaceMarker?>(null)
    private val walkTimeLeftFlow = MutableStateFlow<MapWalkTimeLeft?>(null)
    private val visibleRegionFlow = MutableStateFlow<MapVisibleRegion?>(null)
    private val renderCountFlow = MutableStateFlow(0)

    val lastCameraState: StateFlow<MapCameraState> = cameraStateFlow.asStateFlow()
    val lastVisibleRegion: StateFlow<MapVisibleRegion?> = visibleRegionFlow.asStateFlow()
    val lastOverlayState: StateFlow<MapOverlayState?> = overlayStateFlow.asStateFlow()
    val lastHighlight: StateFlow<MapRouteHighlight?> = highlightStateFlow.asStateFlow()
    val lastLiveRecordingOverlay: StateFlow<MapRouteOverlay?> = liveRecordingOverlayFlow.asStateFlow()
    val lastWalkCoverageOverlay: StateFlow<MapWalkCoverageOverlay?> = walkCoverageOverlayFlow.asStateFlow()
    val lastRouteEditOverlay: StateFlow<MapRouteEditOverlay?> = routeEditOverlayFlow.asStateFlow()
    val lastTrailDraftOverlay: StateFlow<MapTrailDraftOverlay?> = trailDraftOverlayFlow.asStateFlow()
    val lastTrailPlacesOverlay: StateFlow<MapTrailPlacesOverlay?> = trailPlacesOverlayFlow.asStateFlow()
    val lastTrailPhotosOverlay: StateFlow<MapTrailPhotosOverlay?> = trailPhotosOverlayFlow.asStateFlow()
    val lastCommunityOverlay: StateFlow<MapCommunityOverlay?> = communityOverlayFlow.asStateFlow()
    val lastViewportPadding: StateFlow<PaddingValues?> = viewportPaddingFlow.asStateFlow()

    /** The extra room camera moves were last asked to keep clear, beyond [lastViewportPadding]. */
    val lastCameraFocusPadding: StateFlow<PaddingValues?> = cameraFocusPaddingFlow.asStateFlow()

    /**
     * Reads where the shell last said a bottom sheet over the map begins, in pixels from the map's
     * top, or [Float.POSITIVE_INFINITY] when no sheet covers it.
     */
    var sheetTop: () -> Float = { Float.POSITIVE_INFINITY }
        private set

    /** Reads whether the shell says a screen over the map hides all of it right now. */
    var isMapCovered: () -> Boolean = { false }
        private set

    /** The focus padding each handled camera command was applied with, by command id. */
    val commandFocusPaddings: StateFlow<Map<Long, PaddingValues>> = commandFocusPaddingsFlow.asStateFlow()

    /**
     * The padding the camera currently holds, as MapLibre keeps it: set by framing commands and
     * tracking moves, and re-applied from the current focus padding whenever the map changes size.
     * Survives recreation, like MapLibre's saved camera state.
     */
    val appliedCameraPadding: StateFlow<PaddingValues?> = appliedCameraPaddingFlow.asStateFlow()
    val handledCommands: StateFlow<List<MapCameraCommand>> = handledCommandsFlow.asStateFlow()
    val lastHikerPosition: StateFlow<HikerPosition?> = hikerPositionFlow.asStateFlow()
    val lastHikerTrackingMode: StateFlow<HikerTrackingMode> = hikerTrackingModeFlow.asStateFlow()
    val lastPlaceMarker: StateFlow<MapPlaceMarker?> = placeMarkerFlow.asStateFlow()

    /** The walk's time left the shell last asked the map to draw on the walked line, or `null`. */
    val lastWalkTimeLeft: StateFlow<MapWalkTimeLeft?> = walkTimeLeftFlow.asStateFlow()

    /**
     * How many times the shell has composed the map: [Render] is an interface member, so it is
     * never skipped and runs again whenever the shell around the map recomposes.
     */
    val renderCount: StateFlow<Int> = renderCountFlow.asStateFlow()

    @Volatile
    private var latestOnMapTap: ((GeoCoordinate) -> Unit)? = null

    @Volatile
    private var latestOnMapLongPress: ((GeoCoordinate) -> Unit)? = null

    @Volatile
    private var latestOnCameraChanged: ((MapCameraState) -> Unit)? = null

    @Volatile
    private var latestOnVisibleRegionChanged: ((MapVisibleRegion?) -> Unit)? = null

    @Volatile
    private var latestProjectionInputs: ProjectionInputs? = null

    @Volatile
    private var isProjectionAvailable: Boolean = true

    @Volatile
    private var latestOnUserCameraGesture: (() -> Unit)? = null

    @Volatile
    private var latestRouteEditHandlerProvider: () -> RouteEditMapInteractionHandler? = { null }

    @Volatile
    private var latestTrailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler? = { null }

    @Volatile
    private var latestTrailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler? = { null }

    @Volatile
    private var latestTrailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler? = { null }

    @Volatile
    private var latestCommunityHandlerProvider: () -> CommunityMapInteractionHandler? = { null }

    fun simulateCommunityPinTap(listingId: String) {
        latestCommunityHandlerProvider()?.onTapCommunityPin(listingId)
    }

    fun simulateCommunityRouteTap(listingId: String) {
        latestCommunityHandlerProvider()?.onTapCommunityRoute(listingId)
    }

    fun simulateAreaPhotoPinTap(groupId: String) {
        latestCommunityHandlerProvider()?.onTapAreaPhotoPin(groupId)
    }

    /** A tap on one of Trail Maker's Commons photo pins, by its group id. */
    fun simulateTrailDraftPhotoPinTap(groupId: String) {
        latestTrailDraftHandlerProvider()?.onTapPhotoPin(groupId)
    }

    fun simulatePhotoPinTap(pinId: String) {
        latestTrailPhotosHandlerProvider()?.onTapPhotoPin(pinId)
    }

    fun simulatePhotoCalloutTap(photoId: String) {
        latestTrailPhotosHandlerProvider()?.onTapPhotoCallout(photoId)
    }

    fun simulateMapTap(coordinate: GeoCoordinate) {
        latestOnMapTap?.invoke(coordinate)
    }

    fun simulateMapLongPress(coordinate: GeoCoordinate) {
        latestOnMapLongPress?.invoke(coordinate)
    }

    /**
     * Moves the camera the way a hiker's pan, pinch, or rotate would, which also releases any
     * active location tracking exactly like the production renderer.
     */
    fun simulateCameraMove(next: MapCameraState) {
        cameraStateFlow.value = next
        latestOnUserCameraGesture?.invoke()
        latestOnCameraChanged?.invoke(next)
        publishVisibleRegion(next)
        latestTrailPlacesHandlerProvider()?.onPlacementCoordinateChanged(next.center)
    }

    /** Lets tests exercise the fallback path when the map's projection is not ready. */
    fun setProjectionAvailable(available: Boolean) {
        isProjectionAvailable = available
        publishVisibleRegion(cameraStateFlow.value)
    }

    private fun publishVisibleRegion(camera: MapCameraState) {
        val inputs = latestProjectionInputs
        val hasArea = inputs != null && inputs.sizePx.width > 0 && inputs.sizePx.height > 0
        val region = if (!isProjectionAvailable || !hasArea) {
            null
        } else {
            val widthDp = with(inputs.density) { inputs.sizePx.width.toDp() }
            val heightDp = with(inputs.density) { inputs.sizePx.height.toDp() }
            val sheetTopPx = sheetTop()
            val sheetTopDp = if (sheetTopPx.isFinite()) with(inputs.density) { sheetTopPx.toDp() } else null
            projectCameraVisibleRegion(
                camera = camera,
                viewportWidth = widthDp,
                viewportHeight = heightDp,
                usablePadding = visibleSearchPadding(
                    viewportPadding = inputs.viewportPadding,
                    cameraFocusPadding = inputs.focusPadding,
                    layoutDirection = inputs.layoutDirection,
                    viewportHeight = heightDp,
                    sheetTop = sheetTopDp
                ),
                layoutDirection = inputs.layoutDirection
            )
        }
        visibleRegionFlow.value = region
        latestOnVisibleRegionChanged?.invoke(region)
    }

    private fun updateProjectionInputs(
        sizePx: IntSize,
        viewportPadding: PaddingValues,
        focusPadding: PaddingValues,
        density: Density,
        layoutDirection: LayoutDirection
    ) {
        latestProjectionInputs = ProjectionInputs(sizePx, viewportPadding, focusPadding, density, layoutDirection)
        publishVisibleRegion(cameraStateFlow.value)
    }

    private fun bindCallbacks(
        interactions: MapInteractionEvents,
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
        communityHandlerProvider: () -> CommunityMapInteractionHandler?
    ) {
        latestOnMapTap = interactions.onMapTap
        latestOnMapLongPress = interactions.onMapLongPress
        latestOnCameraChanged = interactions.onCameraChanged
        latestOnVisibleRegionChanged = interactions.onVisibleRegionChanged
        latestOnUserCameraGesture = interactions.onUserCameraGesture
        latestRouteEditHandlerProvider = routeEditHandlerProvider
        latestTrailDraftHandlerProvider = trailDraftHandlerProvider
        latestTrailPlacesHandlerProvider = trailPlacesHandlerProvider
        latestTrailPhotosHandlerProvider = trailPhotosHandlerProvider
        latestCommunityHandlerProvider = communityHandlerProvider
    }

    fun simulatePlacementCoordinate(coordinate: GeoCoordinate) {
        latestTrailPlacesHandlerProvider()?.onPlacementCoordinateChanged(coordinate)
    }

    /** Like the production renderer, only a places overlay that takes drops has a long-press surface. */
    fun simulatePlaceLongPress(coordinate: GeoCoordinate) {
        if (trailPlacesOverlayFlow.value?.allowLongPressDrop != true) return
        latestTrailPlacesHandlerProvider()?.onLongPressMap(coordinate)
    }

    fun simulatePlacePinTap(placeId: String) {
        latestTrailPlacesHandlerProvider()?.onTapPlacePin(placeId)
    }

    fun simulateCandidatePinTap(placeId: String) {
        latestTrailPlacesHandlerProvider()?.onTapCandidatePin(placeId)
    }

    fun simulateTrailStroke(stroke: TrailStroke) {
        if (trailDraftOverlayFlow.value?.drawing == true) latestTrailDraftHandlerProvider()?.onStroke(stroke)
    }

    /** Like the production renderer, the long-press surface is only there while a drawing is shown. */
    fun simulateTrailDraftLongPress(coordinate: GeoCoordinate, legEnds: TrailLegEnds? = null) {
        if (trailDraftOverlayFlow.value == null) return
        latestTrailDraftHandlerProvider()?.onDropPin(coordinate, legEnds)
    }

    fun simulateTrailDraftPinDrag(index: Int, toCoordinate: GeoCoordinate): Boolean {
        val handler = latestTrailDraftHandlerProvider()
        val started = handler != null && handler.onBeginPinDrag(index)
        if (started) {
            handler.onMovePinDrag(toCoordinate)
            handler.onEndPinDrag()
        }
        return started
    }

    fun simulateChooseTrailAlternative(legIndex: Int, alternativeIndex: Int) {
        latestTrailDraftHandlerProvider()?.onChooseAlternative(legIndex, alternativeIndex)
    }

    fun simulateHandleDrag(handle: RouteTrimHandle, towards: GeoCoordinate) {
        latestRouteEditHandlerProvider()?.onDragHandle(handle, towards)
    }

    fun simulateRoutePull(
        startOnRoute: GeoCoordinate,
        pullTo: GeoCoordinate,
        reachMeters: Double = DEFAULT_PULL_REACH_METERS
    ): Boolean {
        val handler = latestRouteEditHandlerProvider()
        val accepted = handler != null && handler.onBeginPull(startOnRoute, reachMeters)
        if (accepted) {
            handler.onMovePull(pullTo)
            handler.onEndPull(pullTo, movedEnough = true)
        }
        return accepted
    }

    @Composable
    override fun Render(
        cameraState: MapCameraState,
        cameraCommand: MapCameraCommand?,
        overlayState: MapOverlayState,
        viewportPadding: PaddingValues,
        interactions: MapInteractionEvents,
        onCameraCommandHandled: (Long) -> Unit,
        highlightState: StateFlow<MapRouteHighlight?>,
        liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
        modifier: Modifier,
        walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?>,
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
        communityOverlayState: StateFlow<MapCommunityOverlay?>,
        communityHandlerProvider: () -> CommunityMapInteractionHandler?,
        hikerPositionState: StateFlow<HikerPosition?>,
        hikerTrackingModeState: StateFlow<HikerTrackingMode>,
        cameraFocusPadding: PaddingValues,
        placeMarkerState: StateFlow<MapPlaceMarker?>,
        sheetTopProvider: () -> Float,
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
        isMapCovered: () -> Boolean
    ) {
        bindCallbacks(
            interactions = interactions,
            routeEditHandlerProvider = routeEditHandlerProvider,
            trailDraftHandlerProvider = trailDraftHandlerProvider,
            trailPlacesHandlerProvider = trailPlacesHandlerProvider,
            trailPhotosHandlerProvider = trailPhotosHandlerProvider,
            communityHandlerProvider = communityHandlerProvider
        )

        val focusPadding = rememberUpdatedState(cameraFocusPadding)
        LaunchedEffect(cameraFocusPadding) { cameraFocusPaddingFlow.value = cameraFocusPadding }
        ObserveProjectionInputs(viewportPadding = viewportPadding, cameraFocusPadding = cameraFocusPadding)
        SideEffect {
            sheetTop = sheetTopProvider
            this.isMapCovered = isMapCovered
        }
        SideEffect { renderCountFlow.value += 1 }
        ObserveOverlayFlows(
            cameraState = cameraState,
            cameraCommand = cameraCommand,
            focusPadding = focusPadding,
            overlayState = overlayState,
            viewportPadding = viewportPadding,
            interactions = interactions,
            onCameraCommandHandled = onCameraCommandHandled,
            highlightState = highlightState,
            liveRecordingOverlayState = liveRecordingOverlayState,
            walkCoverageOverlayState = walkCoverageOverlayState,
            routeEditOverlayState = routeEditOverlayState,
            trailDraftOverlayState = trailDraftOverlayState,
            trailPlacesOverlayState = trailPlacesOverlayState,
            trailPhotosOverlayState = trailPhotosOverlayState,
            communityOverlayState = communityOverlayState
        )
        ObserveHikerTracking(
            hikerPositionState = hikerPositionState,
            hikerTrackingModeState = hikerTrackingModeState,
            focusPadding = focusPadding
        )

        FakeOverlaySurface(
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
            placeMarkerState = placeMarkerState,
            walkTimeLeftState = walkTimeLeftState,
            viewportPadding = viewportPadding,
            modifier = modifier.onSizeChanged { size ->
                if (size != IntSize.Zero) appliedCameraPaddingFlow.value = focusPadding.value
                onMapSizeChanged(size, viewportPadding, focusPadding.value)
            }
        )
    }

    @Composable
    private fun ObserveProjectionInputs(viewportPadding: PaddingValues, cameraFocusPadding: PaddingValues) {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        LaunchedEffect(viewportPadding, cameraFocusPadding, density, layoutDirection) {
            val sizePx = latestProjectionInputs?.sizePx ?: IntSize.Zero
            updateProjectionInputs(sizePx, viewportPadding, cameraFocusPadding, density, layoutDirection)
        }
    }

    private fun onMapSizeChanged(size: IntSize, viewportPadding: PaddingValues, focusPadding: PaddingValues) {
        val current = latestProjectionInputs ?: return
        updateProjectionInputs(size, viewportPadding, focusPadding, current.density, current.layoutDirection)
    }

    private data class ProjectionInputs(
        val sizePx: IntSize,
        val viewportPadding: PaddingValues,
        val focusPadding: PaddingValues,
        val density: Density,
        val layoutDirection: LayoutDirection
    )

    /**
     * Mirrors the production renderer's tracking: records the dot and, while a tracking mode is
     * active, moves the fake camera with the same [MyLocationPolicy.cameraTarget] rules, again when
     * the focus padding changes. Like the production renderer it collects only while the screen is
     * started.
     */
    @Composable
    private fun ObserveHikerTracking(
        hikerPositionState: StateFlow<HikerPosition?>,
        hikerTrackingModeState: StateFlow<HikerTrackingMode>,
        focusPadding: State<PaddingValues>
    ) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(hikerPositionState, hikerTrackingModeState, focusPadding, lifecycle) {
            var lastAppliedMode = HikerTrackingMode.FREE
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    hikerTrackingModeState,
                    hikerPositionState,
                    snapshotFlow { focusPadding.value }
                ) { mode, position, _ -> mode to position }
                    .collect { (mode, position) ->
                        hikerTrackingModeFlow.value = mode
                        hikerPositionFlow.value = position
                        if (mode == HikerTrackingMode.FREE) lastAppliedMode = HikerTrackingMode.FREE
                        val current = cameraStateFlow.value
                        val target = position?.let {
                            MyLocationPolicy.cameraTarget(mode, lastAppliedMode, it, current.zoom)
                        } ?: return@collect
                        lastAppliedMode = mode
                        appliedCameraPaddingFlow.value = focusPadding.value
                        val next = current.copy(
                            center = target.center,
                            zoom = target.zoom ?: current.zoom,
                            bearing = target.bearing ?: current.bearing
                        )
                        cameraStateFlow.value = next
                        latestOnCameraChanged?.invoke(next)
                        publishVisibleRegion(next)
                    }
            }
        }
    }

    @Composable
    private fun FakeOverlaySurface(
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
        routeEditHandlerProvider: () -> RouteEditMapInteractionHandler?,
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
        trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler?,
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
        trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler?,
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
        trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler?,
        communityOverlayState: StateFlow<MapCommunityOverlay?>,
        communityHandlerProvider: () -> CommunityMapInteractionHandler?,
        hikerPositionState: StateFlow<HikerPosition?>,
        placeMarkerState: StateFlow<MapPlaceMarker?>,
        walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
        viewportPadding: PaddingValues,
        modifier: Modifier = Modifier
    ) {
        val editOverlay by routeEditOverlayState.collectAsStateWithLifecycle()
        val draftOverlay by trailDraftOverlayState.collectAsStateWithLifecycle()
        val placesOverlay by trailPlacesOverlayState.collectAsStateWithLifecycle()
        val photosOverlay by trailPhotosOverlayState.collectAsStateWithLifecycle()
        val communityOverlay by communityOverlayState.collectAsStateWithLifecycle()
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics { contentDescription = "Trail map" }
                .testTag(OpenHikesTestTags.TRAIL_MAP)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(viewportPadding)
            ) {
                FakeHikerPositionDot(hikerPositionState = hikerPositionState)
                FakePlaceMarker(placeMarkerState = placeMarkerState)
                FakeWalkTimeLeft(walkTimeLeftState = walkTimeLeftState, onShown = { walkTimeLeftFlow.value = it })
                if (editOverlay != null) {
                    FakeRouteEditHandles(
                        isSelectingStretch = editOverlay?.isSelectingStretch == true,
                        handlerProvider = routeEditHandlerProvider
                    )
                }
                draftOverlay?.let { currentDraft ->
                    FakeTrailDraftOverlayControls(
                        overlay = currentDraft,
                        handlerProvider = trailDraftHandlerProvider
                    )
                }
                placesOverlay?.takeIf { it.hasVisibleContent }?.let { currentPlaces ->
                    FakeTrailPlacesOverlayControls(
                        overlay = currentPlaces,
                        handlerProvider = trailPlacesHandlerProvider
                    )
                }
                photosOverlay?.takeIf { it.hasVisibleContent }?.let { currentPhotos ->
                    FakeTrailPhotosOverlayControls(
                        overlay = currentPhotos,
                        handlerProvider = trailPhotosHandlerProvider
                    )
                }
                communityOverlay?.takeIf { it.hasVisibleContent }?.let { currentCommunity ->
                    FakeCommunityOverlayControls(
                        overlay = currentCommunity,
                        handlerProvider = communityHandlerProvider
                    )
                }
            }
        }
    }

    @Suppress("LongParameterList")
    @Composable
    private fun ObserveOverlayFlows(
        cameraState: MapCameraState,
        cameraCommand: MapCameraCommand?,
        focusPadding: State<PaddingValues>,
        overlayState: MapOverlayState,
        viewportPadding: PaddingValues,
        interactions: MapInteractionEvents,
        onCameraCommandHandled: (Long) -> Unit,
        highlightState: StateFlow<MapRouteHighlight?>,
        liveRecordingOverlayState: StateFlow<MapRouteOverlay?>,
        walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?>,
        routeEditOverlayState: StateFlow<MapRouteEditOverlay?>,
        trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?>,
        trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?>,
        trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
        communityOverlayState: StateFlow<MapCommunityOverlay?>
    ) {
        LaunchedEffect(cameraState) {
            cameraStateFlow.value = cameraState
            publishVisibleRegion(cameraState)
        }
        LaunchedEffect(highlightState) { highlightState.collect { highlightStateFlow.value = it } }
        LaunchedEffect(liveRecordingOverlayState) {
            liveRecordingOverlayState.collect { liveRecordingOverlayFlow.value = it }
        }
        LaunchedEffect(walkCoverageOverlayState) {
            walkCoverageOverlayState.collect { walkCoverageOverlayFlow.value = it }
        }
        LaunchedEffect(routeEditOverlayState) { routeEditOverlayState.collect { routeEditOverlayFlow.value = it } }
        LaunchedEffect(trailDraftOverlayState) { trailDraftOverlayState.collect { trailDraftOverlayFlow.value = it } }
        LaunchedEffect(trailPlacesOverlayState) {
            trailPlacesOverlayState.collect { trailPlacesOverlayFlow.value = it }
        }
        LaunchedEffect(trailPhotosOverlayState) {
            trailPhotosOverlayState.collect { trailPhotosOverlayFlow.value = it }
        }
        LaunchedEffect(communityOverlayState) {
            communityOverlayState.collect { communityOverlayFlow.value = it }
        }
        LaunchedEffect(overlayState, viewportPadding) {
            overlayStateFlow.value = overlayState
            viewportPaddingFlow.value = viewportPadding
            interactions.onStyleReady()
        }
        LaunchedEffect(cameraCommand?.id) {
            val command = cameraCommand ?: return@LaunchedEffect
            val nextCamera = applyCommand(cameraStateFlow.value, command)
            cameraStateFlow.value = nextCamera
            handledCommandsFlow.value = handledCommandsFlow.value + command
            commandFocusPaddingsFlow.value = commandFocusPaddingsFlow.value + (command.id to focusPadding.value)
            if (command is MapCameraCommand.MoveTo || command is MapCameraCommand.FitBounds) {
                appliedCameraPaddingFlow.value = focusPadding.value
            }
            interactions.onCameraChanged(nextCamera)
            publishVisibleRegion(nextCamera)
            onCameraCommandHandled(command.id)
        }
    }

    @Composable
    private fun FakePlaceMarker(placeMarkerState: StateFlow<MapPlaceMarker?>) {
        val marker by placeMarkerState.collectAsStateWithLifecycle()
        LaunchedEffect(marker) { placeMarkerFlow.value = marker }
        val current = marker ?: return
        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = current.title }
                .testTag(OpenHikesTestTags.MAP_PLACE_MARKER)
        )
    }

    @Composable
    private fun FakeCommunityOverlayControls(
        overlay: MapCommunityOverlay,
        handlerProvider: () -> CommunityMapInteractionHandler?
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            overlay.areaPhotoGroups.forEach { group ->
                val tag = if (group.isGroup) {
                    OpenHikesTestTags.COMMUNITY_COMMONS_PHOTO_GROUP
                } else {
                    OpenHikesTestTags.COMMUNITY_COMMONS_PHOTO_PIN
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapAreaPhotoPin(group.groupId) }
                        .semantics { contentDescription = group.spokenLabel }
                        .testTag(tag)
                )
            }
            overlay.pins.forEach { pin ->
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapCommunityPin(pin.listingId) }
                        .semantics { contentDescription = pin.spokenLabel }
                        .testTag(OpenHikesTestTags.COMMUNITY_HIKE_PIN)
                )
            }
        }
    }

    @Composable
    private fun FakeTrailPhotosOverlayControls(
        overlay: MapTrailPhotosOverlay,
        handlerProvider: () -> TrailPhotosMapInteractionHandler?
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            overlay.pins.forEach { pin ->
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapPhotoPin(pin.id) }
                        .semantics {
                            contentDescription = pin.spokenLabel
                            selected = pin.id == overlay.selectedPinId
                        }
                        .testTag(OpenHikesTestTags.PHOTO_PIN)
                )
            }
            overlay.selectedPin?.let { selected ->
                Box(
                    modifier = Modifier
                        .size(width = 180.dp, height = 135.dp)
                        .clickable { handlerProvider()?.onTapPhotoCallout(selected.pin.photo.id) }
                        .semantics { contentDescription = selected.previewAccessibilityLabel }
                        .testTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW)
                ) {
                    selected.subtitle?.let { Text(text = it) }
                }
            }
        }
    }

    @Composable
    private fun FakeTrailPlacesOverlayControls(
        overlay: MapTrailPlacesOverlay,
        handlerProvider: () -> TrailPlacesMapInteractionHandler?
    ) {
        val context = LocalContext.current
        Row(modifier = Modifier.fillMaxSize()) {
            overlay.candidates.forEach { candidate ->
                val label = candidate.symbol.displayName(candidate.name, context)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapCandidatePin(candidate.id) }
                        .semantics { contentDescription = label }
                        .testTag(OpenHikesTestTags.HIKE_PLACE_CANDIDATE_PIN)
                )
            }
            overlay.pins.forEach { pin ->
                val label = pin.symbol.displayName(pin.name, context)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapPlacePin(pin.id) }
                        .semantics { contentDescription = label }
                        .testTag(OpenHikesTestTags.HIKE_PLACE_PIN)
                )
            }
            if (overlay.showCenterPlacementPin) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "New place location" }
                        .testTag(OpenHikesTestTags.HIKE_PLACE_PLACEHOLDER_PIN)
                )
            }
        }
    }

    @Composable
    private fun FakeTrailDraftOverlayControls(
        overlay: MapTrailDraftOverlay,
        handlerProvider: () -> TrailDraftMapInteractionHandler?
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (overlay.draggedPinIndex == null && overlay.previewCoordinates.size >= 2) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .semantics { contentDescription = "Preview leg" }
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_PREVIEW)
                )
            }
            if (overlay.droppedPin != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapDroppedPin() }
                        .semantics { contentDescription = "Dropped Pin" }
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_DROPPED_PIN)
                )
            }
            overlay.routeTimeBubble?.let { bubble ->
                Text(
                    text = bubble.label,
                    modifier = Modifier
                        .semantics { contentDescription = bubble.spokenDescription }
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_ROUTE_TIME)
                )
            }
            overlay.legs.forEach { leg ->
                leg.alternatives.forEach { alt ->
                    Text(
                        text = alt.formattedTime,
                        modifier = Modifier
                            .clickable {
                                handlerProvider()?.onChooseAlternative(alt.legIndex, alt.alternativeIndex)
                            }
                            .semantics { contentDescription = alt.spokenDescription }
                            .testTag(OpenHikesTestTags.TRAIL_DRAFT_ALTERNATIVE_TIME)
                    )
                }
            }
            overlay.photoPins.forEach { photo -> FakeTrailDraftPhotoPin(photo, handlerProvider) }
            overlay.pins.forEach { pin ->
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clickable { handlerProvider()?.onTapStopPin(pin.id) }
                        .semantics { contentDescription = pin.label }
                        .testTag(OpenHikesTestTags.trailDraftPin(pin.index + 1))
                )
            }
        }
    }

    @Composable
    private fun FakeRouteEditHandles(
        isSelectingStretch: Boolean,
        handlerProvider: () -> RouteEditMapInteractionHandler?
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            FakeHandleNode(
                handle = RouteTrimHandle.START,
                label = if (isSelectingStretch) "Start of stretch" else "Start of route",
                tag = OpenHikesTestTags.ROUTE_TRIM_START_HANDLE,
                handlerProvider = handlerProvider,
                modifier = Modifier.align(Alignment.TopStart)
            )
            FakeHandleNode(
                handle = RouteTrimHandle.END,
                label = if (isSelectingStretch) "End of stretch" else "End of route",
                tag = OpenHikesTestTags.ROUTE_TRIM_END_HANDLE,
                handlerProvider = handlerProvider,
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }
    }

    private fun applyCommand(current: MapCameraState, command: MapCameraCommand): MapCameraState = when (command) {
        is MapCameraCommand.MoveTo -> current.copy(
            center = command.center,
            zoom = (command.zoom ?: current.zoom).coerceIn(
                MapCameraState.MIN_ZOOM,
                MapCameraState.MAX_ZOOM
            ),
            bearing = command.bearing ?: current.bearing,
            pitch = command.pitch ?: current.pitch
        )

        is MapCameraCommand.FitBounds -> current.copy(
            center = command.bounds.center,
            zoom = if (command.bounds.isSinglePoint) FIT_POINT_ZOOM else current.zoom
        )

        is MapCameraCommand.ZoomIn -> current.zoomedIn(command.delta)
        is MapCameraCommand.ZoomOut -> current.zoomedOut(command.delta)
        is MapCameraCommand.ResetNorth -> current.resetNorth()
    }

    private companion object {
        const val FIT_POINT_ZOOM = 14.0
        const val DEFAULT_PULL_REACH_METERS = 500.0
    }
}

@Composable
private fun FakeHikerPositionDot(hikerPositionState: StateFlow<HikerPosition?>) {
    val position by hikerPositionState.collectAsStateWithLifecycle()
    if (position == null) return
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = "Your location" }
            .testTag(OpenHikesTestTags.MAP_HIKER_POSITION)
    )
}

@Composable
private fun FakeHandleNode(
    handle: RouteTrimHandle,
    label: String,
    tag: String,
    handlerProvider: () -> RouteEditMapInteractionHandler?,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = label
                customActions = listOf(
                    CustomAccessibilityAction("Move forward along route") {
                        handlerProvider()?.onAdjustHandle(handle, 1)
                        true
                    },
                    CustomAccessibilityAction("Move backward along route") {
                        handlerProvider()?.onAdjustHandle(handle, -1)
                        true
                    }
                )
            }
            .testTag(tag)
    )
}

/**
 * Hands the walk's time left to [onShown] and draws the production capsule for it, in the middle
 * of the fake map since nothing here projects coordinates.
 */
@Composable
private fun BoxScope.FakeWalkTimeLeft(
    walkTimeLeftState: StateFlow<MapWalkTimeLeft?>,
    onShown: (MapWalkTimeLeft?) -> Unit
) {
    val timeLeft by walkTimeLeftState.collectAsStateWithLifecycle()
    LaunchedEffect(timeLeft) { onShown(timeLeft) }
    val current = timeLeft ?: return
    WalkTimeLeftBubble(minutesLeft = current.minutesLeft, modifier = Modifier.align(Alignment.Center))
}

/** A found photo's pin, as the real map draws it: one tap target per spot, named by its credit or count. */
@Composable
private fun FakeTrailDraftPhotoPin(
    photo: MapCommonsPhotoPinItem,
    handlerProvider: () -> TrailDraftMapInteractionHandler?
) {
    val tag = if (photo.isGroup) {
        TrailPhotoTestTags.TRAIL_DRAFT_PHOTO_GROUP
    } else {
        TrailPhotoTestTags.TRAIL_DRAFT_PHOTO_PIN
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable { handlerProvider()?.onTapPhotoPin(photo.groupId) }
            .semantics { contentDescription = photo.spokenLabel }
            .testTag(tag)
    )
}
