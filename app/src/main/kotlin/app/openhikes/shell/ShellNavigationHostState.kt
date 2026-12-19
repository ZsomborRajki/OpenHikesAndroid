package app.openhikes.shell

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.map.MapFocus
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.EntryProviderInstaller
import app.openhikes.core.ui.navigation.FullWindowRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.ProPaywallRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import app.openhikes.feature.map.SearchedPlaceRoute

@Immutable
internal data class ShellNavigationHostState(
    val sheetDetent: SheetDetent,
    val isMapModesOpen: Boolean,
    val isWeatherDetailOpen: Boolean,
    val isRecordingOnTop: Boolean,
    val topHikeId: HikeId?,
    val isCenterPlacementActive: Boolean,
    val isPhotoViewerCoveringMap: Boolean,
    val fillsEntireWindow: Boolean,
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
    val onProceedToRecording: (RecordingSeed?) -> Unit,
    val onOpenMapModes: () -> Unit,
    val onOpenWeather: () -> Unit,
    val onOpenOfflineMaps: () -> Unit,
    val onDropPin: (MapPlaceSuggestion) -> Unit,
    /** The one `NavDisplay`, told the home screen's [FitHomeToItsSheet] shortfall where it is drawn. */
    val navigationContent: @Composable (homeShortfall: () -> Int) -> Unit
)

/**
 * What a looked-up place's sheet reaches outside the navigator: the forecast for the place, and a
 * community trail search around it.
 */
@Immutable
internal data class SearchedPlaceCallbacks(
    val onOpenWeather: (PlaceWeatherRoute) -> Unit = {},
    val onBrowseTrailsAround: (GeoCoordinate) -> Unit = {}
)

@Immutable
private data class ShellNavActions(
    val exitSearch: () -> Unit,
    val onSearchFocusChanged: (Boolean) -> Unit,
    val onTopSearchExpandedChange: (Boolean) -> Unit,
    val onDismissSearchFocus: () -> Unit,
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
    val onProceedToRecording: (RecordingSeed?) -> Unit,
    val onOpenMapModes: () -> Unit,
    val onOpenWeather: () -> Unit,
    val onOpenOfflineMaps: () -> Unit,
    val onHikeDeleted: (HikeId) -> Unit
)

@Stable
internal class SheetDetentMemory(
    val beforeSettingsState: MutableState<SheetDetent?>,
    val beforeMapModesState: MutableState<SheetDetent?>,
    val beforeWeatherState: MutableState<SheetDetent?>,
    val beforePaywallState: MutableState<SheetDetent?>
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

    var detentBeforeSettings: SheetDetent?
        get() = detentMemory.beforeSettingsState.value
        set(value) {
            detentMemory.beforeSettingsState.value = value
        }

    var detentBeforeMapModes: SheetDetent?
        get() = detentMemory.beforeMapModesState.value
        set(value) {
            detentMemory.beforeMapModesState.value = value
        }

    var detentBeforeWeather: SheetDetent?
        get() = detentMemory.beforeWeatherState.value
        set(value) {
            detentMemory.beforeWeatherState.value = value
        }

    var detentBeforePaywall: SheetDetent?
        get() = detentMemory.beforePaywallState.value
        set(value) {
            detentMemory.beforePaywallState.value = value
        }

    var isSearchActive: Boolean
        get() = isSearchActiveState.value
        set(value) {
            isSearchActiveState.value = value
        }

    /** Whether the home sheet lists community trails instead of the hiker's own library. */
    var isCommunitySelected: Boolean
        get() = isCommunitySelectedState.value
        set(value) {
            isCommunitySelectedState.value = value
        }
}

@Composable
private fun rememberShellNavControllers(startsWithExpandedSheet: Boolean): ShellNavControllers {
    val sheetDetentState = rememberSaveable {
        mutableStateOf(if (startsWithExpandedSheet) SheetDetent.HALF else SheetDetent.PEEK)
    }
    val detentBeforeSettingsState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val detentBeforeMapModesState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val detentBeforeWeatherState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val detentBeforePaywallState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val isSearchActiveState = rememberSaveable { mutableStateOf(false) }
    val isCommunitySelectedState = rememberSaveable { mutableStateOf(false) }
    val backStack = rememberNavBackStack(MapHomeRoute)
    val navigator = remember(backStack) {
        OpenHikesNavigator(
            backStack = backStack,
            onCollapseSheet = { sheetDetentState.value = SheetDetent.PEEK },
            onRevealMap = {
                if (sheetDetentState.value == SheetDetent.EXPANDED) sheetDetentState.value = SheetDetent.HALF
            }
        )
    }
    val detentMemory = remember(
        detentBeforeSettingsState,
        detentBeforeMapModesState,
        detentBeforeWeatherState,
        detentBeforePaywallState
    ) {
        SheetDetentMemory(
            beforeSettingsState = detentBeforeSettingsState,
            beforeMapModesState = detentBeforeMapModesState,
            beforeWeatherState = detentBeforeWeatherState,
            beforePaywallState = detentBeforePaywallState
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

@Immutable
internal data class ShellExternalNavRequests(
    val openRecordingRequestCount: Int = 0,
    val openWalkHikeRequest: Pair<Int, HikeId>? = null,
    val openWalkConflictRequestCount: Int = 0,
    val openTrailMakerRequestCount: Int = 0,
    val openSharedHikeRequest: Pair<Int, SharedHikeLinkId>? = null,
    val openLibraryLineHikeRequest: Pair<Int, HikeId>? = null,
    val communityMapNavigationEvent: CommunityMapNavigationEvent? = null,
    val activityEndingEvent: ActivityEndingEvent? = null,
    val addPlaceRequest: Long? = null,
    val proceedToRecordingRequest: ProceedToRecordingRequest? = null,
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
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit,
    onRequestEndWalkForRecording: () -> Unit,
    onSyncBackStack: (List<Any>) -> Unit,
    onMapFocusChanged: (MapFocus) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onDismissAttributionDialog: () -> Unit,
    homeChipHooks: ShellHomeChipHooks,
    homeContent: @Composable (ShellHomeScope) -> Unit
): ShellNavigationHostState {
    val controllers = rememberShellNavControllers(launchConfig.startsWithExpandedSheet)
    val endWalkRequestCount = externalRequests.openWalkConflictRequestCount
    LaunchedEffect(endWalkRequestCount) {
        if (endWalkRequestCount > 0 && isWalkActive && !isRecordingActive) onRequestEndWalkForRecording()
    }
    val actions = rememberShellNavActions(
        controllers = controllers,
        searchQuery = searchQueryState.value,
        isRecordingActive = isRecordingActive,
        activeRecordingHikeId = activeRecordingHikeId,
        isWalkActive = isWalkActive,
        defaultAddPlaceCoordinateProvider = defaultAddPlaceCoordinateProvider,
        latestRecordingCoordinateProvider = latestRecordingCoordinateProvider,
        onRequestAutoStartRecording = onRequestAutoStartRecording,
        onRequestEndWalkForRecording = onRequestEndWalkForRecording,
        onClearSearch = onClearSearch
    )
    OpenTrailMakerOnRequest(externalRequests.openTrailMakerRequestCount, actions.onOpenTrailMaker)
    ReportMapFocusEffect(controllers, searchQueryState, onMapFocusChanged)
    CoordinateShellNavigation(
        controllers = controllers,
        showAttributionDialog = showAttributionDialog,
        searchQuery = searchQueryState.value,
        shellLayout = shellLayout,
        openRecordingRequestCount = externalRequests.openRecordingRequestCount,
        openWalkHikeRequest = externalRequests.openWalkHikeRequest,
        openSharedHikeRequest = externalRequests.openSharedHikeRequest,
        openLibraryLineHikeRequest = externalRequests.openLibraryLineHikeRequest,
        communityMapNavigationEvent = externalRequests.communityMapNavigationEvent,
        activityEndingEvent = externalRequests.activityEndingEvent,
        onConsumeLibraryLineHikeRequest = externalRequests.onConsumeLibraryLineHikeRequest,
        onConsumeCommunityMapNavigationEvent = externalRequests.onConsumeCommunityMapNavigationEvent,
        onConsumeActivityEndingEvent = externalRequests.onConsumeActivityEndingEvent,
        onSyncBackStack = onSyncBackStack,
        onDismissAttributionDialog = onDismissAttributionDialog,
        onExitSearch = actions.exitSearch,
        onClearSearch = onClearSearch
    )
    val isSheetCoveringMapState = remember(controllers, shellLayout) {
        derivedStateOf { shellLayout == ShellLayout.BOTTOM_SHEET && controllers.sheetDetent == SheetDetent.EXPANDED }
    }
    val homeScope = actions.toHomeScope(
        searchQueryState = searchQueryState,
        isSearchActiveState = controllers.isSearchActiveState,
        isSheetCoveringMapState = isSheetCoveringMapState,
        showsInlineSearch = shellLayout == ShellLayout.SIDE_PANEL,
        onSearchQueryChange = onSearchQueryChange,
        onClearSearch = onClearSearch
    ).copy(chips = rememberHomeChips(controllers, homeChipHooks, actions.exitSearch, actions.onOpenTrailMaker))
    val navigationContent = rememberNavigationContent(
        backStack = controllers.backStack,
        navigator = controllers.navigator,
        entryProviderInstallers = entryProviderInstallers,
        homeScope = homeScope,
        placeCallbacks = controllers.searchedPlaceCallbacks(homeChipHooks),
        homeContent = homeContent
    )
    return buildShellNavigationHostState(controllers, activeRecordingHikeId, actions, homeScope, navigationContent)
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

private fun buildShellNavigationHostState(
    controllers: ShellNavControllers,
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
        isWeatherDetailOpen = topRoute == WeatherDetailRoute || topRoute is PlaceWeatherRoute,
        isRecordingOnTop = topRoute == RecordingRoute,
        topHikeId = (topRoute as? HikeDetailRoute)?.hikeId,
        isCenterPlacementActive = topRoute is AddHikePlaceRoute,
        isPhotoViewerCoveringMap = topRoute is HikePhotoViewerRoute || topRoute is CommunityPhotoViewerRoute,
        fillsEntireWindow = topRoute is FullWindowRoute,
        isHomeOnTop = controllers.backStack.size <= 1,
        isPlaceOnTop = topRoute is SearchedPlaceRoute,
        showAddPlaceButton = showAddPlaceButton,
        isSearchActive = controllers.isSearchActive,
        homeScope = homeScope,
        onDetentChange = { next ->
            controllers.sheetDetent = next
            if (next == SheetDetent.PEEK && controllers.isSearchActive) {
                actions.exitSearch()
            } else if (next != SheetDetent.EXPANDED && controllers.isSearchActive) {
                actions.onDismissSearchFocus()
            }
        },
        onOpenHike = actions.onOpenHike,
        onOpenRecording = actions.onOpenRecording,
        onOpenActivity = actions.onOpenActivity,
        onAddPlace = actions.onAddPlace,
        onProceedToRecording = actions.onProceedToRecording,
        onOpenMapModes = actions.onOpenMapModes,
        onOpenWeather = actions.onOpenWeather,
        onOpenOfflineMaps = actions.onOpenOfflineMaps,
        onDropPin = actions.onDropPin,
        navigationContent = navigationContent
    )
}

@Composable
private fun rememberShellNavActions(
    controllers: ShellNavControllers,
    searchQuery: String,
    isRecordingActive: Boolean,
    activeRecordingHikeId: HikeId?,
    isWalkActive: Boolean,
    defaultAddPlaceCoordinateProvider: (HikeId) -> GeoCoordinate,
    latestRecordingCoordinateProvider: () -> GeoCoordinate?,
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit,
    onRequestEndWalkForRecording: () -> Unit,
    onClearSearch: () -> Unit
): ShellNavActions {
    val focusManager = LocalFocusManager.current
    val clearFocus = { focusManager.clearFocus(force = true) }
    val currentSearchQuery by rememberUpdatedState(searchQuery)
    val currentIsRecordingActive by rememberUpdatedState(isRecordingActive)
    val currentActiveRecordingHikeId by rememberUpdatedState(activeRecordingHikeId)
    val currentIsWalkActive by rememberUpdatedState(isWalkActive)
    val exitSearch = {
        onClearSearch()
        controllers.isSearchActive = false
        clearFocus()
    }
    val proceedToRecording = { carrying: RecordingSeed? ->
        controllers.proceedToRecordingRoute(currentIsRecordingActive, exitSearch, clearFocus, carrying) {
            onRequestAutoStartRecording(it)
        }
    }
    return ShellNavActions(
        exitSearch = exitSearch,
        onSearchFocusChanged = { focused -> controllers.updateSearchFocus(focused, currentSearchQuery) },
        onTopSearchExpandedChange = { expanded -> controllers.isSearchActive = expanded },
        onDismissSearchFocus = { controllers.dismissSearchFocus(clearFocus) },
        onOpenSettings = { controllers.openSettings(exitSearch) },
        onOpenTotals = { controllers.openTotals(exitSearch, clearFocus) },
        onOpenHike = { hikeId -> controllers.openRouteFromSearch(HikeDetailRoute(hikeId), clearFocus) },
        onOpenWalk = { hikeId, walkId ->
            controllers.openRouteFromSearch(WalkSummaryRoute(hikeId, walkId), clearFocus)
        },
        onOpenPlace = { place -> controllers.openRouteFromSearch(place.toRoute(), clearFocus) },
        onDropPin = { pin -> controllers.dropPin(pin.toRoute(), clearFocus) },
        onOpenCommunityPreview = { id -> controllers.openRouteFromSearch(CommunityTrailPreviewRoute(id), clearFocus) },
        onOpenRecording = {
            if (!currentIsRecordingActive && currentIsWalkActive) {
                onRequestEndWalkForRecording()
            } else {
                proceedToRecording(null)
            }
        },
        onOpenActivity = { activity -> controllers.openActiveActivityRoute(activity.route(), exitSearch, clearFocus) },
        onOpenTrailMaker = { controllers.openTrailMaker(exitSearch, clearFocus) },
        onAddPlace = {
            clearFocus()
            controllers.openAddPlace(
                currentActiveRecordingHikeId,
                defaultAddPlaceCoordinateProvider,
                latestRecordingCoordinateProvider
            )
        },
        onProceedToRecording = proceedToRecording,
        onOpenMapModes = { controllers.toggleMapModesRoute(exitSearch, clearFocus) },
        onOpenWeather = { controllers.toggleWeatherDetailRoute(exitSearch, clearFocus) },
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
    clearFocus()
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
    if (isSearchActive) exitSearch()
    clearFocus()
    if (sheetDetent == SheetDetent.PEEK) sheetDetent = SheetDetent.HALF
    val existingIndex = backStack.indexOfLast { it == route }
    if (existingIndex >= 1) {
        while (backStack.lastIndex > existingIndex) {
            backStack.removeAt(backStack.lastIndex)
        }
    } else if (backStack.lastOrNull() != route) {
        navigator.navigate(route)
    }
}

/**
 * Routes that set the sheet's height when they come on top: placing a stop keeps the map in view at half,
 * and the OpenHikes Pro paywall opens expanded so its price and Subscribe are on screen. Leaving the
 * paywall gives back the height it found (Map Modes' half, say), as Settings and the weather do.
 */
@Composable
private fun SetSheetDetentForTopRoute(controllers: ShellNavControllers) {
    val topRoute = controllers.backStack.lastOrNull()
    LaunchedEffect(topRoute) {
        when {
            topRoute is AddHikePlaceRoute && controllers.sheetDetent != SheetDetent.HALF ->
                controllers.sheetDetent = SheetDetent.HALF
            topRoute == ProPaywallRoute -> {
                if (controllers.detentBeforePaywall == null) {
                    controllers.detentBeforePaywall = controllers.sheetDetent
                }
                controllers.sheetDetent = SheetDetent.EXPANDED
            }
            ProPaywallRoute !in controllers.backStack -> controllers.detentBeforePaywall?.let { previous ->
                controllers.sheetDetent = previous
                controllers.detentBeforePaywall = null
            }
        }
    }
}

@Composable
private fun CoordinateShellNavigation(
    controllers: ShellNavControllers,
    showAttributionDialog: Boolean,
    searchQuery: String,
    shellLayout: ShellLayout,
    openRecordingRequestCount: Int,
    openWalkHikeRequest: Pair<Int, HikeId>?,
    openSharedHikeRequest: Pair<Int, SharedHikeLinkId>?,
    openLibraryLineHikeRequest: Pair<Int, HikeId>?,
    communityMapNavigationEvent: CommunityMapNavigationEvent?,
    activityEndingEvent: ActivityEndingEvent?,
    onConsumeLibraryLineHikeRequest: (Int) -> Unit,
    onConsumeCommunityMapNavigationEvent: (Long) -> Unit,
    onConsumeActivityEndingEvent: (Long) -> Unit,
    onSyncBackStack: (List<Any>) -> Unit,
    onDismissAttributionDialog: () -> Unit,
    onExitSearch: () -> Unit,
    onClearSearch: () -> Unit
) {
    SetSheetDetentForTopRoute(controllers)
    ClearSearchWhenPlaceCloses(controllers = controllers, onClearSearch = onClearSearch)
    HandleExternalNavigationRequests(
        controllers = controllers,
        openRecordingRequestCount = openRecordingRequestCount,
        openWalkHikeRequest = openWalkHikeRequest,
        openSharedHikeRequest = openSharedHikeRequest,
        openLibraryLineHikeRequest = openLibraryLineHikeRequest,
        communityMapNavigationEvent = communityMapNavigationEvent,
        activityEndingEvent = activityEndingEvent,
        onConsumeLibraryLineHikeRequest = onConsumeLibraryLineHikeRequest,
        onConsumeCommunityMapNavigationEvent = onConsumeCommunityMapNavigationEvent,
        onConsumeActivityEndingEvent = onConsumeActivityEndingEvent,
        onExitSearch = onExitSearch
    )
    SyncShellBackStackEffect(controllers = controllers, onSyncBackStack = onSyncBackStack)
    ShellBackHandlers(
        canPop = controllers.navigator.canPop,
        showAttributionDialog = showAttributionDialog,
        searchQuery = searchQuery,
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
    backStack: NavBackStack<NavKey>,
    navigator: OpenHikesNavigator,
    entryProviderInstallers: Set<EntryProviderInstaller>,
    homeScope: ShellHomeScope,
    placeCallbacks: SearchedPlaceCallbacks,
    homeContent: @Composable (ShellHomeScope) -> Unit
): @Composable (homeShortfall: () -> Int) -> Unit {
    val currentHomeScope by rememberUpdatedState(homeScope)
    val currentHomeContent by rememberUpdatedState(homeContent)
    val currentPlaceCallbacks by rememberUpdatedState(placeCallbacks)

    return remember(backStack, navigator, entryProviderInstallers) {
        movableContentOf { homeShortfall: () -> Int ->
            val currentHomeShortfall by rememberUpdatedState(homeShortfall)
            NavDisplay(
                backStack = backStack,
                onBack = { navigator.pop() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator()
                ),
                transitionSpec = FullWindowTransitions.push,
                popTransitionSpec = FullWindowTransitions.pop,
                predictivePopTransitionSpec = FullWindowTransitions.predictivePop,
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
                                callbacks = currentPlaceCallbacks
                            )
                        )
                    }
                    entryProviderInstallers.forEach { install -> install(navigator) }
                }.markingFullWindowEntries()
            )
        }
    }
}

@Composable
private fun ShellBackHandlers(
    canPop: Boolean,
    showAttributionDialog: Boolean,
    searchQuery: String,
    isSearchActive: Boolean,
    shellLayout: ShellLayout,
    sheetDetent: SheetDetent,
    onDismissAttributionDialog: () -> Unit,
    onExitSearch: () -> Unit,
    onCollapseSheet: () -> Unit
) {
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
