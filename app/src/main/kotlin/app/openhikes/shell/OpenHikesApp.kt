package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import app.openhikes.R
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapInteractionEvents
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailMapHost
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.WalkTimeLeftMark
import app.openhikes.core.ui.components.JunctionWarningsAction
import app.openhikes.core.ui.components.LocalSheetContextActions
import app.openhikes.core.ui.components.SheetContextActions
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val SheetPeekViewportInset = 112.dp
private val EmptyLiveOverlayFlow: StateFlow<MapRouteOverlay?> = MutableStateFlow(null)
private val EmptyWalkCoverageFlow: StateFlow<MapWalkCoverageOverlay?> = MutableStateFlow(null)
private val EmptyRouteEditOverlayFlow: StateFlow<MapRouteEditOverlay?> = MutableStateFlow(null)
private val EmptyTrailDraftOverlayFlow: StateFlow<MapTrailDraftOverlay?> = MutableStateFlow(null)
private val EmptyTrailPlacesOverlayFlow: StateFlow<MapTrailPlacesOverlay?> = MutableStateFlow(null)
private val EmptyTrailPhotosOverlayFlow: StateFlow<MapTrailPhotosOverlay?> = MutableStateFlow(null)
private val EmptyCommunityOverlayFlow: StateFlow<MapCommunityOverlay?> = MutableStateFlow(null)
private val EmptyHikerPositionFlow: StateFlow<HikerPosition?> = MutableStateFlow(null)
private val EmptyHikerTrackingModeFlow: StateFlow<HikerTrackingMode> = MutableStateFlow(HikerTrackingMode.FREE)

@Immutable
private data class ShellFloatingChromeBundle(
    val walkChrome: MapWalkChromeState,
    val searchAreaPill: MapSearchAreaPillState?,
    val photosChrome: MapPhotosChromeState,
    val communityChrome: MapCommunityChromeState,
    val weatherChrome: MapWeatherChromeState,
    val activityChrome: MapActivityChromeState,
    val tipChrome: MapTipChromeState,
    val myLocationChrome: MapMyLocationChromeState,
    val cameraChrome: MapCameraChromeState
)

@Immutable
private data class ViewportChromeMetrics(val sidePanelEdge: Dp, val viewportPadding: PaddingValues)

@Immutable
internal data class ShellMapOverlays(
    val liveRecordingOverlayState: StateFlow<MapRouteOverlay?> = EmptyLiveOverlayFlow,
    val walkCoverageOverlayState: StateFlow<MapWalkCoverageOverlay?> = EmptyWalkCoverageFlow,
    val routeEditOverlayState: StateFlow<MapRouteEditOverlay?> = EmptyRouteEditOverlayFlow,
    val routeEditHandlerProvider: () -> RouteEditMapInteractionHandler? = { null },
    val trailDraftOverlayState: StateFlow<MapTrailDraftOverlay?> = EmptyTrailDraftOverlayFlow,
    val trailDraftHandlerProvider: () -> TrailDraftMapInteractionHandler? = { null },
    val trailPlacesOverlayState: StateFlow<MapTrailPlacesOverlay?> = EmptyTrailPlacesOverlayFlow,
    val trailPlacesHandlerProvider: () -> TrailPlacesMapInteractionHandler? = { null },
    val trailPhotosOverlayState: StateFlow<MapTrailPhotosOverlay?> = EmptyTrailPhotosOverlayFlow,
    val trailPhotosHandlerProvider: () -> TrailPhotosMapInteractionHandler? = { null },
    val communityOverlayState: StateFlow<MapCommunityOverlay?> = EmptyCommunityOverlayFlow,
    val communityHandlerProvider: () -> CommunityMapInteractionHandler? = { null },
    val hikerPositionState: StateFlow<HikerPosition?> = EmptyHikerPositionFlow,
    val hikerTrackingModeState: StateFlow<HikerTrackingMode> = EmptyHikerTrackingModeFlow
)

@Immutable
internal data class ShellPlacesRuntime(
    val searchAreaPill: MapSearchAreaPillState? = null,
    val activeRecordingHikeId: HikeId? = null,
    val defaultAddPlaceCoordinateProvider: (HikeId) -> GeoCoordinate = { MapCameraState.DEFAULT_CENTER },
    val latestRecordingCoordinateProvider: () -> GeoCoordinate? = { null }
)

@Immutable
internal data class ShellWalkDialogCallbacks(
    val showEndWalkForRecordingDialog: Boolean = false,
    val onRequestEndWalkForRecording: () -> Unit = {},
    val onConfirmEndWalkForRecording: (() -> Unit) -> Unit = {},
    val onCancelEndWalkForRecording: () -> Unit = {},
    val onKeepFollowingOffTrail: () -> Unit = {},
    val onRecordInsteadFromOffTrail: (() -> Unit) -> Unit = {}
)

/**
 * Callbacks and reactive search state provided to the root `MapHomeRoute` inside the shell.
 */
@Immutable
data class ShellHomeScope(
    val searchQueryState: State<String>,
    val onSearchQueryChange: (String) -> Unit,
    val onClearSearch: () -> Unit,
    val onSearchFocusChanged: (Boolean) -> Unit,
    val onRevealMapForSearch: () -> Unit = {},
    val onOpenSettings: () -> Unit,
    val onOpenTotals: () -> Unit = {},
    val onOpenHike: (HikeId) -> Unit,
    val onOpenCommunityPreview: (String) -> Unit = {},
    val onOpenRecording: () -> Unit = {},
    val onHikeDeleted: (HikeId) -> Unit
)

/**
 * Stateful adaptive map-first shell hosting the permanent map, floating controls,
 * and a single shared Navigation 3 back stack rendered inside either [MapBottomSheet]
 * or [MapSidePanel] based on [windowSizeClass].
 */
@Composable
fun OpenHikesApp(
    trailMapRenderer: TrailMapRenderer,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    launchConfig: LaunchConfig,
    modifier: Modifier = Modifier,
    openRecordingRequestCount: Int = 0,
    openWalkHikeRequest: Pair<Int, HikeId>? = null,
    openWalkConflictRequestCount: Int = 0,
    onRequestAutoStartRecording: () -> Unit = {},
    windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass,
    shellViewModel: MapShellViewModel = hiltViewModel(),
    homeContent: (@Composable (ShellHomeScope) -> Unit)? = null
) {
    val state = collectShellAppState(shellViewModel)
    val uriHandler = LocalUriHandler.current
    val tipChrome = shellViewModel.createTipChrome()
    val resolvedHomeContent = homeContent ?: defaultHomeContent(
        launchConfig = launchConfig,
        tipChrome = tipChrome,
        onStopCommunityBrowsing = shellViewModel::onStopCommunityBrowsing,
        onSelectCommunityTab = shellViewModel::onCommunityTabSelected
    )

    ShellSystemHosts(state = state, shellViewModel = shellViewModel)

    OpenHikesShellContent(
        trailMapRenderer = trailMapRenderer,
        entryProviderInstallers = entryProviderInstallers,
        launchConfig = launchConfig,
        windowSizeClass = windowSizeClass,
        chromeUiState = state.chromeUiState,
        searchQueryState = state.searchQueryState,
        initialCameraState = shellViewModel.initialCameraState,
        pendingCameraCommand = state.pendingCameraCommand,
        routeHighlightState = shellViewModel.routeHighlight,
        isRecordingActive = state.isRecordingActive,
        mapOverlays = shellViewModel.mapOverlays,
        placesRuntime = shellViewModel.createPlacesRuntime(state.searchAreaPill, state.activeRecordingHikeId),
        photosChrome = shellViewModel.createPhotosChrome(state.showPhotoButtons, state.isPhotoBusy),
        communityChrome = shellViewModel.createCommunityChrome(state.communitySearchPill),
        weatherChrome = shellViewModel.createWeatherChrome(),
        activityChrome = shellViewModel.createActivityChrome(state.walkSession),
        tipChrome = tipChrome,
        myLocationChrome = shellViewModel.createMyLocationChrome(),
        activityCapsuleDialogs = state.activityCapsuleDialogs,
        activityCapsuleDialogCallbacks = shellViewModel.createActivityCapsuleDialogCallbacks(),
        walkSession = state.walkSession,
        walkTimeLeftMarkFlow = shellViewModel.walkTimeLeftMark,
        walkDialogs = shellViewModel.createWalkDialogs(state.showEndWalkForRecording),
        onToggleJunctionWarnings = shellViewModel::onToggleJunctionWarnings,
        onDismissWalkStartNotice = shellViewModel::onDismissWalkStartNotice,
        externalRequests = createExternalNavRequests(
            openRecordingRequestCount,
            openWalkHikeRequest,
            openWalkConflictRequestCount,
            state,
            shellViewModel
        ),
        onRequestAutoStartRecording = onRequestAutoStartRecording,
        onSyncBackStack = shellViewModel::syncBackStack,
        onSearchQueryChange = shellViewModel::onSearchQueryChange,
        onClearSearch = shellViewModel::onClearSearch,
        cameraChrome = shellViewModel.createCameraChrome(),
        cameraActions = shellViewModel.createCameraActions(),
        attributionActions = shellViewModel.createAttributionActions { url ->
            runCatching { uriHandler.openUri(url) }
        },
        modifier = modifier,
        homeContent = resolvedHomeContent
    )
}

/**
 * System-UI hosts that live outside the map stage: the camera and Photo Picker launchers, and the
 * location permission prompt for the My Location button.
 */
@Composable
private fun ShellSystemHosts(state: CollectedShellAppState, shellViewModel: MapShellViewModel) {
    PhotoCaptureHost(state.pendingPhotoRequest, state.photoAlert, shellViewModel.createPhotoCaptureCallbacks())
    MyLocationPermissionHost(
        permissionRequestToken = state.myLocationPermissionRequest,
        showDeniedNotice = state.showMyLocationDeniedNotice,
        callbacks = shellViewModel.createMyLocationPermissionCallbacks()
    )
}

private data class CollectedShellAppState(
    val chromeUiState: MapChromeUiState,
    val searchQueryState: State<String>,
    val pendingCameraCommand: MapCameraCommand?,
    val isRecordingActive: Boolean,
    val walkSession: TrailWalkSessionState,
    val activeRecordingHikeId: HikeId?,
    val searchAreaPill: MapSearchAreaPillState?,
    val communitySearchPill: app.openhikes.core.map.MapCommunitySearchPillState?,
    val communityMapNavigationEvent: CommunityMapNavigationEvent?,
    val activityEndingEvent: ActivityEndingEvent?,
    val activityCapsuleDialogs: ShellActivityCapsuleDialogsState,
    val showEndWalkForRecording: Boolean,
    val showPhotoButtons: Boolean,
    val isPhotoBusy: Boolean,
    val pendingPhotoRequest: app.openhikes.core.map.PhotoCaptureRequest?,
    val photoAlert: app.openhikes.core.map.PhotoCaptureAlert?,
    val openLibraryLineHikeRequest: Pair<Int, HikeId>?,
    val myLocationPermissionRequest: Long?,
    val showMyLocationDeniedNotice: Boolean
)

@Composable
private fun collectShellAppState(shellViewModel: MapShellViewModel): CollectedShellAppState = CollectedShellAppState(
    chromeUiState = shellViewModel.chromeUiState.collectAsStateWithLifecycle().value,
    searchQueryState = shellViewModel.searchQuery.collectAsStateWithLifecycle(),
    pendingCameraCommand = shellViewModel.pendingCameraCommand.collectAsStateWithLifecycle().value,
    isRecordingActive = shellViewModel.isRecordingActive.collectAsStateWithLifecycle().value,
    walkSession = shellViewModel.walkSession.collectAsStateWithLifecycle().value,
    activeRecordingHikeId = shellViewModel.activeRecordingHikeId.collectAsStateWithLifecycle().value,
    searchAreaPill = shellViewModel.searchAreaPillState.collectAsStateWithLifecycle().value,
    communitySearchPill = shellViewModel.communitySearchPill.collectAsStateWithLifecycle().value,
    communityMapNavigationEvent = shellViewModel.communityMapNavigationEvent.collectAsStateWithLifecycle().value,
    activityEndingEvent = shellViewModel.activityEndingEvent.collectAsStateWithLifecycle().value,
    activityCapsuleDialogs = ShellActivityCapsuleDialogsState(
        recordingPrompt = shellViewModel.capsuleRecordingPrompt.collectAsStateWithLifecycle().value,
        walkPrompt = shellViewModel.capsuleWalkPrompt.collectAsStateWithLifecycle().value,
        walkPermissionIssue = shellViewModel.capsuleWalkPermissionIssue.collectAsStateWithLifecycle().value
    ),
    showEndWalkForRecording = shellViewModel.showEndWalkForRecordingDialog.collectAsStateWithLifecycle().value,
    showPhotoButtons = shellViewModel.showPhotoButtons.collectAsStateWithLifecycle().value,
    isPhotoBusy = shellViewModel.isPhotoBusy.collectAsStateWithLifecycle().value,
    pendingPhotoRequest = shellViewModel.pendingPhotoRequest.collectAsStateWithLifecycle().value,
    photoAlert = shellViewModel.photoAlert.collectAsStateWithLifecycle().value,
    openLibraryLineHikeRequest = shellViewModel.openHikeFromMapRequest.collectAsStateWithLifecycle().value,
    myLocationPermissionRequest = shellViewModel.myLocationPermissionRequest.collectAsStateWithLifecycle().value,
    showMyLocationDeniedNotice = shellViewModel.showMyLocationDeniedNotice.collectAsStateWithLifecycle().value
)

@Composable
internal fun OpenHikesShellContent(
    trailMapRenderer: TrailMapRenderer,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    launchConfig: LaunchConfig,
    windowSizeClass: WindowSizeClass,
    chromeUiState: MapChromeUiState,
    searchQueryState: State<String>,
    initialCameraState: MapCameraState,
    pendingCameraCommand: MapCameraCommand?,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    onSyncBackStack: (List<Any>) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
    cameraChrome: MapCameraChromeState = MapCameraChromeState(),
    cameraActions: ShellMapCameraActions = ShellMapCameraActions(),
    attributionActions: ShellAttributionActions = ShellAttributionActions(),
    isRecordingActive: Boolean = false,
    mapOverlays: ShellMapOverlays = ShellMapOverlays(),
    placesRuntime: ShellPlacesRuntime = ShellPlacesRuntime(),
    photosChrome: MapPhotosChromeState = MapPhotosChromeState(),
    communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
    weatherChrome: MapWeatherChromeState = MapWeatherChromeState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState(),
    tipChrome: MapTipChromeState = MapTipChromeState(),
    myLocationChrome: MapMyLocationChromeState = MapMyLocationChromeState(),
    activityCapsuleDialogs: ShellActivityCapsuleDialogsState = ShellActivityCapsuleDialogsState(),
    activityCapsuleDialogCallbacks: ShellActivityCapsuleDialogCallbacks = ShellActivityCapsuleDialogCallbacks(),
    walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    walkTimeLeftMarkFlow: StateFlow<WalkTimeLeftMark?> = EmptyWalkTimeLeftFlow,
    walkDialogs: ShellWalkDialogCallbacks = ShellWalkDialogCallbacks(),
    onToggleJunctionWarnings: () -> Unit = {},
    onDismissWalkStartNotice: () -> Unit = {},
    externalRequests: ShellExternalNavRequests = ShellExternalNavRequests(),
    onRequestAutoStartRecording: () -> Unit = {},
    homeContent: @Composable (ShellHomeScope) -> Unit
) {
    val shellLayout = resolveShellLayout(windowSizeClass)
    val navHostState = rememberShellNavigationHost(
        launchConfig = launchConfig,
        shellLayout = shellLayout,
        entryProviderInstallers = entryProviderInstallers,
        showAttributionDialog = chromeUiState.showAttributionDialog,
        searchQueryState = searchQueryState,
        isRecordingActive = isRecordingActive,
        activeRecordingHikeId = placesRuntime.activeRecordingHikeId,
        isWalkActive = walkSession.isWalkActive,
        externalRequests = externalRequests,
        defaultAddPlaceCoordinateProvider = placesRuntime.defaultAddPlaceCoordinateProvider,
        latestRecordingCoordinateProvider = placesRuntime.latestRecordingCoordinateProvider,
        onRequestAutoStartRecording = onRequestAutoStartRecording,
        onRequestEndWalkForRecording = walkDialogs.onRequestEndWalkForRecording,
        onSyncBackStack = onSyncBackStack,
        onSearchQueryChange = onSearchQueryChange,
        onClearSearch = onClearSearch,
        onDismissAttributionDialog = attributionActions.onDismissAttributionDialog,
        homeContent = homeContent
    )
    OpenHikesShellStage(
        trailMapRenderer = trailMapRenderer,
        shellLayout = shellLayout,
        navHostState = navHostState,
        chromeUiState = chromeUiState,
        initialCameraState = initialCameraState,
        pendingCameraCommand = pendingCameraCommand,
        routeHighlightState = routeHighlightState,
        mapOverlays = mapOverlays,
        isRecordingActive = isRecordingActive,
        chromeBundle = buildFloatingChromeBundle(
            walkSession = walkSession,
            walkTimeLeftMarkFlow = walkTimeLeftMarkFlow,
            onToggleJunctionWarnings = onToggleJunctionWarnings,
            onDismissWalkStartNotice = onDismissWalkStartNotice,
            navHostState = navHostState,
            searchAreaPill = placesRuntime.searchAreaPill,
            photosChrome = photosChrome,
            communityChrome = communityChrome,
            weatherChrome = weatherChrome,
            activityChrome = activityChrome,
            tipChrome = tipChrome,
            myLocationChrome = myLocationChrome,
            cameraChrome = cameraChrome
        ),
        activityCapsuleDialogs = activityCapsuleDialogs,
        activityCapsuleDialogCallbacks = activityCapsuleDialogCallbacks,
        cameraActions = cameraActions,
        attributionActions = attributionActions,
        modifier = modifier
    )
    ShellWalkDialogs(walkSession, walkDialogs, navHostState.onProceedToRecording)
}

@Suppress("LongParameterList")
private fun buildFloatingChromeBundle(
    walkSession: TrailWalkSessionState,
    walkTimeLeftMarkFlow: StateFlow<WalkTimeLeftMark?>,
    onToggleJunctionWarnings: () -> Unit,
    onDismissWalkStartNotice: () -> Unit,
    navHostState: ShellNavigationHostState,
    searchAreaPill: MapSearchAreaPillState?,
    photosChrome: MapPhotosChromeState,
    communityChrome: MapCommunityChromeState,
    weatherChrome: MapWeatherChromeState,
    activityChrome: MapActivityChromeState,
    tipChrome: MapTipChromeState,
    myLocationChrome: MapMyLocationChromeState,
    cameraChrome: MapCameraChromeState
): ShellFloatingChromeBundle = ShellFloatingChromeBundle(
    walkChrome = MapWalkChromeState(
        session = walkSession,
        timeLeftMarkFlow = walkTimeLeftMarkFlow,
        onToggleJunctionWarnings = onToggleJunctionWarnings,
        onOpenWalkedHike = navHostState.onOpenHike,
        onDismissStartNotice = onDismissWalkStartNotice
    ),
    searchAreaPill = searchAreaPill,
    photosChrome = photosChrome,
    communityChrome = communityChrome,
    weatherChrome = weatherChrome.copy(onOpenWeather = navHostState.onOpenWeather),
    activityChrome = activityChrome.copy(
        recordingOnTop = navHostState.isRecordingOnTop,
        hikeOnTop = navHostState.topHikeId,
        onOpenActivity = navHostState.onOpenActivity
    ),
    tipChrome = tipChrome,
    myLocationChrome = myLocationChrome,
    cameraChrome = cameraChrome
)

private fun createExternalNavRequests(
    openRecordingRequestCount: Int,
    openWalkHikeRequest: Pair<Int, HikeId>?,
    openWalkConflictRequestCount: Int,
    state: CollectedShellAppState,
    shellViewModel: MapShellViewModel
): ShellExternalNavRequests = ShellExternalNavRequests(
    openRecordingRequestCount = openRecordingRequestCount,
    openWalkHikeRequest = openWalkHikeRequest,
    openWalkConflictRequestCount = openWalkConflictRequestCount,
    openLibraryLineHikeRequest = state.openLibraryLineHikeRequest,
    communityMapNavigationEvent = state.communityMapNavigationEvent,
    activityEndingEvent = state.activityEndingEvent,
    onConsumeLibraryLineHikeRequest = shellViewModel::onConsumeOpenHikeFromMapRequest,
    onConsumeCommunityMapNavigationEvent = shellViewModel::onConsumeCommunityMapNavigationEvent,
    onConsumeActivityEndingEvent = shellViewModel::onConsumeActivityEndingEvent
)

private fun defaultHomeContent(
    launchConfig: LaunchConfig,
    tipChrome: MapTipChromeState,
    onStopCommunityBrowsing: () -> Unit,
    onSelectCommunityTab: () -> Unit
): @Composable (ShellHomeScope) -> Unit = { scope ->
    HomeSheetHost(
        scope = scope,
        launchConfig = launchConfig,
        onStopCommunityBrowsing = onStopCommunityBrowsing,
        tipsStateFlow = tipChrome.tipsStateFlow,
        onSelectCommunityTab = onSelectCommunityTab,
        onDismissCommunityTabTip = { tipChrome.onDismissTip(FirstRunTip.COMMUNITY_TAB) }
    )
}

@Composable
private fun ShellWalkDialogs(
    walkSession: TrailWalkSessionState,
    walkDialogs: ShellWalkDialogCallbacks,
    onProceedToRecording: () -> Unit
) {
    if (walkDialogs.showEndWalkForRecordingDialog && walkSession.isWalkActive) {
        EndWalkForRecordingDialog(
            trailTitle = walkSession.walkedHikeTitle,
            onConfirm = { walkDialogs.onConfirmEndWalkForRecording(onProceedToRecording) },
            onDismiss = walkDialogs.onCancelEndWalkForRecording
        )
    }
    walkSession.offTrailQuestion?.let { question ->
        OffTrailQuestionDialog(
            question = question,
            onKeepFollowing = walkDialogs.onKeepFollowingOffTrail,
            onRecordInstead = { walkDialogs.onRecordInsteadFromOffTrail(onProceedToRecording) }
        )
    }
}

@Composable
private fun OpenHikesShellStage(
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
    modifier: Modifier = Modifier
) {
    var sheetTopOffsetProvider by remember { mutableStateOf<() -> Float>({ 0f }) }
    SyncMapStatusBarAppearance(chromeUiState.overlayState.mapStyleId, shellLayout, navHostState)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
            .testTag(OpenHikesTestTags.APP_ROOT)
    ) {
        var measuredPanelEdge by remember(maxWidth, shellLayout) { mutableStateOf<Dp?>(null) }
        val metrics = rememberViewportChromeMetrics(maxWidth, maxHeight, shellLayout, navHostState, measuredPanelEdge)

        ShellTrailMap(
            trailMapRenderer = trailMapRenderer,
            initialCameraState = initialCameraState,
            pendingCameraCommand = pendingCameraCommand,
            overlayState = chromeUiState.overlayState,
            viewportPadding = metrics.viewportPadding,
            interactions = MapInteractionEvents(
                onCameraChanged = cameraActions.onCameraChanged,
                onMapTap = cameraActions.onMapTap,
                onUserCameraGesture = cameraActions.onUserCameraGesture
            ),
            onCameraCommandHandled = cameraActions.onCameraCommandHandled,
            routeHighlightState = routeHighlightState,
            mapOverlays = mapOverlays,
            cameraChrome = chromeBundle.cameraChrome
        )
        if (!navHostState.fillsEntireWindow) {
            ShellFloatingControlsOverlay(
                shellLayout = shellLayout,
                navHostState = navHostState,
                sheetTopOffsetProvider = sheetTopOffsetProvider,
                sidePanelEdge = metrics.sidePanelEdge,
                chromeUiState = chromeUiState,
                isRecordingActive = isRecordingActive,
                chromeBundle = chromeBundle,
                attributionActions = attributionActions
            )
        }
        AdaptiveChromeHost(
            shellLayout = shellLayout,
            sheetContextActions = shellSheetContextActions(navHostState, chromeBundle),
            sheetDetent = navHostState.sheetDetent,
            fillsEntireWindow = navHostState.fillsEntireWindow,
            fillsWindowInSidePanel = navHostState.isPhotoViewerCoveringMap,
            onDetentChange = navHostState.onDetentChange,
            onSheetTopOffsetChange = { sheetTopOffsetProvider = it },
            onPanelEdgeChanged = { measuredPanelEdge = it },
            navigationContent = navHostState.navigationContent
        )
        ShellActivityCapsuleDialogs(
            state = activityCapsuleDialogs,
            callbacks = activityCapsuleDialogCallbacks
        )
    }
}

@Composable
private fun ShellFloatingControlsOverlay(
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    sheetTopOffsetProvider: () -> Float,
    sidePanelEdge: Dp,
    chromeUiState: MapChromeUiState,
    isRecordingActive: Boolean,
    chromeBundle: ShellFloatingChromeBundle,
    attributionActions: ShellAttributionActions
) {
    MapFloatingControls(
        shellLayout = shellLayout,
        sheetDetent = navHostState.sheetDetent,
        sheetTopOffsetProvider = sheetTopOffsetProvider,
        sidePanelEdge = sidePanelEdge,
        overlayState = chromeUiState.overlayState,
        showAttributionDialog = chromeUiState.showAttributionDialog,
        isMapModesOpen = navHostState.isMapModesOpen,
        isRecordingActive = isRecordingActive,
        showTrailMakerButton = navHostState.showTrailMakerButton,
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
        onOpenTrailMaker = {
            chromeBundle.tipChrome.onCreationPillUsed(FirstRunTip.MAKE_TRAIL)
            navHostState.onOpenTrailMaker()
        },
        onOpenMapModes = navHostState.onOpenMapModes,
        onOpenAttributionDialog = attributionActions.onOpenAttributionDialog,
        onDismissAttributionDialog = attributionActions.onDismissAttributionDialog,
        onOpenUrl = attributionActions.onOpenUrl
    )
}

/**
 * Map actions offered to the screen on top of the sheet: photo capture and Add Place where a
 * hike or recording is showing, and the junction warnings toggle on the trail being followed.
 */
private fun shellSheetContextActions(
    navHostState: ShellNavigationHostState,
    chromeBundle: ShellFloatingChromeBundle
): SheetContextActions {
    val walkChrome = chromeBundle.walkChrome
    val isFollowedTrailOnTop = navHostState.topHikeId != null &&
        navHostState.topHikeId == walkChrome.session.walkedHikeId
    return SheetContextActions(
        showPhotoActions = chromeBundle.photosChrome.showPhotoButtons,
        onTakePhoto = chromeBundle.photosChrome.onTakePhoto,
        onAddPhotosFromLibrary = chromeBundle.photosChrome.onAddFromLibrary,
        showAddPlace = navHostState.showAddPlaceButton,
        onAddPlace = {
            if (navHostState.isRecordingOnTop) {
                chromeBundle.tipChrome.onTipUsed(FirstRunTip.ADD_PLACE)
            }
            navHostState.onAddPlace()
        },
        junctionWarnings = if (walkChrome.session.isJunctionWarningsOffered && isFollowedTrailOnTop) {
            JunctionWarningsAction(
                isEnabled = walkChrome.session.isJunctionWarningsEnabled,
                onToggle = walkChrome.onToggleJunctionWarnings
            )
        } else {
            null
        }
    )
}

@Composable
private fun ShellTrailMap(
    trailMapRenderer: TrailMapRenderer,
    initialCameraState: MapCameraState,
    pendingCameraCommand: MapCameraCommand?,
    overlayState: MapOverlayState,
    viewportPadding: PaddingValues,
    interactions: MapInteractionEvents,
    onCameraCommandHandled: (Long) -> Unit,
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
        interactions = interactions,
        onCameraCommandHandled = onCameraCommandHandled,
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
private fun rememberViewportChromeMetrics(
    availableWidth: Dp,
    availableHeight: Dp,
    shellLayout: ShellLayout,
    navHostState: ShellNavigationHostState,
    measuredPanelEdge: Dp?
): ViewportChromeMetrics {
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val safeStart = safePadding.calculateStartPadding(layoutDirection)
    val safeTop = safePadding.calculateTopPadding()
    val safeEnd = safePadding.calculateEndPadding(layoutDirection)
    val safeBottom = safePadding.calculateBottomPadding()

    val panelAvailableWidth = (availableWidth - safeStart - safeEnd - SidePanelOuterPadding * 2).coerceAtLeast(0.dp)
    val calculatedPanelEdge = safeStart + SidePanelOuterPadding + calculateSidePanelWidth(panelAvailableWidth)
    val effectivePanelEdge = (measuredPanelEdge ?: calculatedPanelEdge).coerceAtMost(availableWidth)

    val viewportPadding = if (shellLayout == ShellLayout.SIDE_PANEL) {
        PaddingValues(start = effectivePanelEdge, top = safeTop, end = safeEnd, bottom = safeBottom)
    } else {
        val peekBottom = SheetPeekViewportInset + safeBottom
        val bottomInset = if (navHostState.isCenterPlacementActive && navHostState.sheetDetent != SheetDetent.PEEK) {
            (availableHeight * (1f - SHEET_HALF_SCREEN_TOP_FRACTION)).coerceAtLeast(peekBottom)
        } else {
            peekBottom
        }
        PaddingValues(start = safeStart, top = safeTop, end = safeEnd, bottom = bottomInset)
    }
    return ViewportChromeMetrics(sidePanelEdge = effectivePanelEdge, viewportPadding = viewportPadding)
}

@Composable
private fun AdaptiveChromeHost(
    shellLayout: ShellLayout,
    sheetContextActions: SheetContextActions,
    sheetDetent: SheetDetent,
    fillsEntireWindow: Boolean,
    fillsWindowInSidePanel: Boolean,
    onDetentChange: (SheetDetent) -> Unit,
    onSheetTopOffsetChange: (() -> Float) -> Unit,
    onPanelEdgeChanged: (Dp) -> Unit,
    navigationContent: @Composable () -> Unit
) {
    val sheetContent: @Composable () -> Unit = {
        CompositionLocalProvider(LocalSheetContextActions provides sheetContextActions) {
            navigationContent()
        }
    }
    when {
        fillsEntireWindow -> Box(modifier = Modifier.fillMaxSize()) { sheetContent() }
        shellLayout == ShellLayout.SIDE_PANEL -> MapSidePanel(
            fillsWindow = fillsWindowInSidePanel,
            onPanelEdgeChanged = onPanelEdgeChanged,
            content = sheetContent
        )
        else -> MapBottomSheet(
            detent = sheetDetent,
            onDetentChange = onDetentChange,
            onSheetTopOffsetChange = onSheetTopOffsetChange,
            content = sheetContent
        )
    }
}
