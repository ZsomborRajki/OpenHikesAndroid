package app.openhikes.shell

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreProvider
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.data.DriveLibraryChanges
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.HikeDetailMapActions
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import app.openhikes.core.ui.navigation.WalkShareRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.navigation.commitBack
import app.openhikes.core.ui.navigation.withRouteBackHandlers
import app.openhikes.feature.map.SearchedPlaceRoute

internal val NavKey?.hasBlackBackdrop: Boolean
    get() = this is HikePhotoViewerRoute || this is CommunityPhotoViewerRoute || this is WalkShareRoute

@Immutable
internal data class ShellNavigationHostState(
    val sheetDetent: SheetDetent,
    val isMapModesOpen: Boolean,
    val isRecordingOnTop: Boolean,
    val topHikeId: HikeId?,
    val hikeDetailMapActions: HikeDetailMapActions?,
    val isCenterPlacementActive: Boolean,
    val hasBlackBackdrop: Boolean,
    val fillsEntireWindow: Boolean,
    /** Whether Settings or a page of it is open; see [isSettingsPage]. */
    val isSettingsOnTop: Boolean,
    /** Whether Back leaves Settings, rather than going from one of its pages to another. */
    val settingsLeadsToMap: Boolean,
    val isHomeOnTop: Boolean,
    val isPlaceOnTop: Boolean,
    val showAddPlaceButton: Boolean,
    val isSearchActive: Boolean,
    val homeScope: ShellHomeScope,
    val onDetentChange: (SheetDetent) -> Unit,
    val onOpenHike: (HikeId) -> Unit,
    val onOpenRecording: () -> Unit,
    val onOpenActivity: (MapActivity) -> Unit,
    val onAddPlace: () -> Unit,
    val onProceedToRecording: () -> Unit,
    val onOpenMapModes: () -> Unit,
    val onOpenOfflineMaps: () -> Unit,
    val onDropPin: (MapPlaceSuggestion) -> Unit,
    val onBack: () -> Unit,
    /** The one `NavDisplay`, told the home screen's [FitHomeToItsSheet] shortfall where it is drawn. */
    val navigationContent: @Composable (homeShortfall: () -> Int) -> Unit
) {
    /**
     * Whether what is open hides the whole map: a route that fills the window, or the compact
     * layout's full-screen search. A sheet at any height and the side panel leave some of it in sight.
     */
    fun coversMap(shellLayout: ShellLayout): Boolean =
        fillsEntireWindow || (shellLayout == ShellLayout.BOTTOM_SHEET && isSearchActive)

    /** Whether Settings is open beside the map, which then steps back behind [SettingsMapScrim]. */
    val dimsMap: Boolean
        get() = isSettingsOnTop && !fillsEntireWindow
}

@Immutable
private data class ShellNavActions(
    val exitSearch: () -> Unit,
    val onSearchFocusChanged: (Boolean) -> Unit,
    val onTopSearchExpandedChange: (Boolean) -> Unit,
    val onDetentChange: (SheetDetent) -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenTotals: () -> Unit,
    val onOpenHike: (HikeId) -> Unit,
    val onOpenWalk: (HikeId, String) -> Unit,
    val onOpenPlace: (MapPlaceSuggestion) -> Unit,
    val onDropPin: (MapPlaceSuggestion) -> Unit,
    val onOpenCommunityPreview: (String) -> Unit,
    val onOpenRecording: () -> Unit,
    val onOpenActivity: (MapActivity) -> Unit,
    val onOpenTrailMaker: () -> Unit,
    val onAddPlace: () -> Unit,
    val onProceedToRecording: () -> Unit,
    val onOpenMapModes: () -> Unit,
    val onOpenWeather: () -> Unit,
    val onOpenForecast: (OpenedWeatherWarning) -> Unit,
    val onOpenOfflineMaps: () -> Unit,
    val onHikeDeleted: (HikeId) -> Unit,
    val onBack: () -> Unit
)

@Stable
internal class ShellNavControllers(
    val sheetDetentState: MutableState<SheetDetent>,
    val detentMemory: SheetDetentMemory,
    val isSearchActiveState: MutableState<Boolean>,
    val isCommunitySelectedState: MutableState<Boolean>,
    val backStack: NavBackStack<NavKey>,
    val navigator: OpenHikesNavigator
) {
    var sheetDetent: SheetDetent
        get() = sheetDetentState.value
        set(value) {
            sheetDetentState.value = value
        }

    var detentBeforeMapModes: SheetDetent?
        get() = detentMemory.beforeMapModesState.value
        set(value) {
            detentMemory.beforeMapModesState.value = value
        }

    var isSearchActive: Boolean
        get() = isSearchActiveState.value
        set(value) {
            isSearchActiveState.value = value
        }

    /**
     * Where the hike on top puts its actions. The composition that asks has just set this value itself,
     * so it must not watch it too: Compose would then run the whole shell a second time for each hike
     * opened or closed. The hike and the layout it depends on already run that composition.
     */
    val hikeDetailMapActions: HikeDetailMapActions?
        get() = Snapshot.withoutReadObservation { navigator.hikeDetailMapActions() }

    /** Whether the home sheet lists community trails instead of the hiker's own library. */
    var isCommunitySelected: Boolean
        get() = isCommunitySelectedState.value
        set(value) {
            isCommunitySelectedState.value = value
        }

    /** Moving to half height dismisses search focus. Moving to the peek ends the search. */
    fun changeDetent(next: SheetDetent, exitSearch: () -> Unit, clearFocus: () -> Unit) {
        sheetDetent = next
        if (next == SheetDetent.PEEK && isSearchActive) {
            exitSearch()
        } else if (next != SheetDetent.EXPANDED && isSearchActive) {
            dismissSearchFocus(clearFocus)
        }
    }
}

@Composable
internal fun rememberShellNavControllers(
    startsWithExpandedSheet: Boolean,
    layout: ShellLayout,
    weather: ShellWeatherState = ShellWeatherState()
): ShellNavControllers {
    val sheetDetentState = rememberSaveable {
        mutableStateOf(if (startsWithExpandedSheet) SheetDetent.HALF else SheetDetent.PEEK)
    }
    val detentMemory = rememberSheetDetentMemory()
    val isSearchActiveState = rememberSaveable { mutableStateOf(false) }
    val isCommunitySelectedState = rememberSaveable { mutableStateOf(false) }
    val backStack = rememberNavBackStack(MapHomeRoute)
    val returnDepthState = rememberSaveable { mutableIntStateOf(0) }
    val topHikeId = (backStack.lastOrNull() as? HikeDetailRoute)?.hikeId
    val mapActions by rememberUpdatedState(
        remember(layout, topHikeId) {
            if (layout == ShellLayout.BOTTOM_SHEET) HikeDetailMapActions(topHikeId) else null
        }
    )
    val currentWeather by rememberUpdatedState(weather)
    val navigator = remember(backStack, detentMemory) {
        OpenHikesNavigator(
            backStack = backStack,
            hikeDetailMapActions = { mapActions },
            weatherChip = { about, onOpenForecast -> ShellWeatherChip(currentWeather, about, onOpenForecast) },
            onCollapseSheet = { sheetDetentState.value = SheetDetent.PEEK },
            onRevealMap = {
                if (sheetDetentState.value == SheetDetent.EXPANDED) sheetDetentState.value = SheetDetent.HALF
            },
            openMapSheet = { sheetDetentState.value = SheetDetent.HALF },
            onShowForecast = { forecast ->
                detentMemory.onForecastOpened(forecast, from = sheetDetentState.value)
                sheetDetentState.value = SheetDetent.HALF
            },
            returnDepthState = returnDepthState
        )
    }
    return remember(
        sheetDetentState,
        detentMemory,
        isSearchActiveState,
        isCommunitySelectedState,
        backStack,
        navigator
    ) {
        ShellNavControllers(
            sheetDetentState = sheetDetentState,
            detentMemory = detentMemory,
            isSearchActiveState = isSearchActiveState,
            isCommunitySelectedState = isCommunitySelectedState,
            backStack = backStack,
            navigator = navigator
        )
    }
}

@Stable
internal data class ShellExternalNavRequests(
    val openRecordingRequest: OpenRecordingRequest? = null,
    val hikeRequests: OpenHikeRequests? = null,
    val openWalkConflictRequestCount: Int = 0,
    val openTrailMakerRequestCount: Int = 0,
    val openSharedHikeRequest: Pair<Int, SharedHikeLinkId>? = null,
    val openWarningRequest: OpenWarningRequest? = null,
    val openLibraryLineHikeRequest: Pair<Int, HikeId>? = null,
    val communityMapNavigationEvent: CommunityMapNavigationEvent? = null,
    val activityEndingEvent: ActivityEndingEvent? = null,
    val addPlaceRequest: Long? = null,
    val proceedToRecordingRequest: ProceedToRecordingRequest? = null,
    val driveChanges: DriveLibraryChanges? = null,
    val onConsumeAddPlaceRequest: (Long) -> Unit = {},
    val onConsumeProceedToRecordingRequest: (Long) -> Unit = {},
    val onConsumeLibraryLineHikeRequest: (Int) -> Unit = {},
    val onConsumeCommunityMapNavigationEvent: (Long) -> Unit = {},
    val onConsumeActivityEndingEvent: (Long) -> Unit = {}
)

@Composable
internal fun rememberShellNavigationHost(
    launchConfig: LaunchConfig,
    shellLayout: ShellLayout,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    showAttributionDialog: Boolean,
    searchQueryState: State<String>,
    isRecordingActive: Boolean,
    activeRecordingHikeId: HikeId?,
    isWalkActive: Boolean,
    externalRequests: ShellExternalNavRequests,
    defaultAddPlaceCoordinateProvider: (HikeId) -> GeoCoordinate,
    latestRecordingCoordinateProvider: () -> GeoCoordinate?,
    walkDialogs: ShellWalkDialogCallbacks,
    onSyncBackStack: (List<Any>) -> Unit,
    mapFocusGate: MapFocusGate,
    currentSearchQuery: () -> String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onDismissAttributionDialog: () -> Unit,
    homeChipHooks: ShellHomeChipHooks,
    weather: ShellWeatherState,
    homeContent: @Composable (ShellHomeScope) -> Unit
): ShellNavigationHostState {
    val controllers = rememberShellNavControllers(launchConfig.startsWithExpandedSheet, shellLayout, weather)
    DriveHikeScreens(controllers, externalRequests.driveChanges)
    val endWalkRequestCount = externalRequests.openWalkConflictRequestCount
    LaunchedEffect(endWalkRequestCount) {
        if (endWalkRequestCount > 0 && isWalkActive && !isRecordingActive) walkDialogs.onRequestEndWalkForRecording()
    }
    val actions = rememberShellNavActions(
        controllers = controllers,
        searchQueryState = searchQueryState,
        activeRecordingHikeId = activeRecordingHikeId,
        defaultAddPlaceCoordinateProvider = defaultAddPlaceCoordinateProvider,
        latestRecordingCoordinateProvider = latestRecordingCoordinateProvider,
        onRecordTapped = walkDialogs.onRecordTapped,
        onClearSearch = onClearSearch
    )
    OpenScreensOnRequest(externalRequests, actions.onOpenTrailMaker, actions.onOpenForecast)
    ReportMapFocusEffect(controllers, searchQueryState, currentSearchQuery, mapFocusGate)
    CoordinateShellNavigation(
        controllers = controllers,
        showAttributionDialog = showAttributionDialog,
        searchQueryState = searchQueryState,
        shellLayout = shellLayout,
        openRecordingRequest = externalRequests.openRecordingRequest,
        hikeRequests = externalRequests.hikeRequests,
        openSharedHikeRequest = externalRequests.openSharedHikeRequest,
        openLibraryLineHikeRequest = externalRequests.openLibraryLineHikeRequest,
        communityMapNavigationEvent = externalRequests.communityMapNavigationEvent,
        activityEndingEvent = externalRequests.activityEndingEvent,
        currentSearchQuery = currentSearchQuery,
        onConsumeLibraryLineHikeRequest = externalRequests.onConsumeLibraryLineHikeRequest,
        onConsumeCommunityMapNavigationEvent = externalRequests.onConsumeCommunityMapNavigationEvent,
        onConsumeActivityEndingEvent = externalRequests.onConsumeActivityEndingEvent,
        onSyncBackStack = onSyncBackStack,
        onDismissAttributionDialog = onDismissAttributionDialog,
        onExitSearch = actions.exitSearch,
        onClearSearch = onClearSearch
    )
    val homeScope = actions.toHomeScope(
        searchQueryState = searchQueryState,
        isSearchActiveState = controllers.isSearchActiveState,
        isSheetCoveringMapState = rememberSheetCoversMap(controllers, shellLayout),
        showsInlineSearch = shellLayout == ShellLayout.SIDE_PANEL,
        onSearchQueryChange = onSearchQueryChange,
        onClearSearch = onClearSearch
    ).copy(
        currentSearchQuery = currentSearchQuery,
        chips = rememberHomeChips(controllers, homeChipHooks, actions.exitSearch, actions.onOpenTrailMaker),
        weatherChip = rememberHomeWeatherChip(controllers.navigator, actions.onOpenWeather)
    )
    val navigationContent = rememberNavigationContent(
        controllers = controllers,
        shellLayout = shellLayout,
        entryProviderInstallers = entryProviderInstallers,
        homeScope = homeScope,
        onBrowseTrailsAround = homeChipHooks.onBrowseTrailsAround,
        homeContent = homeContent
    )
    return buildNavHostState(controllers, shellLayout, activeRecordingHikeId, actions, homeScope, navigationContent)
}

private fun ShellNavActions.toHomeScope(
    searchQueryState: State<String>,
    isSearchActiveState: State<Boolean>,
    isSheetCoveringMapState: State<Boolean>,
    showsInlineSearch: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit
): ShellHomeScope = ShellHomeScope(
    searchQueryState = searchQueryState,
    isSearchActiveState = isSearchActiveState,
    isSheetCoveringMapState = isSheetCoveringMapState,
    onSearchQueryChange = onSearchQueryChange,
    onClearSearch = onClearSearch,
    onSearchFocusChanged = onSearchFocusChanged,
    showsInlineSearch = showsInlineSearch,
    onTopSearchExpandedChange = onTopSearchExpandedChange,
    onOpenSettings = onOpenSettings,
    onOpenTotals = onOpenTotals,
    onOpenHike = onOpenHike,
    onOpenWalk = onOpenWalk,
    onOpenPlace = onOpenPlace,
    onOpenCommunityPreview = onOpenCommunityPreview,
    onOpenRecording = onOpenRecording,
    onHikeDeleted = onHikeDeleted
)

private fun buildNavHostState(
    controllers: ShellNavControllers,
    shellLayout: ShellLayout,
    activeRecordingHikeId: HikeId?,
    actions: ShellNavActions,
    homeScope: ShellHomeScope,
    navigationContent: @Composable (homeShortfall: () -> Int) -> Unit
): ShellNavigationHostState {
    val topRoute = controllers.backStack.lastOrNull()
    val showAddPlaceButton = topRoute is HikeDetailRoute ||
        (topRoute == RecordingRoute && activeRecordingHikeId != null)
    return ShellNavigationHostState(
        sheetDetent = controllers.sheetDetent,
        isMapModesOpen = topRoute == MapModesRoute,
        isRecordingOnTop = topRoute == RecordingRoute,
        topHikeId = (topRoute as? HikeDetailRoute)?.hikeId,
        hikeDetailMapActions = controllers.hikeDetailMapActions,
        isCenterPlacementActive = topRoute is AddHikePlaceRoute,
        hasBlackBackdrop = topRoute.hasBlackBackdrop,
        fillsEntireWindow = topRoute.fillsWindow(shellLayout),
        isSettingsOnTop = topRoute.isSettingsPage,
        settingsLeadsToMap = topRoute.isSettingsPage &&
            !controllers.backStack.getOrNull(controllers.backStack.lastIndex - 1).isSettingsPage,
        isHomeOnTop = controllers.backStack.size <= 1,
        isPlaceOnTop = topRoute is SearchedPlaceRoute,
        showAddPlaceButton = showAddPlaceButton,
        isSearchActive = controllers.isSearchActive,
        homeScope = homeScope,
        onDetentChange = actions.onDetentChange,
        onOpenHike = actions.onOpenHike,
        onOpenRecording = actions.onOpenRecording,
        onOpenActivity = actions.onOpenActivity,
        onAddPlace = actions.onAddPlace,
        onProceedToRecording = actions.onProceedToRecording,
        onOpenMapModes = actions.onOpenMapModes,
        onOpenOfflineMaps = actions.onOpenOfflineMaps,
        onDropPin = actions.onDropPin,
        onBack = actions.onBack,
        navigationContent = navigationContent
    )
}

/**
 * The shell's actions, each the same lambda for as long as the shell shows: the sheet, the home
 * screen, and the map chrome hold them, and would run again whenever one was new. What a caller
 * builds anew on each pass is therefore read when an action is used, never captured by it.
 */
@Composable
private fun rememberShellNavActions(
    controllers: ShellNavControllers,
    searchQueryState: State<String>,
    activeRecordingHikeId: HikeId?,
    defaultAddPlaceCoordinateProvider: (HikeId) -> GeoCoordinate,
    latestRecordingCoordinateProvider: () -> GeoCoordinate?,
    onRecordTapped: () -> Unit,
    onClearSearch: () -> Unit
): ShellNavActions {
    val focusManager = LocalFocusManager.current
    val clearFocus = { focusManager.clearFocus(force = true) }
    val currentActiveRecordingHikeId by rememberUpdatedState(activeRecordingHikeId)
    val currentDefaultAddPlaceCoordinate by rememberUpdatedState(defaultAddPlaceCoordinateProvider)
    val currentLatestRecordingCoordinate by rememberUpdatedState(latestRecordingCoordinateProvider)
    val currentOnRecordTapped by rememberUpdatedState(onRecordTapped)
    val exitSearch = {
        onClearSearch()
        controllers.isSearchActive = false
        clearFocus()
    }
    return ShellNavActions(
        exitSearch = exitSearch,
        onSearchFocusChanged = { focused -> controllers.updateSearchFocus(focused, searchQueryState.value) },
        onTopSearchExpandedChange = { expanded -> controllers.isSearchActive = expanded },
        onDetentChange = { next -> controllers.changeDetent(next, exitSearch, clearFocus) },
        onOpenSettings = { controllers.openSettings(exitSearch) },
        onOpenTotals = { controllers.openTotals(exitSearch, clearFocus) },
        onOpenHike = { hikeId -> controllers.openRouteFromSearch(HikeDetailRoute(hikeId), clearFocus) },
        onOpenWalk = { hikeId, walkId ->
            controllers.openRouteFromSearch(WalkSummaryRoute(hikeId, walkId), clearFocus)
        },
        onOpenPlace = { place -> controllers.openRouteFromSearch(place.toRoute(), clearFocus) },
        onDropPin = { pin -> controllers.dropPin(pin.toRoute(), clearFocus) },
        onOpenCommunityPreview = { id -> controllers.openRouteFromSearch(CommunityTrailPreviewRoute(id), clearFocus) },
        onOpenRecording = { currentOnRecordTapped() },
        onOpenActivity = { activity -> controllers.openActiveActivityRoute(activity.route(), exitSearch, clearFocus) },
        onOpenTrailMaker = { controllers.openTrailMaker(exitSearch, clearFocus) },
        onAddPlace = {
            clearFocus()
            controllers.openAddPlace(
                currentActiveRecordingHikeId,
                { currentDefaultAddPlaceCoordinate(it) },
                { currentLatestRecordingCoordinate() }
            )
        },
        onProceedToRecording = { controllers.proceedToRecordingRoute(exitSearch, clearFocus) },
        onOpenMapModes = { controllers.toggleMapModesRoute(exitSearch, clearFocus) },
        onBack = { controllers.navigator.pop() },
        onOpenWeather = { controllers.openWeatherDetail(exitSearch, clearFocus) },
        onOpenForecast = { warning -> controllers.openForecast(warning, exitSearch, clearFocus) },
        onOpenOfflineMaps = { controllers.openOfflineMaps(exitSearch, clearFocus) },
        onHikeDeleted = { hikeId -> controllers.navigator.removeRoutesForHike(hikeId) }
    )
}

private fun MapActivity.route(): OpenHikesRoute = when (this) {
    MapActivity.Recording -> RecordingRoute
    is MapActivity.Walk -> HikeDetailRoute(hikeId)
}

internal fun ShellNavControllers.updateSearchFocus(focused: Boolean, currentSearchQuery: String) {
    if (focused) {
        isSearchActive = true
        sheetDetent = SheetDetent.EXPANDED
    } else if (currentSearchQuery.isBlank()) {
        isSearchActive = false
    }
}

internal fun ShellNavControllers.dismissSearchFocus(clearFocus: () -> Unit) {
    isSearchActive = false
    clearFocus()
}

internal fun ShellNavControllers.openRouteFromSearch(route: OpenHikesRoute, clearFocus: () -> Unit) {
    // The text may stay for the return, but this ends the active session restored across rotations.
    dismissSearchFocus(clearFocus)
    navigateHalfSheetIfPeek(route)
}

internal fun ShellNavControllers.navigateHalfSheetIfPeek(route: OpenHikesRoute) {
    if (sheetDetent == SheetDetent.PEEK) sheetDetent = SheetDetent.HALF
    if (backStack.lastOrNull() != route) navigator.navigate(route)
}

internal fun ShellNavControllers.openActiveActivityRoute(
    route: OpenHikesRoute,
    exitSearch: () -> Unit,
    clearFocus: () -> Unit
) {
    clearFocus()
    returnToOrOpen(route, exitSearch)
}

@Composable
private fun KeepPlacementSheetHalfDetent(controllers: ShellNavControllers) {
    val topRoute = controllers.backStack.lastOrNull()
    LaunchedEffect(topRoute) {
        if (topRoute is AddHikePlaceRoute && controllers.sheetDetent != SheetDetent.HALF) {
            controllers.sheetDetent = SheetDetent.HALF
        }
    }
}

@Composable
private fun CoordinateShellNavigation(
    controllers: ShellNavControllers,
    showAttributionDialog: Boolean,
    searchQueryState: State<String>,
    shellLayout: ShellLayout,
    openRecordingRequest: OpenRecordingRequest?,
    hikeRequests: OpenHikeRequests?,
    openSharedHikeRequest: Pair<Int, SharedHikeLinkId>?,
    openLibraryLineHikeRequest: Pair<Int, HikeId>?,
    communityMapNavigationEvent: CommunityMapNavigationEvent?,
    activityEndingEvent: ActivityEndingEvent?,
    currentSearchQuery: () -> String,
    onConsumeLibraryLineHikeRequest: (Int) -> Unit,
    onConsumeCommunityMapNavigationEvent: (Long) -> Unit,
    onConsumeActivityEndingEvent: (Long) -> Unit,
    onSyncBackStack: (List<Any>) -> Unit,
    onDismissAttributionDialog: () -> Unit,
    onExitSearch: () -> Unit,
    onClearSearch: () -> Unit
) {
    KeepPlacementSheetHalfDetent(controllers)
    ClearSearchWhenPlaceCloses(controllers = controllers, onClearSearch = onClearSearch)
    HandleExternalNavigationRequests(
        controllers = controllers,
        openRecordingRequest = openRecordingRequest,
        hikeRequests = hikeRequests,
        openSharedHikeRequest = openSharedHikeRequest,
        openLibraryLineHikeRequest = openLibraryLineHikeRequest,
        communityMapNavigationEvent = communityMapNavigationEvent,
        activityEndingEvent = activityEndingEvent,
        currentSearchQuery = currentSearchQuery,
        onConsumeLibraryLineHikeRequest = onConsumeLibraryLineHikeRequest,
        onConsumeCommunityMapNavigationEvent = onConsumeCommunityMapNavigationEvent,
        onConsumeActivityEndingEvent = onConsumeActivityEndingEvent,
        onExitSearch = onExitSearch
    )
    SyncShellBackStackEffect(controllers = controllers, onSyncBackStack = onSyncBackStack)
    ShellBackHandlers(
        canPop = controllers.navigator.canPop,
        showAttributionDialog = showAttributionDialog,
        searchQueryState = searchQueryState,
        isSearchActive = controllers.isSearchActive,
        shellLayout = shellLayout,
        sheetDetent = controllers.sheetDetent,
        onDismissAttributionDialog = onDismissAttributionDialog,
        onExitSearch = onExitSearch,
        onCollapseSheet = { controllers.sheetDetent = SheetDetent.PEEK }
    )
}

@Composable
private fun rememberNavigationContent(
    controllers: ShellNavControllers,
    shellLayout: ShellLayout,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    homeScope: ShellHomeScope,
    onBrowseTrailsAround: (GeoCoordinate) -> Unit,
    homeContent: @Composable (ShellHomeScope) -> Unit
): @Composable (homeShortfall: () -> Int) -> Unit {
    val currentHomeScope by rememberUpdatedState(homeScope)
    val currentHomeContent by rememberUpdatedState(homeContent)
    val currentOnBrowseTrailsAround by rememberUpdatedState(onBrowseTrailsAround)
    val currentShellLayout by rememberUpdatedState(shellLayout)
    val transitions = remember { FullWindowTransitions(shellLayout = { currentShellLayout }) }
    val backStack = controllers.backStack
    val navigator = controllers.navigator

    return remember(backStack, navigator, entryProviderInstallers) {
        movableContentOf { homeShortfall: () -> Int ->
            val currentHomeShortfall by rememberUpdatedState(homeShortfall)
            val stores = rememberViewModelStoreProvider()
            NavDisplay(
                backStack = backStack,
                onBack = { navigator.commitBack() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(stores),
                    remember(stores) { parentViewModelStoreDecorator(stores) }
                ),
                transitionSpec = transitions.push,
                popTransitionSpec = transitions.pop,
                predictivePopTransitionSpec = transitions.predictivePop,
                entryProvider = entryProvider<NavKey> {
                    entry<MapHomeRoute> {
                        // Never measured taller than its own sheet, under a route too; see FitHomeToItsSheet.
                        FitHomeToItsSheet(shortfall = { currentHomeShortfall() }) {
                            currentHomeContent(currentHomeScope)
                        }
                    }
                    entry<SearchedPlaceRoute> { route ->
                        SearchedPlaceRoute(
                            route = route,
                            actions = searchedPlaceActions(
                                route = route,
                                navigator = navigator,
                                chips = currentHomeScope.chips,
                                onBrowseTrailsAround = currentOnBrowseTrailsAround
                            )
                        )
                    }
                    entryProviderInstallers.forEach { install -> install(navigator) }
                }.markingFullWindowEntries().withRouteBackHandlers(navigator)
            )
        }
    }
}

@Composable
private fun ShellBackHandlers(
    canPop: Boolean,
    showAttributionDialog: Boolean,
    searchQueryState: State<String>,
    isSearchActive: Boolean,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    onDismissAttributionDialog: () -> Unit,
    onExitSearch: () -> Unit,
    onCollapseSheet: () -> Unit
) {
    // Read here and no higher: a read further up runs the whole shell again for every letter typed.
    val searchQuery = searchQueryState.value
    BackHandler(enabled = !canPop && showAttributionDialog, onBack = onDismissAttributionDialog)
    BackHandler(
        enabled = !canPop && !showAttributionDialog && (isSearchActive || searchQuery.isNotBlank()),
        onBack = onExitSearch
    )
    BackHandler(
        enabled = !canPop &&
            !showAttributionDialog &&
            !isSearchActive &&
            searchQuery.isBlank() &&
            shellLayout == ShellLayout.BOTTOM_SHEET &&
            sheetDetent != SheetDetent.PEEK,
        onBack = onCollapseSheet
    )
}
