package app.openhikes.shell

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.CommunityMapInteractionHandler
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapPlaceMarker
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.MapWalkCoverageOverlay
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.EndWalkForRecordingPromptState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val EmptyLiveOverlayFlow: StateFlow<MapRouteOverlay?> = MutableStateFlow(null)
private val EmptyWalkCoverageFlow: StateFlow<MapWalkCoverageOverlay?> = MutableStateFlow(null)
private val EmptyRouteEditOverlayFlow: StateFlow<MapRouteEditOverlay?> = MutableStateFlow(null)
private val EmptyTrailDraftOverlayFlow: StateFlow<MapTrailDraftOverlay?> = MutableStateFlow(null)
private val EmptyTrailPlacesOverlayFlow: StateFlow<MapTrailPlacesOverlay?> = MutableStateFlow(null)
private val EmptyTrailPhotosOverlayFlow: StateFlow<MapTrailPhotosOverlay?> = MutableStateFlow(null)
private val EmptyCommunityOverlayFlow: StateFlow<MapCommunityOverlay?> = MutableStateFlow(null)
private val EmptyHikerPositionFlow: StateFlow<HikerPosition?> = MutableStateFlow(null)
private val EmptyHikerTrackingModeFlow: StateFlow<HikerTrackingMode> = MutableStateFlow(HikerTrackingMode.FREE)
private val EmptyPlaceMarkerFlow: StateFlow<MapPlaceMarker?> = MutableStateFlow(null)
private val EmptyWalkTimeLeftFlow: StateFlow<MapWalkTimeLeft?> = MutableStateFlow(null)

@Immutable
internal data class ShellFloatingChromeBundle(
    val walkChrome: MapWalkChromeState,
    val searchAreaPill: MapSearchAreaPillState?,
    val communityChrome: MapCommunityChromeState,
    val weatherChrome: MapWeatherChromeState,
    val basemapChrome: MapBasemapChromeState,
    val activityChrome: MapActivityChromeState,
    val tipChrome: MapTipChromeState,
    val myLocationChrome: MapMyLocationChromeState,
    val cameraChrome: MapCameraChromeState
)

/**
 * The top search bar's inputs. [currentQuery] must read the shell's query synchronously, without
 * the frame of lag a collected `State` has; see [MapTopSearchBar].
 */
@Immutable
internal data class ShellTopSearch(
    val currentQuery: () -> String,
    val content: ShellTopSearchContent = ShellTopSearchContent()
)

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
    val hikerTrackingModeState: StateFlow<HikerTrackingMode> = EmptyHikerTrackingModeFlow,
    val placeMarkerState: StateFlow<MapPlaceMarker?> = EmptyPlaceMarkerFlow,
    val walkTimeLeftState: StateFlow<MapWalkTimeLeft?> = EmptyWalkTimeLeftFlow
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
    val endWalkForRecordingPrompt: EndWalkForRecordingPromptState = EndWalkForRecordingPromptState(),
    val offTrailQuestion: OffTrailQuestion? = null,
    val onRecordTapped: () -> Unit = {},
    val onRequestEndWalkForRecording: () -> Unit = {},
    val onConfirmEndWalkForRecording: (AskedWalkKey) -> Unit = {},
    val onCancelEndWalkForRecording: () -> Unit = {},
    val onKeepFollowingOffTrail: (AskedWalkKey) -> Unit = {},
    val onRecordInsteadFromOffTrail: (AskedWalkKey) -> Unit = {}
)

/**
 * Callbacks and reactive search state shared by the root `MapHomeRoute` inside the sheet and the
 * shell's top search bar.
 *
 * [showsInlineSearch] tells the home content whether it hosts the search field itself (docked at
 * the top of the side panel on wide windows) or the shell shows it as a pill over the map.
 * [isSearchActiveState] is the shell's record of an open search session, which outlives either
 * field so the session can move between them when the window changes size. [currentSearchQuery]
 * reads the query as typed so far: [searchQueryState] can lag a frame behind the field.
 *
 * [chips] are the home shortcut chips. On compact windows the shell floats them over the map under
 * the search pill; on wide windows the home content shows them under its docked search field.
 * Either way the home content lists community trails while [HomeChipsState.browsesCommunity].
 * [isSheetCoveringMapState] is whether the compact sheet is fully expanded over the map, stopping
 * just beneath the floating chips, so the home content takes over the tip that explains one.
 */
@Immutable
data class ShellHomeScope(
    val searchQueryState: State<String>,
    val isSearchActiveState: State<Boolean>,
    val isSheetCoveringMapState: State<Boolean>,
    val onSearchQueryChange: (String) -> Unit,
    val onClearSearch: () -> Unit,
    val onSearchFocusChanged: (Boolean) -> Unit,
    val showsInlineSearch: Boolean = true,
    val chips: HomeChipsState = HomeChipsState(),
    val onTopSearchExpandedChange: (Boolean) -> Unit = {},
    val onOpenSettings: () -> Unit,
    val onOpenTotals: () -> Unit = {},
    val onOpenHike: (HikeId) -> Unit,
    val onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
    val onOpenPlace: (MapPlaceSuggestion) -> Unit = {},
    val onOpenCommunityPreview: (String) -> Unit = {},
    val onOpenRecording: () -> Unit = {},
    val onHikeDeleted: (HikeId) -> Unit,
    val currentSearchQuery: () -> String = { searchQueryState.value }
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
    openTrailMakerRequestCount: Int = 0,
    openSharedHikeRequest: Pair<Int, SharedHikeLinkId>? = null,
    openWarningRequest: OpenWarningRequest? = null,
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit = {},
    windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass,
    shellViewModel: MapShellViewModel = hiltViewModel(),
    homeContent: (@Composable (ShellHomeScope) -> Unit)? = null
) {
    val state = collectShellAppState(shellViewModel)
    val tipChrome = shellViewModel.createTipChrome()
    // One search ViewModel serves both the top search bar and the docked side-panel search, so a
    // query typed in one layout is not searched twice or lost when the window is resized.
    val searchViewModel: HomeSearchViewModel? = if (homeContent == null) hiltViewModel() else null

    ActivityHapticsEffect(shellViewModel.confirmedActivityHaptics)
    PhotoCaptureHost(state.pendingPhotoRequest, state.photoAlert, shellViewModel.createPhotoCaptureCallbacks())
    MyLocationPermissionHost(
        permissionRequestToken = state.myLocationPermissionRequest,
        showDeniedNotice = state.showMyLocationDeniedNotice,
        callbacks = shellViewModel.createMyLocationPermissionCallbacks()
    )
    TemporaryLibraryNoticeHost(shellViewModel.temporaryLibraryChrome)

    OpenHikesShellContent(
        trailMapRenderer = trailMapRenderer,
        entryProviderInstallers = entryProviderInstallers,
        launchConfig = launchConfig,
        windowSizeClass = windowSizeClass,
        chromeUiState = state.chromeUiState,
        searchQueryState = state.searchQueryState,
        topSearch = rememberShellTopSearch(shellViewModel, searchViewModel),
        initialCameraState = state.initialCameraState,
        pendingCameraCommandState = shellViewModel.pendingCameraCommand,
        routeHighlightState = shellViewModel.routeHighlight,
        isRecordingActive = state.isRecordingActive,
        mapOverlays = shellViewModel.mapOverlays,
        placesRuntime = shellViewModel.createPlacesRuntime(state.searchAreaPill, state.activeRecordingHikeId),
        communityChrome = rememberCommunityChrome(shellViewModel, state.communitySearchPill),
        weatherChrome = shellViewModel.createWeatherChrome(state.chromeUiState.temperatureUnit),
        basemapChrome = shellViewModel.createBasemapChrome(),
        activityChrome = shellViewModel.createActivityChrome(state.walkSession),
        tipChrome = tipChrome,
        myLocationChrome = shellViewModel.createMyLocationChrome(),
        activityCapsuleDialogs = state.activityCapsuleDialogs,
        activityCapsuleDialogCallbacks = shellViewModel.createActivityCapsuleDialogCallbacks(),
        walkSession = state.walkSession,
        walkDialogs = shellViewModel.createWalkDialogs(
            endWalkForRecordingPrompt = state.endWalkForRecordingPrompt,
            offTrailQuestion = state.offTrailQuestion
        ),
        onDismissWalkStartNotice = shellViewModel::onDismissWalkStartNotice,
        externalRequests = ShellExternalNavRequests(
            openRecordingRequestCount,
            openWalkHikeRequest,
            openWalkConflictRequestCount,
            openTrailMakerRequestCount,
            openSharedHikeRequest,
            openWarningRequest
        ).withShellRequests(state, shellViewModel),
        onRequestAutoStartRecording = onRequestAutoStartRecording,
        onSyncBackStack = shellViewModel::syncBackStack,
        mapFocusGate = shellViewModel.mapFocusGate,
        onSearchQueryChange = shellViewModel::onSearchQueryChange,
        onClearSearch = shellViewModel::onClearSearch,
        cameraChrome = shellViewModel.createCameraChrome(),
        cameraActions = shellViewModel.createCameraActions(),
        attributionActions = rememberAttributionActions(shellViewModel),
        modifier = modifier,
        homeContent = homeContent ?: rememberDefaultHomeContent(tipChrome, checkNotNull(searchViewModel))
    )
}

/**
 * Kept until the pill changes, as [rememberAttributionActions] is kept for good: these two hold
 * lambdas of their own, which made on each pass would run the chrome that gets them again. The
 * other chrome holds only references to the ViewModel's functions, which are equal on each pass.
 */
@Composable
private fun rememberCommunityChrome(
    shellViewModel: MapShellViewModel,
    pill: MapCommunitySearchPillState?
): MapCommunityChromeState = remember(shellViewModel, pill) { shellViewModel.createCommunityChrome(pill) }

@Composable
private fun rememberAttributionActions(shellViewModel: MapShellViewModel): ShellAttributionActions {
    val uriHandler = LocalUriHandler.current
    return remember(shellViewModel, uriHandler) { shellViewModel.createAttributionActions(uriHandler::openUri) }
}

/**
 * Top search inputs for the production shell: the query is read straight from the ViewModel, and
 * results come from the shared search ViewModel (none when a caller supplies its own home content).
 */
@Composable
private fun rememberShellTopSearch(
    shellViewModel: MapShellViewModel,
    searchViewModel: HomeSearchViewModel?
): ShellTopSearch {
    val content = searchViewModel?.let { rememberHomeTopSearchContent(it) } ?: ShellTopSearchContent()
    return remember(shellViewModel, content) {
        ShellTopSearch(currentQuery = { shellViewModel.searchQuery.value }, content = content)
    }
}

private data class CollectedShellAppState(
    val chromeUiState: MapChromeUiState,
    val searchQueryState: State<String>,
    val initialCameraState: MapCameraState?,
    val isRecordingActive: Boolean,
    val walkSession: TrailWalkSessionState,
    val activeRecordingHikeId: HikeId?,
    val searchAreaPill: MapSearchAreaPillState?,
    val communitySearchPill: MapCommunitySearchPillState?,
    val communityMapNavigationEvent: CommunityMapNavigationEvent?,
    val activityEndingEvent: ActivityEndingEvent?,
    val activityCapsuleDialogs: ShellActivityCapsuleDialogsState,
    val endWalkForRecordingPrompt: EndWalkForRecordingPromptState,
    val offTrailQuestion: OffTrailQuestion?,
    val proceedToRecordingRequest: ProceedToRecordingRequest?,
    val addPlaceRequest: Long?,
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
    initialCameraState = shellViewModel.initialCameraState.collectAsStateWithLifecycle().value,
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
        walkPermissionIssue = shellViewModel.capsuleWalkPermissionIssue.collectAsStateWithLifecycle().value,
        recordingNameDraft = recordingNameDraft(shellViewModel)
    ),
    endWalkForRecordingPrompt = shellViewModel.endWalkForRecordingPrompt.collectAsStateWithLifecycle().value,
    offTrailQuestion = shellViewModel.offTrailQuestion.collectAsStateWithLifecycle().value,
    proceedToRecordingRequest = shellViewModel.proceedToRecordingRequest.collectAsStateWithLifecycle().value,
    addPlaceRequest = shellViewModel.addPlaceRequest.collectAsStateWithLifecycle().value,
    pendingPhotoRequest = shellViewModel.pendingPhotoRequest.collectAsStateWithLifecycle().value,
    photoAlert = shellViewModel.photoAlert.collectAsStateWithLifecycle().value,
    openLibraryLineHikeRequest = shellViewModel.openHikeFromMapRequest.collectAsStateWithLifecycle().value,
    myLocationPermissionRequest = shellViewModel.myLocationPermissionRequest.collectAsStateWithLifecycle().value,
    showMyLocationDeniedNotice = shellViewModel.showMyLocationDeniedNotice.collectAsStateWithLifecycle().value
)

@Composable
private fun recordingNameDraft(shellViewModel: MapShellViewModel): () -> String {
    val prompt = shellViewModel.capsuleRecordingPrompt.collectAsCurrentValue()
    return remember(prompt) { { prompt().nameDraft } }
}

@Composable
internal fun OpenHikesShellContent(
    trailMapRenderer: TrailMapRenderer,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    launchConfig: LaunchConfig,
    windowSizeClass: WindowSizeClass,
    chromeUiState: MapChromeUiState,
    searchQueryState: State<String>,
    initialCameraState: MapCameraState?,
    pendingCameraCommandState: StateFlow<MapCameraCommand?>,
    routeHighlightState: StateFlow<MapRouteHighlight?>,
    onSyncBackStack: (List<Any>) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
    topSearch: ShellTopSearch = ShellTopSearch(currentQuery = { searchQueryState.value }),
    cameraChrome: MapCameraChromeState = MapCameraChromeState(),
    cameraActions: ShellMapCameraActions = ShellMapCameraActions(),
    attributionActions: ShellAttributionActions = ShellAttributionActions(),
    isRecordingActive: Boolean = false,
    mapOverlays: ShellMapOverlays = ShellMapOverlays(),
    placesRuntime: ShellPlacesRuntime = ShellPlacesRuntime(),
    communityChrome: MapCommunityChromeState = MapCommunityChromeState(),
    weatherChrome: MapWeatherChromeState = MapWeatherChromeState(),
    basemapChrome: MapBasemapChromeState = MapBasemapChromeState(),
    activityChrome: MapActivityChromeState = MapActivityChromeState(),
    tipChrome: MapTipChromeState = MapTipChromeState(),
    myLocationChrome: MapMyLocationChromeState = MapMyLocationChromeState(),
    activityCapsuleDialogs: ShellActivityCapsuleDialogsState = ShellActivityCapsuleDialogsState(),
    activityCapsuleDialogCallbacks: ShellActivityCapsuleDialogCallbacks = ShellActivityCapsuleDialogCallbacks(),
    walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    walkDialogs: ShellWalkDialogCallbacks = ShellWalkDialogCallbacks(),
    onDismissWalkStartNotice: () -> Unit = {},
    externalRequests: ShellExternalNavRequests = ShellExternalNavRequests(),
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit = {},
    mapFocusGate: MapFocusGate = remember { MapFocusGate() },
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
        onRecordTapped = walkDialogs.onRecordTapped,
        onRequestEndWalkForRecording = walkDialogs.onRequestEndWalkForRecording,
        onSyncBackStack = onSyncBackStack,
        mapFocusGate = mapFocusGate,
        currentSearchQuery = topSearch.currentQuery,
        onSearchQueryChange = onSearchQueryChange,
        onClearSearch = onClearSearch,
        onDismissAttributionDialog = attributionActions.onDismissAttributionDialog,
        homeChipHooks = shellHomeChipHooks(launchConfig, communityChrome, tipChrome),
        homeContent = homeContent
    )
    OpenHikesShellStage(
        trailMapRenderer = trailMapRenderer,
        shellLayout = shellLayout,
        navHostState = navHostState,
        chromeUiState = chromeUiState,
        initialCameraState = initialCameraState,
        pendingCameraCommandState = pendingCameraCommandState,
        routeHighlightState = routeHighlightState,
        mapOverlays = mapOverlays,
        isRecordingActive = isRecordingActive,
        chromeBundle = buildFloatingChromeBundle(
            walkSession = walkSession,
            onDismissWalkStartNotice = onDismissWalkStartNotice,
            navHostState = navHostState,
            onOpenMapModes = rememberOpenMapModes(navHostState),
            searchAreaPill = placesRuntime.searchAreaPill,
            communityChrome = communityChrome,
            weatherChrome = weatherChrome,
            basemapChrome = basemapChrome,
            activityChrome = activityChrome,
            tipChrome = tipChrome,
            myLocationChrome = myLocationChrome,
            cameraChrome = cameraChrome
        ),
        activityCapsuleDialogs = activityCapsuleDialogs,
        activityCapsuleDialogCallbacks = activityCapsuleDialogCallbacks,
        cameraActions = cameraActions,
        attributionActions = attributionActions,
        topSearch = topSearch,
        modifier = modifier
    )
    ShellWalkDialogs(walkSession, isRecordingActive, walkDialogs)
    HandleAddPlaceRequest(externalRequests, navHostState, tipChrome)
    HandleProceedToRecordingRequest(externalRequests, navHostState)
}

@Composable
private fun HandleProceedToRecordingRequest(
    requests: ShellExternalNavRequests,
    navHostState: ShellNavigationHostState
) {
    val latestRequests by rememberUpdatedState(requests)
    val latestNavHostState by rememberUpdatedState(navHostState)
    LaunchedEffect(requests.proceedToRecordingRequest) {
        val request = requests.proceedToRecordingRequest ?: return@LaunchedEffect
        latestRequests.onConsumeProceedToRecordingRequest(request.token)
        latestNavHostState.onProceedToRecording(request.seed)
    }
}

/**
 * Opens the placement screen when the sheet's *Add Place* chip posts a request, consuming it
 * first so a configuration change cannot open it twice.
 */
@Composable
private fun HandleAddPlaceRequest(
    requests: ShellExternalNavRequests,
    navHostState: ShellNavigationHostState,
    tipChrome: MapTipChromeState
) {
    val latestRequests by rememberUpdatedState(requests)
    val latestNavHostState by rememberUpdatedState(navHostState)
    val latestTipChrome by rememberUpdatedState(tipChrome)
    LaunchedEffect(requests.addPlaceRequest) {
        val token = requests.addPlaceRequest ?: return@LaunchedEffect
        latestRequests.onConsumeAddPlaceRequest(token)
        if (latestNavHostState.isRecordingOnTop) {
            latestTipChrome.onTipUsed(FirstRunTip.ADD_PLACE)
        }
        latestNavHostState.onAddPlace()
    }
}

/**
 * What the basemap notice opens Map Modes with. The floating button toggles it; the notice only opens
 * it, and leaves it open. Kept, since [navHostState] is new on each pass and would run the notice.
 */
@Composable
private fun rememberOpenMapModes(navHostState: ShellNavigationHostState): () -> Unit {
    val isOpen = navHostState.isMapModesOpen
    val onToggle = navHostState.onOpenMapModes
    return remember(isOpen, onToggle) { { if (!isOpen) onToggle() } }
}

@Suppress("LongParameterList")
private fun buildFloatingChromeBundle(
    walkSession: TrailWalkSessionState,
    onDismissWalkStartNotice: () -> Unit,
    navHostState: ShellNavigationHostState,
    onOpenMapModes: () -> Unit,
    searchAreaPill: MapSearchAreaPillState?,
    communityChrome: MapCommunityChromeState,
    weatherChrome: MapWeatherChromeState,
    basemapChrome: MapBasemapChromeState,
    activityChrome: MapActivityChromeState,
    tipChrome: MapTipChromeState,
    myLocationChrome: MapMyLocationChromeState,
    cameraChrome: MapCameraChromeState
): ShellFloatingChromeBundle = ShellFloatingChromeBundle(
    walkChrome = MapWalkChromeState(
        session = walkSession,
        onOpenWalkedHike = navHostState.onOpenHike,
        onDismissStartNotice = onDismissWalkStartNotice
    ),
    searchAreaPill = searchAreaPill,
    communityChrome = communityChrome,
    weatherChrome = weatherChrome.copy(onOpenWeather = navHostState.onOpenWeather),
    basemapChrome = basemapChrome.copy(
        onOpenOfflineMaps = navHostState.onOpenOfflineMaps,
        onOpenMapModes = onOpenMapModes
    ),
    activityChrome = activityChrome.copy(
        recordingOnTop = navHostState.isRecordingOnTop,
        hikeOnTop = navHostState.topHikeId,
        onOpenActivity = navHostState.onOpenActivity
    ),
    tipChrome = tipChrome,
    myLocationChrome = myLocationChrome,
    cameraChrome = cameraChrome
)

/** The requests the activity asked for, with the ones the shell itself raises added. */
private fun ShellExternalNavRequests.withShellRequests(
    state: CollectedShellAppState,
    shellViewModel: MapShellViewModel
): ShellExternalNavRequests = copy(
    openLibraryLineHikeRequest = state.openLibraryLineHikeRequest,
    communityMapNavigationEvent = state.communityMapNavigationEvent,
    activityEndingEvent = state.activityEndingEvent,
    addPlaceRequest = state.addPlaceRequest,
    proceedToRecordingRequest = state.proceedToRecordingRequest,
    onConsumeAddPlaceRequest = shellViewModel::onConsumeAddPlaceRequest,
    onConsumeProceedToRecordingRequest = shellViewModel::onConsumeProceedToRecordingRequest,
    onConsumeLibraryLineHikeRequest = shellViewModel::onConsumeOpenHikeFromMapRequest,
    onConsumeCommunityMapNavigationEvent = shellViewModel::onConsumeCommunityMapNavigationEvent,
    onConsumeActivityEndingEvent = shellViewModel::onConsumeActivityEndingEvent
)

@Composable
private fun rememberDefaultHomeContent(
    tipChrome: MapTipChromeState,
    searchViewModel: HomeSearchViewModel
): @Composable (ShellHomeScope) -> Unit = remember(tipChrome, searchViewModel) {
    defaultHomeContent(tipChrome, searchViewModel)
}

private fun defaultHomeContent(
    tipChrome: MapTipChromeState,
    searchViewModel: HomeSearchViewModel
): @Composable (ShellHomeScope) -> Unit = { scope ->
    HomeSheetHost(
        scope = scope,
        searchViewModel = searchViewModel,
        tipsStateFlow = tipChrome.tipsStateFlow,
        onDismissTip = tipChrome.onDismissTip
    )
}

@Composable
private fun ShellWalkDialogs(
    walkSession: TrailWalkSessionState,
    isRecordingActive: Boolean,
    walkDialogs: ShellWalkDialogCallbacks
) {
    val activeWalk = walkSession.activeWalkKey
    if (isRecordingActive || activeWalk == null) return
    val endPrompt = walkDialogs.endWalkForRecordingPrompt
    if (endPrompt.isStillAskedFor(activeWalk)) {
        when {
            endPrompt.isAsking -> EndWalkForRecordingDialog(
                trailTitle = endPrompt.trailTitle,
                onConfirm = { walkDialogs.onConfirmEndWalkForRecording(activeWalk) },
                onDismiss = walkDialogs.onCancelEndWalkForRecording
            )
            endPrompt.isRefused -> EndWalkForRecordingRefusedDialog(
                onRetry = { walkDialogs.onConfirmEndWalkForRecording(activeWalk) },
                onKeepFollowing = walkDialogs.onCancelEndWalkForRecording
            )
        }
    }
    walkDialogs.offTrailQuestion
        ?.takeIf { it.walkKey == activeWalk }
        ?.let { question ->
            OffTrailQuestionDialog(
                question = question,
                onKeepFollowing = { walkDialogs.onKeepFollowingOffTrail(question.walkKey) },
                onRecordInstead = { walkDialogs.onRecordInsteadFromOffTrail(question.walkKey) }
            )
        }
}
