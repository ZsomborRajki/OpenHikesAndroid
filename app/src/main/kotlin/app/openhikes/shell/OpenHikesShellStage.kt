package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapInteractionEvents
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.TrailMapHost
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow

private val SheetPeekViewportInset = 112.dp
private val SheetBelowSearchGap = 8.dp

/**
 * Layout measurements shared by the map viewport and the chrome around it. [topChromeInset] is
 * the height of the top search bar and the home chips when they are showing, and
 * [sheetExpandedTop] is where the fully expanded sheet stops so both stay usable above it.
 */
@Immutable
private data class ViewportChromeMetrics(
    val sidePanelEdge: Dp,
    val viewportPadding: PaddingValues,
    val topChromeInset: Dp,
    val sheetExpandedTop: Dp
)

/**
 * The map-first stage: the permanent map and its floating controls, the adaptive sheet or side
 * panel hosting the shared back stack, and on the compact home screen the top search bar with the
 * home chips beneath it.
 */
@Composable
internal fun OpenHikesShellStage(
    trailMapRenderer: TrailMapRenderer,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    chromeUiState: MapChromeUiState,
    initialCameraState: MapCameraState,
    pendingCameraCommand: MapCameraCommand?,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    activityCapsuleDialogs: ShellActivityCapsuleDialogsState,
    activityCapsuleDialogCallbacks: ShellActivityCapsuleDialogCallbacks,
    cameraActions: ShellMapCameraActions,
    attributionActions: ShellAttributionActions,
    topSearch: ShellTopSearch,
    modifier: Modifier = Modifier
) {
    var sheetTopOffsetProvider by remember { mutableStateOf<() -> Float>({ 0f }) }
    var topSearchExtent by remember { mutableStateOf(MapTopSearchBarDefaultExtent) }
    var homeChipsExtent by remember { mutableStateOf(HomeChipRowDefaultExtent) }
    // Updated during composition, so a bar disposed by this same recomposition reads the new state.
    val isHomeCoveredByRoute by rememberUpdatedState(navHostState.coversHome)
    val showTopSearch = shellLayout.showsTopSearch(navHostState)
    val topChromeInset = if (showTopSearch) topSearchExtent + homeChipsExtent else 0.dp
    SyncMapStatusBarAppearance(chromeUiState.overlayState.mapStyleId, shellLayout, navHostState)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
            .testTag(OpenHikesTestTags.APP_ROOT)
    ) {
        var measuredPanelEdge by remember(maxWidth, shellLayout) { mutableStateOf<Dp?>(null) }
        val metrics = rememberViewportChromeMetrics(shellLayout, navHostState, measuredPanelEdge, topChromeInset)

        ShellMapLayer(
            trailMapRenderer = trailMapRenderer,
            shellLayout = shellLayout,
            navHostState = navHostState,
            chromeUiState = chromeUiState,
            initialCameraState = initialCameraState,
            pendingCameraCommand = pendingCameraCommand,
            routeHighlightState = routeHighlightState,
            mapOverlays = mapOverlays,
            isRecordingActive = isRecordingActive,
            chromeBundle = chromeBundle,
            cameraActions = cameraActions,
            attributionActions = attributionActions,
            metrics = metrics,
            sheetTopOffsetProvider = sheetTopOffsetProvider
        )
        AdaptiveChromeHost(
            shellLayout = shellLayout,
            navHostState = navHostState,
            sheetExpandedTop = metrics.sheetExpandedTop,
            onSheetTopOffsetChange = { sheetTopOffsetProvider = it },
            onPanelEdgeChanged = { measuredPanelEdge = it }
        )
        if (showTopSearch) {
            MapHomeTopChrome(
                navHostState = navHostState,
                topSearch = topSearch,
                isCoveredByRoute = { isHomeCoveredByRoute },
                onSearchExtentChanged = { topSearchExtent = it },
                onChipsExtentChanged = { homeChipsExtent = it },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        ShellActivityCapsuleDialogs(activityCapsuleDialogs, activityCapsuleDialogCallbacks)
    }
}

/**
 * Top chrome of the compact home screen: the search pill with the home chips beneath it, where
 * Google Maps puts its category chips. The chips stay above the sheet at every detent, because
 * *Community trails* decides what the sheet lists.
 *
 * Each part reports the height it takes below the status bar, so map chrome and the expanded
 * sheet start beneath both at any font scale.
 */
@Composable
private fun MapHomeTopChrome(
    navHostState: ShellNavigationHostState,
    topSearch: ShellTopSearch,
    isCoveredByRoute: () -> Boolean,
    onSearchExtentChanged: (Dp) -> Unit,
    onChipsExtentChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    Column(modifier = modifier) {
        MapTopSearchBar(
            scope = navHostState.homeScope,
            isSearchActive = navHostState.isSearchActive,
            currentQuery = topSearch.currentQuery,
            content = topSearch.content,
            isCoveredByRoute = isCoveredByRoute,
            onExtentChanged = onSearchExtentChanged
        )
        HomeChipRow(
            chips = navHostState.homeScope.chips,
            floatsOverMap = true,
            contentPadding = HomeChipRowOverMapPadding,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .onSizeChanged { size -> onChipsExtentChanged(with(density) { size.height.toDp() }) }
        )
    }
}

/**
 * The permanent map with its floating controls on top. The controls step aside for routes that
 * take over the whole window.
 */
@Composable
private fun ShellMapLayer(
    trailMapRenderer: TrailMapRenderer,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    chromeUiState: MapChromeUiState,
    initialCameraState: MapCameraState,
    pendingCameraCommand: MapCameraCommand?,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    cameraActions: ShellMapCameraActions,
    attributionActions: ShellAttributionActions,
    metrics: ViewportChromeMetrics,
    sheetTopOffsetProvider: () -> Float
) {
    ShellTrailMap(
        trailMapRenderer = trailMapRenderer,
        initialCameraState = initialCameraState,
        pendingCameraCommand = pendingCameraCommand,
        overlayState = chromeUiState.overlayState,
        viewportPadding = metrics.viewportPadding,
        cameraActions = cameraActions,
        routeHighlightState = routeHighlightState,
        mapOverlays = mapOverlays,
        cameraChrome = chromeBundle.cameraChrome
    )
    if (!navHostState.fillsEntireWindow) {
        ShellFloatingControlsOverlay(
            shellLayout = shellLayout,
            navHostState = navHostState,
            sheetTopOffsetProvider = sheetTopOffsetProvider,
            metrics = metrics,
            chromeUiState = chromeUiState,
            isRecordingActive = isRecordingActive,
            chromeBundle = chromeBundle,
            attributionActions = attributionActions
        )
    }
}

/**
 * Search and the home chips float over the map only on the compact home screen. Wide windows
 * dock them in the side panel instead, and pushed routes keep the whole map for themselves.
 */
private fun ShellLayout.showsTopSearch(navHostState: ShellNavigationHostState): Boolean =
    this == ShellLayout.BOTTOM_SHEET && !navHostState.coversHome

/** Whether a route has been opened over the home screen, taking the top search bar's place. */
private val ShellNavigationHostState.coversHome: Boolean
    get() = !isHomeOnTop || fillsEntireWindow

@Composable
private fun ShellFloatingControlsOverlay(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    sheetTopOffsetProvider: () -> Float,
    metrics: ViewportChromeMetrics,
    chromeUiState: MapChromeUiState,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    attributionActions: ShellAttributionActions
) {
    MapFloatingControls(
        shellLayout = shellLayout,
        sheetDetent = navHostState.sheetDetent,
        sheetTopOffsetProvider = sheetTopOffsetProvider,
        sidePanelEdge = metrics.sidePanelEdge,
        overlayState = chromeUiState.overlayState,
        showAttributionDialog = chromeUiState.showAttributionDialog,
        isMapModesOpen = navHostState.isMapModesOpen,
        isRecordingActive = isRecordingActive,
        isOnHome = navHostState.isHomeOnTop,
        showsCommunityChip = navHostState.homeScope.chips.showsCommunityChip,
        topChromeInset = metrics.topChromeInset,
        cameraChrome = chromeBundle.cameraChrome,
        walkChrome = chromeBundle.walkChrome,
        placesChrome = MapPlacesChromeState(searchAreaPill = chromeBundle.searchAreaPill),
        communityChrome = chromeBundle.communityChrome,
        weatherChrome = chromeBundle.weatherChrome,
        activityChrome = chromeBundle.activityChrome,
        tipChrome = chromeBundle.tipChrome,
        myLocationChrome = chromeBundle.myLocationChrome,
        onOpenRecording = {
            chromeBundle.tipChrome.onCreationPillUsed(FirstRunTip.RECORD_HIKE)
            navHostState.onOpenRecording()
        },
        onOpenMapModes = navHostState.onOpenMapModes,
        onOpenAttributionDialog = attributionActions.onOpenAttributionDialog,
        onDismissAttributionDialog = attributionActions.onDismissAttributionDialog,
        onOpenUrl = attributionActions.onOpenUrl
    )
}

@Composable
private fun ShellTrailMap(
    trailMapRenderer: TrailMapRenderer,
    initialCameraState: MapCameraState,
    pendingCameraCommand: MapCameraCommand?,
    overlayState: MapOverlayState,
    viewportPadding: PaddingValues,
    cameraActions: ShellMapCameraActions,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    cameraChrome: MapCameraChromeState
) {
    TrailMapHost(
        renderer = trailMapRenderer,
        modifier = Modifier.mapCameraAccessibilityActions(cameraChrome),
        cameraState = initialCameraState,
        cameraCommand = pendingCameraCommand,
        overlayState = overlayState,
        viewportPadding = viewportPadding,
        interactions = MapInteractionEvents(
            onCameraChanged = cameraActions.onCameraChanged,
            onMapTap = cameraActions.onMapTap,
            onUserCameraGesture = cameraActions.onUserCameraGesture
        ),
        onCameraCommandHandled = cameraActions.onCameraCommandHandled,
        highlightState = routeHighlightState,
        liveRecordingOverlayState = mapOverlays.liveRecordingOverlayState,
        walkCoverageOverlayState = mapOverlays.walkCoverageOverlayState,
        routeEditOverlayState = mapOverlays.routeEditOverlayState,
        routeEditHandlerProvider = mapOverlays.routeEditHandlerProvider,
        trailDraftOverlayState = mapOverlays.trailDraftOverlayState,
        trailDraftHandlerProvider = mapOverlays.trailDraftHandlerProvider,
        trailPlacesOverlayState = mapOverlays.trailPlacesOverlayState,
        trailPlacesHandlerProvider = mapOverlays.trailPlacesHandlerProvider,
        trailPhotosOverlayState = mapOverlays.trailPhotosOverlayState,
        trailPhotosHandlerProvider = mapOverlays.trailPhotosHandlerProvider,
        communityOverlayState = mapOverlays.communityOverlayState,
        communityHandlerProvider = mapOverlays.communityHandlerProvider,
        hikerPositionState = mapOverlays.hikerPositionState,
        hikerTrackingModeState = mapOverlays.hikerTrackingModeState
    )
}

/**
 * Offers zoom and north-up as accessibility actions on the map itself. Phones have no zoom
 * buttons, so this is how TalkBack and Switch Access users change the camera without multi-finger
 * gestures.
 */
@Composable
private fun Modifier.mapCameraAccessibilityActions(cameraChrome: MapCameraChromeState): Modifier {
    val zoomInLabel = stringResource(R.string.map_zoom_in_description)
    val zoomOutLabel = stringResource(R.string.map_zoom_out_description)
    val resetNorthLabel = stringResource(R.string.map_reset_north_description)
    return semantics {
        customActions = listOf(
            CustomAccessibilityAction(zoomInLabel) {
                cameraChrome.onZoomIn()
                true
            },
            CustomAccessibilityAction(zoomOutLabel) {
                cameraChrome.onZoomOut()
                true
            },
            CustomAccessibilityAction(resetNorthLabel) {
                cameraChrome.onResetNorth()
                true
            }
        )
    }
}

@Composable
private fun BoxWithConstraintsScope.rememberViewportChromeMetrics(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    measuredPanelEdge: Dp?,
    topChromeInset: Dp
): ViewportChromeMetrics {
    val availableWidth = maxWidth
    val availableHeight = maxHeight
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val safeStart = safePadding.calculateStartPadding(layoutDirection)
    val safeTop = safePadding.calculateTopPadding()
    val safeEnd = safePadding.calculateEndPadding(layoutDirection)
    val safeBottom = safePadding.calculateBottomPadding()

    val panelAvailableWidth = (availableWidth - safeStart - safeEnd - SidePanelOuterPadding * 2).coerceAtLeast(0.dp)
    val calculatedPanelEdge = safeStart + SidePanelOuterPadding + calculateSidePanelWidth(panelAvailableWidth)
    val effectivePanelEdge = (measuredPanelEdge ?: calculatedPanelEdge).coerceAtMost(availableWidth)

    val viewportTop = safeTop + topChromeInset
    val viewportPadding = if (shellLayout == ShellLayout.SIDE_PANEL) {
        PaddingValues(start = effectivePanelEdge, top = viewportTop, end = safeEnd, bottom = safeBottom)
    } else {
        val peekBottom = SheetPeekViewportInset + safeBottom
        val bottomInset = if (navHostState.isCenterPlacementActive && navHostState.sheetDetent != SheetDetent.PEEK) {
            (availableHeight * (1f - SHEET_HALF_SCREEN_TOP_FRACTION)).coerceAtLeast(peekBottom)
        } else {
            peekBottom
        }
        PaddingValues(start = safeStart, top = viewportTop, end = safeEnd, bottom = bottomInset)
    }
    return ViewportChromeMetrics(
        sidePanelEdge = effectivePanelEdge,
        viewportPadding = viewportPadding,
        topChromeInset = topChromeInset,
        sheetExpandedTop = if (topChromeInset > 0.dp) viewportTop + SheetBelowSearchGap else SheetTopSafeMargin
    )
}

@Composable
private fun AdaptiveChromeHost(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    sheetExpandedTop: Dp,
    onSheetTopOffsetChange: (() -> Float) -> Unit,
    onPanelEdgeChanged: (Dp) -> Unit
) {
    val sheetContent = navHostState.navigationContent
    when {
        navHostState.fillsEntireWindow -> Box(modifier = Modifier.fillMaxSize()) { sheetContent() }
        shellLayout == ShellLayout.SIDE_PANEL -> MapSidePanel(
            fillsWindow = navHostState.isPhotoViewerCoveringMap,
            onPanelEdgeChanged = onPanelEdgeChanged,
            content = sheetContent
        )
        else -> MapBottomSheet(
            detent = navHostState.sheetDetent,
            onDetentChange = navHostState.onDetentChange,
            onSheetTopOffsetChange = onSheetTopOffsetChange,
            expandedTop = sheetExpandedTop,
            content = sheetContent
        )
    }
}
