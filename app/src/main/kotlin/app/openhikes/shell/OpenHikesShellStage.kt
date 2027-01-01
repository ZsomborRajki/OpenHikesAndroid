package app.openhikes.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapInteractionEvents
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapTapOrder
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.NoSheetTop
import app.openhikes.core.map.R as CoreMapR
import app.openhikes.core.map.TrailMapHost
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.mapMarkerHost
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow

private val SheetPeekViewportInset = 112.dp
private val SheetBelowSearchGap = 8.dp

/**
 * Layout measurements shared by the map viewport and the chrome around it. [topChromeInset] is
 * the height of the home search and chips or the hike detail chips. [sheetExpandedTop] is where
 * the fully expanded sheet stops so those controls stay usable above it.
 *
 * [viewportPadding] covers what hides the map for good: the top chrome, the side panel, and the
 * peeking sheet. [cameraFocusPadding] is the rest of a sheet raised above its peek, which camera
 * moves that frame something keep clear but the viewport does not; see [TrailMapHost].
 */
@Immutable
private data class ViewportChromeMetrics(
    val sidePanelEdge: Dp,
    val viewportPadding: PaddingValues,
    val cameraFocusPadding: PaddingValues,
    val topChromeInset: Dp,
    val sheetExpandedTop: Dp,
    val homeSheetExpandedTop: Dp
)

/**
 * The map-first stage: the permanent map and its floating controls, the adaptive sheet or side
 * panel hosting the shared back stack, and on the compact home screen the top search bar with the
 * home chips beneath it.
 *
 * The map itself waits for [initialCameraState], which is `null` for the few milliseconds it takes
 * to read where the map was left, so it opens there instead of on the default spot and jumping.
 *
 * On the compact home screen a tap on bare map clears the way to it, as in Google Maps: a raised
 * sheet drops to its peek, and once it is down a tap hides the sheet and the floating chrome
 * until the next tap or Back. The map credits and an activity under way stay on screen, and the
 * map itself never moves.
 */
@Composable
internal fun OpenHikesShellStage(
    trailMapRenderer: TrailMapRenderer,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    chromeUiState: ShellMapState,
    initialCameraState: MapCameraState?,
    pendingCameraCommandState: StateFlow<MapCameraCommand?>,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    capsuleDialogs: ShellActivityCapsuleDialogsState,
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
    val hikeRow = navHostState.hikeDetailMapActions
    var hikeInset by remember(hikeRow) { mutableStateOf(HomeChipRowDefaultExtent) }
    val bareMapTaps = rememberBareMapTaps(shellLayout, navHostState, cameraActions)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
            .mapMarkerHost()
            .testTag(OpenHikesTestTags.APP_ROOT)
    ) {
        var panelEdge by remember(maxWidth, shellLayout) { mutableStateOf<Dp?>(null) }
        val homeTopInset = topSearchExtent + homeChipsExtent
        val metrics = rememberViewportChromeMetrics(shellLayout, navHostState, panelEdge, homeTopInset, hikeInset)

        ShellMapLayer(
            trailMapRenderer = trailMapRenderer,
            shellLayout = shellLayout,
            navHostState = navHostState,
            chromeUiState = chromeUiState,
            initialCameraState = initialCameraState,
            pendingCameraCommandState = pendingCameraCommandState,
            routeHighlightState = routeHighlightState,
            mapOverlays = mapOverlays,
            isRecordingActive = isRecordingActive,
            chromeBundle = chromeBundle,
            bareMapTaps = bareMapTaps,
            attributionActions = attributionActions,
            metrics = metrics,
            sheetTopOffsetProvider = sheetTopOffsetProvider
        )
        AdaptiveChromeHost(
            shellLayout = shellLayout,
            mapStyleId = chromeUiState.mapStyleId,
            navHostState = navHostState,
            isSheetHidden = bareMapTaps.isChromeHidden,
            sheetExpandedTop = metrics.sheetExpandedTop,
            homeSheetExpandedTop = metrics.homeSheetExpandedTop,
            onSheetTopOffsetChange = { sheetTopOffsetProvider = it },
            onPanelEdgeChanged = { panelEdge = it }
        )
        if (hikeRow != null) HikeMapActionRow(hikeRow, { hikeInset = it }, Modifier.align(Alignment.TopCenter))
        if (shellLayout.showsTopSearch(navHostState)) {
            SlidingHomeTopChrome(
                isVisible = !bareMapTaps.isChromeHidden,
                navHostState = navHostState,
                topSearch = topSearch,
                isCoveredByRoute = { isHomeCoveredByRoute },
                onSearchExtentChanged = { topSearchExtent = it },
                onChipsExtentChanged = { homeChipsExtent = it },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        StageCapsuleDialogs(capsuleDialogs, activityCapsuleDialogCallbacks, navHostState, chromeUiState)
    }
}

/** The capsule's dialogs, with what they need to know of the rest of the stage. */
@Composable
private fun StageCapsuleDialogs(
    dialogs: ShellActivityCapsuleDialogsState,
    callbacks: ShellActivityCapsuleDialogCallbacks,
    navHostState: ShellNavigationHostState,
    map: ShellMapState
) {
    ShellActivityCapsuleDialogs(
        state = dialogs,
        callbacks = callbacks,
        isRecordingOnTop = navHostState.isRecordingOnTop,
        distanceUnit = { map.controls.distanceUnit }
    )
}

/**
 * [MapHomeTopChrome] sliding up out of the way while the hiker looks at the bare map. It keeps its
 * last measured height meanwhile, so the map's viewport, and with it the map, never moves.
 */
@Composable
private fun SlidingHomeTopChrome(
    isVisible: Boolean,
    navHostState: ShellNavigationHostState,
    topSearch: ShellTopSearch,
    isCoveredByRoute: () -> Boolean,
    onSearchExtentChanged: (Dp) -> Unit,
    onChipsExtentChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn() + slideInVertically { height -> -height },
        exit = fadeOut() + slideOutVertically { height -> -height },
        modifier = modifier
    ) {
        MapHomeTopChrome(
            navHostState = navHostState,
            topSearch = topSearch,
            isCoveredByRoute = isCoveredByRoute,
            onSearchExtentChanged = onSearchExtentChanged,
            onChipsExtentChanged = onChipsExtentChanged
        )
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
    chromeUiState: ShellMapState,
    initialCameraState: MapCameraState?,
    pendingCameraCommandState: StateFlow<MapCameraCommand?>,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    bareMapTaps: BareMapTaps,
    attributionActions: ShellAttributionActions,
    metrics: ViewportChromeMetrics,
    sheetTopOffsetProvider: () -> Float
) {
    val isChromeHidden = bareMapTaps.isChromeHidden
    val feedback = LocalHapticFeedback.current
    val droppedPinTitle = stringResource(R.string.map_dropped_pin_title)
    val currentNavHostState by rememberUpdatedState(navHostState)
    val currentShellLayout by rememberUpdatedState(shellLayout)
    if (initialCameraState != null) {
        val dropPin: (GeoCoordinate) -> Unit = { coordinate ->
            val host = currentNavHostState
            if (host.canDropPin) {
                feedback.performHapticFeedback(InteractionHaptic.PIN_DROPPED.type)
                bareMapTaps.cameraActions.onPinDropped(coordinate, droppedPinTitle)
                host.onDropPin(droppedPin(coordinate, droppedPinTitle))
            }
        }
        ShellTrailMap(
            trailMapRenderer = trailMapRenderer,
            initialCameraState = initialCameraState,
            pendingCameraCommandState = pendingCameraCommandState,
            chromeUiState = chromeUiState,
            viewportPadding = metrics.viewportPadding,
            cameraFocusPadding = metrics.cameraFocusPadding,
            // Only a compact sheet that shows covers the map from below; the side panel sits in the
            // viewport padding, and a hidden sheet has slid away.
            sheetTopProvider = if (shellLayout == ShellLayout.BOTTOM_SHEET && !isChromeHidden) {
                sheetTopOffsetProvider
            } else {
                NoSheetTop
            },
            isMapCovered = remember { { currentNavHostState.coversMap(currentShellLayout) } },
            isOutOfReach = navHostState.fillsEntireWindow || navHostState.dimsMap,
            cameraActions = bareMapTaps.cameraActions,
            routeHighlightState = routeHighlightState,
            mapOverlays = mapOverlays,
            cameraChrome = chromeBundle.cameraChrome,
            bareMapOutcome = bareMapTaps.outcome,
            onBareMapAction = bareMapTaps.onBareMapTap,
            onMapLongPress = dropPin,
            onDropPinAtMapCenter = if (navHostState.canDropPin) {
                { dropPin(bareMapTaps.cameraActions.mapCenter() ?: initialCameraState.center) }
            } else {
                null
            }
        )
    }
    if (!navHostState.fillsEntireWindow) {
        ShellFloatingControlsOverlay(
            shellLayout = shellLayout,
            navHostState = navHostState,
            sheetTopOffsetProvider = sheetTopOffsetProvider,
            metrics = metrics,
            chromeUiState = chromeUiState,
            isRecordingActive = isRecordingActive,
            chromeBundle = chromeBundle,
            attributionActions = attributionActions,
            isChromeHidden = isChromeHidden
        )
    }
}

/**
 * Search and the home chips float over the map only on the compact home screen. Wide windows
 * dock them in the side panel instead.
 */
private fun ShellLayout.showsTopSearch(navHostState: ShellNavigationHostState): Boolean =
    this == ShellLayout.BOTTOM_SHEET && !navHostState.coversHome

/** Whether a route has been opened over the home screen, taking the top search bar's place. */
private val ShellNavigationHostState.coversHome: Boolean
    get() = !isHomeOnTop || fillsEntireWindow

/**
 * Only the home map takes a dropped pin. Other screens use long presses themselves (Trail Maker,
 * placing a place) or own the map.
 */
private val ShellNavigationHostState.canDropPin: Boolean
    get() = isHomeOnTop && !fillsEntireWindow

@Composable
private fun ShellFloatingControlsOverlay(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    sheetTopOffsetProvider: () -> Float,
    metrics: ViewportChromeMetrics,
    chromeUiState: ShellMapState,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    attributionActions: ShellAttributionActions,
    isChromeHidden: Boolean
) {
    // Read out of the host state, which is new on each pass, so that the Record callback is not.
    val openRecording = navHostState.onOpenRecording
    val tipChrome = chromeBundle.tipChrome
    MapFloatingControls(
        shellLayout = shellLayout,
        sheetDetent = navHostState.sheetDetent,
        sheetTopOffsetProvider = sheetTopOffsetProvider,
        sidePanelEdge = metrics.sidePanelEdge,
        overlayState = chromeUiState.controls,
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
        basemapChrome = chromeBundle.basemapChrome,
        activityChrome = chromeBundle.activityChrome,
        tipChrome = tipChrome,
        myLocationChrome = chromeBundle.myLocationChrome,
        onOpenRecording = {
            tipChrome.onCreationPillUsed(FirstRunTip.RECORD_HIKE)
            openRecording()
        },
        onOpenMapModes = navHostState.onOpenMapModes,
        isChromeHidden = isChromeHidden,
        isDimmed = navHostState.dimsMap,
        onOpenAttributionDialog = attributionActions.onOpenAttributionDialog,
        onDismissAttributionDialog = attributionActions.onDismissAttributionDialog,
        onOpenUrl = attributionActions.onOpenUrl
    )
}

@Composable
private fun ShellTrailMap(
    trailMapRenderer: TrailMapRenderer,
    initialCameraState: MapCameraState,
    pendingCameraCommandState: StateFlow<MapCameraCommand?>,
    chromeUiState: ShellMapState,
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    sheetTopProvider: () -> Float,
    isMapCovered: () -> Boolean,
    isOutOfReach: Boolean,
    cameraActions: ShellMapCameraActions,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    mapOverlays: ShellMapOverlays,
    cameraChrome: MapCameraChromeState,
    bareMapOutcome: BareMapTapOutcome?,
    onBareMapAction: () -> Unit,
    onMapLongPress: (GeoCoordinate) -> Unit,
    onDropPinAtMapCenter: (() -> Unit)?
) {
    // Collected here and no higher: a recording sends one command a fix to keep the camera on the
    // hiker. Reading it here keeps both sending and handling it from recomposing the whole shell.
    val pendingCameraCommand by pendingCameraCommandState.collectAsStateWithLifecycle()
    val tapOrder = remember { MapTapOrder() }
    TrailMapHost(
        renderer = trailMapRenderer,
        modifier = Modifier.mapCameraAccessibilityActions(
            cameraChrome = cameraChrome,
            bareMapOutcome = bareMapOutcome,
            onBareMapAction = onBareMapAction,
            onDropPinAtMapCenter = onDropPinAtMapCenter,
            photosOverlayState = mapOverlays.trailPhotosOverlayState,
            onClosePhoto = {
                tapOrder.onMarkerTapped()
                mapOverlays.onClosePhotoPreview()
            }
        ).then(if (isOutOfReach) HiddenFromAccessibility else Modifier),
        cameraState = initialCameraState,
        cameraCommand = pendingCameraCommand,
        overlayState = chromeUiState.overlay,
        viewportPadding = viewportPadding,
        interactions = MapInteractionEvents(
            tapOrder = tapOrder,
            onCameraChanged = cameraActions.onCameraChanged,
            onVisibleRegionChanged = cameraActions.onVisibleRegionChanged,
            onMapTap = { coordinate -> cameraActions.onMapTap(coordinate) },
            onUserCameraGesture = cameraActions.onUserCameraGesture,
            onMapLongPress = onMapLongPress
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
        hikerTrackingModeState = mapOverlays.hikerTrackingModeState,
        cameraFocusPadding = cameraFocusPadding,
        placeMarkerState = mapOverlays.placeMarkerState,
        sheetTopProvider = sheetTopProvider,
        walkTimeLeftState = mapOverlays.walkTimeLeftState,
        isMapCovered = isMapCovered
    )
}

/**
 * A pin the hiker dropped on the home map, with a long press or at the map's center through its
 * accessibility action. It opens the same sheet as a searched place, named the way Google Maps
 * names one, with its coordinates in the sheet.
 */
private fun droppedPin(coordinate: GeoCoordinate, title: String): MapPlaceSuggestion = MapPlaceSuggestion(
    id = DROPPED_PIN_ID,
    title = title,
    coordinate = coordinate
)

private const val DROPPED_PIN_ID = "dropped-pin"

/** For a map no finger can reach either, under a full-window screen or dimmed beside Settings. */
private val HiddenFromAccessibility = Modifier.semantics { hideFromAccessibility() }

/**
 * Offers zoom and north-up as accessibility actions on the map itself. Phones have no zoom
 * buttons, so this is how TalkBack and Switch Access users change the camera without multi-finger
 * gestures.
 *
 * They cannot tap or long-press a spot on the map either, so the map also offers what a tap on
 * bare map does and, on the home screen, dropping a pin. The pin lands at the map's center, where
 * the camera points, so the hiker knows where it goes and dropping it never moves the map.
 *
 * An open photo's preview is closed from here as well. Its pin does that too, but both the pin and
 * the preview are kept from screen readers while the sheet, a control or the map's edge cuts them
 * off; the map itself always stays.
 */
@Composable
private fun Modifier.mapCameraAccessibilityActions(
    cameraChrome: MapCameraChromeState,
    bareMapOutcome: BareMapTapOutcome?,
    onBareMapAction: () -> Unit,
    onDropPinAtMapCenter: (() -> Unit)?,
    photosOverlayState: StateFlow<MapTrailPhotosOverlay?>,
    onClosePhoto: () -> Unit
): Modifier {
    val zoomInLabel = stringResource(R.string.map_zoom_in_description)
    val zoomOutLabel = stringResource(R.string.map_zoom_out_description)
    val resetNorthLabel = stringResource(R.string.map_reset_north_description)
    val bareMapLabel = bareMapOutcome?.let { stringResource(it.accessibilityLabelRes()) }
    val dropPinLabel = stringResource(R.string.map_drop_pin_action)
    val closePhotoLabel = stringResource(CoreMapR.string.trail_photo_pin_close_action)
    // Read in the semantics alone, so new pins or an opened photo recompose nothing here.
    val photos by photosOverlayState.collectAsStateWithLifecycle()
    return semantics {
        customActions = listOfNotNull(
            photos?.selectedPin?.let {
                CustomAccessibilityAction(closePhotoLabel) {
                    onClosePhoto()
                    true
                }
            },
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
            },
            // What a tap on bare map does, for TalkBack and Switch Access, which cannot tap the map.
            bareMapLabel?.let { label ->
                CustomAccessibilityAction(label) {
                    onBareMapAction()
                    true
                }
            },
            onDropPinAtMapCenter?.let { dropPin ->
                CustomAccessibilityAction(dropPinLabel) {
                    dropPin()
                    true
                }
            }
        )
    }
}

private fun BareMapTapOutcome.accessibilityLabelRes(): Int = when (this) {
    BareMapTapOutcome.LowerSheet -> R.string.map_sheet_collapse_action
    is BareMapTapOutcome.SetChromeHidden ->
        if (hidden) R.string.map_hide_controls_action else R.string.map_show_controls_action
}

@Composable
private fun BoxWithConstraintsScope.rememberViewportChromeMetrics(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    panelEdge: Dp?,
    homeTopInset: Dp,
    hikeInset: Dp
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
    val effectivePanelEdge = (panelEdge ?: calculatedPanelEdge).coerceAtMost(availableWidth)

    val topChromeInset = when {
        shellLayout.showsTopSearch(navHostState) -> homeTopInset
        navHostState.hikeDetailMapActions != null && navHostState.topHikeId != null -> hikeInset
        else -> 0.dp
    }
    // A place's sheet keeps the home screen's map inset although the search bar leaves: dropping
    // the inset would shift the map, and a pin dropped with a long press would leave the finger.
    val holdsHomeInset = shellLayout == ShellLayout.BOTTOM_SHEET && navHostState.isPlaceOnTop
    val viewportTop = safeTop + if (holdsHomeInset) homeTopInset else topChromeInset
    val sheetInsets = if (shellLayout == ShellLayout.SIDE_PANEL) {
        SheetCameraInsets(viewportBottom = safeBottom, focusBottom = 0.dp)
    } else {
        sheetCameraInsets(
            sheetDetent = navHostState.sheetDetent,
            isCenterPlacementActive = navHostState.isCenterPlacementActive,
            peekBottom = SheetPeekViewportInset + safeBottom,
            halfBottom = availableHeight * (1f - SHEET_HALF_SCREEN_TOP_FRACTION)
        )
    }
    val viewportPadding = if (shellLayout == ShellLayout.SIDE_PANEL) {
        PaddingValues(start = effectivePanelEdge, top = viewportTop, end = safeEnd, bottom = sheetInsets.viewportBottom)
    } else {
        PaddingValues(start = safeStart, top = viewportTop, end = safeEnd, bottom = sheetInsets.viewportBottom)
    }
    val expandedTop = if (topChromeInset > 0.dp) safeTop + topChromeInset + SheetBelowSearchGap else SheetTopSafeMargin
    return ViewportChromeMetrics(
        sidePanelEdge = effectivePanelEdge,
        viewportPadding = viewportPadding,
        cameraFocusPadding = PaddingValues(bottom = sheetInsets.focusBottom),
        topChromeInset = topChromeInset,
        sheetExpandedTop = expandedTop,
        homeSheetExpandedTop = safeTop + homeTopInset + SheetBelowSearchGap
    )
}

/**
 * How much of the map's bottom edge the compact sheet hides, split into what the viewport always
 * leaves out ([viewportBottom]) and what camera moves framing something also keep clear
 * ([focusBottom]).
 */
@Immutable
internal data class SheetCameraInsets(val viewportBottom: Dp, val focusBottom: Dp)

/**
 * The viewport always leaves out the peeking sheet, so dragging the sheet never shifts a map the
 * hiker is browsing. Above its peek the sheet is framed around instead: centering on the hiker,
 * fitting a hike, or framing a place keeps the half-height sheet clear, so what was asked for lands
 * in the part of the map still showing. The fully expanded sheet counts as half height, the map
 * the hiker will see when they lower it.
 *
 * Placing a place pins its marker to the center of the viewport itself, so while that screen holds
 * the sheet up the viewport stops at the half sheet and moves need no extra room.
 */
internal fun sheetCameraInsets(
    sheetDetent: SheetDetent,
    isCenterPlacementActive: Boolean,
    peekBottom: Dp,
    halfBottom: Dp
): SheetCameraInsets {
    val raisedBottom = halfBottom.coerceAtLeast(peekBottom)
    return when {
        sheetDetent == SheetDetent.PEEK -> SheetCameraInsets(viewportBottom = peekBottom, focusBottom = 0.dp)
        isCenterPlacementActive -> SheetCameraInsets(viewportBottom = raisedBottom, focusBottom = 0.dp)
        else -> SheetCameraInsets(viewportBottom = peekBottom, focusBottom = raisedBottom - peekBottom)
    }
}

/**
 * The camera actions with taps on bare map wired up, whether the chrome is hidden right now, and
 * what [onBareMapTap] would do next ([outcome], `null` where bare-map mode is not offered), so
 * accessibility services can offer the same step as an action.
 */
@Immutable
private data class BareMapTaps(
    val cameraActions: ShellMapCameraActions,
    val isChromeHidden: Boolean,
    val outcome: BareMapTapOutcome?,
    val onBareMapTap: () -> Unit
)

/**
 * Lets a tap on bare map clear the way to it on the compact home screen; see [bareMapTapOutcome].
 * The hidden chrome returns on its own as soon as it could not be hidden (a route opens, search
 * starts, the window widens), and Back brings it back before doing anything else.
 */
@Composable
private fun rememberBareMapTaps(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    cameraActions: ShellMapCameraActions
): BareMapTaps {
    val canHideChrome = shellLayout == ShellLayout.BOTTOM_SHEET &&
        navHostState.isHomeOnTop &&
        !navHostState.fillsEntireWindow &&
        !navHostState.isSearchActive
    var isChromeHidden by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(canHideChrome) { if (!canHideChrome) isChromeHidden = false }
    BackHandler(enabled = isChromeHidden && canHideChrome) { isChromeHidden = false }
    val currentCanHideChrome by rememberUpdatedState(canHideChrome)
    val currentNavHostState by rememberUpdatedState(navHostState)
    val onBareMapTap: () -> Unit = remember {
        {
            if (currentCanHideChrome) {
                when (val outcome = bareMapTapOutcome(currentNavHostState.sheetDetent, isChromeHidden)) {
                    BareMapTapOutcome.LowerSheet -> currentNavHostState.onDetentChange(SheetDetent.PEEK)
                    is BareMapTapOutcome.SetChromeHidden -> isChromeHidden = outcome.hidden
                }
            }
        }
    }
    val tapAwareActions = remember(cameraActions) {
        cameraActions.copy(
            onMapTap = { coordinate ->
                val usedTap = cameraActions.onMapTap(coordinate)
                if (!usedTap) onBareMapTap()
                usedTap
            }
        )
    }
    return BareMapTaps(
        cameraActions = tapAwareActions,
        isChromeHidden = isChromeHidden && canHideChrome,
        outcome = if (canHideChrome) bareMapTapOutcome(navHostState.sheetDetent, isChromeHidden) else null,
        onBareMapTap = onBareMapTap
    )
}

/** What a tap on bare map does on the compact home screen. */
internal sealed interface BareMapTapOutcome {
    /** The sheet is raised over the map; lower it to its peek first. */
    data object LowerSheet : BareMapTapOutcome

    /** Show or hide the sheet and the floating chrome. */
    data class SetChromeHidden(val hidden: Boolean) : BareMapTapOutcome
}

/**
 * A raised sheet gives the map back before anything hides, so a tap at half height lowers the
 * sheet and only a tap with the sheet down hides the chrome. A tap while hidden always shows it.
 */
internal fun bareMapTapOutcome(sheetDetent: SheetDetent, isChromeHidden: Boolean): BareMapTapOutcome = when {
    isChromeHidden -> BareMapTapOutcome.SetChromeHidden(hidden = false)
    sheetDetent != SheetDetent.PEEK -> BareMapTapOutcome.LowerSheet
    else -> BareMapTapOutcome.SetChromeHidden(hidden = true)
}

/**
 * What holds the shared back stack over or beside the map: the sheet, the side panel, or the whole
 * window. [sheetExpandedTop] goes from here both to the sheet and to the status bar's icons, which
 * have to know whether the raised sheet or the map lies behind them.
 */
@Composable
private fun AdaptiveChromeHost(
    shellLayout: ShellLayout,
    mapStyleId: String,
    navHostState: ShellNavigationHostState,
    isSheetHidden: Boolean,
    sheetExpandedTop: Dp,
    homeSheetExpandedTop: Dp,
    onSheetTopOffsetChange: (() -> Float) -> Unit,
    onPanelEdgeChanged: (Dp) -> Unit
) {
    SyncMapStatusBarAppearance(mapStyleId, shellLayout, navHostState, sheetExpandedTop)
    val sheetContent = navHostState.navigationContent
    when {
        navHostState.fillsEntireWindow && navHostState.isSettingsOnTop -> SettingsWindow(
            leadsToMap = navHostState.settingsLeadsToMap,
            onBack = navHostState.onBack,
            content = { sheetContent(NoHomeShortfall) }
        )
        navHostState.fillsEntireWindow -> Box(modifier = Modifier.fillMaxSize()) { sheetContent(NoHomeShortfall) }
        shellLayout == ShellLayout.SIDE_PANEL -> {
            SettingsMapScrim(isVisible = navHostState.dimsMap, mapStyleId = mapStyleId)
            MapSidePanel(
                fillsHeight = navHostState.dimsMap,
                onPanelEdgeChanged = onPanelEdgeChanged,
                content = { sheetContent(NoHomeShortfall) }
            )
        }
        else -> MapBottomSheet(
            detent = navHostState.sheetDetent,
            onDetentChange = navHostState.onDetentChange,
            onSheetTopOffsetChange = onSheetTopOffsetChange,
            expandedTop = sheetExpandedTop,
            isHidden = isSheetHidden,
            content = { sheetTopPx -> sheetContent(rememberHomeSheetShortfall(homeSheetExpandedTop, sheetTopPx)) }
        )
    }
}
