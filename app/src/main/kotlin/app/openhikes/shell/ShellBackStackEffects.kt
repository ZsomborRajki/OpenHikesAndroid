package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.CommonsPhotoDetailRoute
import app.openhikes.core.ui.navigation.CommonsPhotoGroupRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikeScopedRoute
import app.openhikes.core.ui.navigation.HoldsBackRoute
import app.openhikes.core.ui.navigation.LibraryTotalsRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.navigation.RecordingAddPlaceRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute

@Composable
internal fun HandleExternalNavigationRequests(
    controllers: ShellNavControllers,
    openRecordingRequest: OpenRecordingRequest?,
    hikeRequests: OpenHikeRequests?,
    openSharedHikeRequest: Pair<Int, SharedHikeLinkId>?,
    openLibraryLineHikeRequest: Pair<Int, HikeId>?,
    communityMapNavigationEvent: CommunityMapNavigationEvent?,
    activityEndingEvent: ActivityEndingEvent?,
    onConsumeLibraryLineHikeRequest: (Int) -> Unit,
    onConsumeCommunityMapNavigationEvent: (Long) -> Unit,
    onConsumeActivityEndingEvent: (Long) -> Unit,
    onExitSearch: () -> Unit
) {
    DisposableEffect(controllers, hikeRequests) {
        hikeRequests?.bindArrival(controllers)
        onDispose { controllers.navigator.onStackChanged = null }
    }
    ObserveRecordingReturn(controllers.navigator)
    LaunchedEffect(openRecordingRequest) {
        openRecordingRequest?.land(controllers, onExitSearch)
    }
    val openWalkHikeRequest = hikeRequests?.pending
    LaunchedEffect(controllers, openWalkHikeRequest) {
        openWalkHikeRequest?.land(controllers, onExitSearch)
    }
    LaunchedEffect(openSharedHikeRequest) {
        val linkId = openSharedHikeRequest?.second ?: return@LaunchedEffect
        openSharedHikeFromLink(controllers, linkId, onExitSearch)
    }
    LaunchedEffect(openLibraryLineHikeRequest) {
        val (requestToken, targetHikeId) = openLibraryLineHikeRequest ?: return@LaunchedEffect
        controllers.returnToOrOpen(HikeDetailRoute(targetHikeId), onExitSearch)
        onConsumeLibraryLineHikeRequest(requestToken)
    }
    LaunchedEffect(communityMapNavigationEvent) {
        val event = communityMapNavigationEvent ?: return@LaunchedEffect
        handleCommunityNavigationEvent(controllers, event, onExitSearch)
        onConsumeCommunityMapNavigationEvent(event.token)
    }
    LaunchedEffect(activityEndingEvent) {
        val event = activityEndingEvent ?: return@LaunchedEffect
        handleActivityEnding(controllers, event.ending, onExitSearch)
        onConsumeActivityEndingEvent(event.token)
    }
}

/**
 * Takes the hiker where an activity ended from the map leads. The activity is over by then: only the
 * screen waits for an open form that may hold Back, as in [returnToOrOpen]. A discarded recording
 * leaves nothing to save to, so its forms go with it.
 */
internal fun handleActivityEnding(controllers: ShellNavControllers, ending: ActivityEnding, onExitSearch: () -> Unit) {
    when (ending) {
        is ActivityEnding.RecordingSaved -> showSavedRecording(controllers, ending.hikeId, onExitSearch)
        ActivityEnding.RecordingKept -> showKeptRecording(controllers, onExitSearch)
        is ActivityEnding.RecordingDiscarded -> {
            ending.hikeId?.let { controllers.navigator.removeRoutesForHike(it) }
            controllers.navigator.removeRoutesMatching { it == RecordingRoute }
        }
        is ActivityEnding.WalkKept -> controllers.returnToOrOpen(
            route = HikeDetailRoute(ending.hikeId),
            exitSearch = onExitSearch,
            next = WalkSummaryRoute(ending.hikeId, ending.walkId)
        )
    }
}

/**
 * Opens the hike a recording was saved as, and closes the recording's own screens. An open form of it
 * may still be saving to it, so the hike takes the recording's place under that form, also when Map
 * Modes, say, covers it. Another hike's form opened over that one is not asked to close for a hike it
 * has nothing to do with: both stay as they are, under the saved hike.
 */
private fun showSavedRecording(controllers: ShellNavControllers, hikeId: HikeId, onExitSearch: () -> Unit) {
    val navigator = controllers.navigator
    val savedHike = HikeDetailRoute(hikeId)
    val isAboutHike = { route: NavKey? -> (route as? HikeScopedRoute)?.hikeId == hikeId }
    val lastHikeForm = controllers.backStack.lastOrNull { it is HoldsBackRoute && it is HikeScopedRoute }
    if (isAboutHike(lastHikeForm)) navigator.replace(RecordingRoute, savedHike)
    navigator.removeRoutesMatching { route ->
        val isOfRecording = route == RecordingRoute || route is RecordingAddPlaceRoute || route is PlacesNearbyRoute
        isOfRecording || (isAboutHike(route) && route != savedHike && route !is HoldsBackRoute)
    }
    controllers.returnToOrOpen(savedHike, onExitSearch)
}

/** No hike exists yet to open: the recording screen says the stopped recording is kept, and why. */
private fun showKeptRecording(controllers: ShellNavControllers, onExitSearch: () -> Unit) {
    if (controllers.isSearchActive) onExitSearch()
    if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
    controllers.navigator.removeRoutesMatching { route ->
        route is RecordingAddPlaceRoute || route is PlacesNearbyRoute
    }
    if (controllers.backStack.lastOrNull() != RecordingRoute) {
        controllers.navigator.removeRoutesMatching { it == RecordingRoute }
        controllers.navigator.navigate(RecordingRoute)
    }
}

private fun handleCommunityNavigationEvent(
    controllers: ShellNavControllers,
    event: CommunityMapNavigationEvent,
    onExitSearch: () -> Unit
) {
    if (controllers.isSearchActive) onExitSearch()
    if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
    when (event) {
        is CommunityMapNavigationEvent.OpenPreview -> {
            val target = CommunityTrailPreviewRoute(event.listingId)
            val top = controllers.backStack.lastOrNull()
            if (top is CommunityTrailPreviewRoute) {
                if (top != target) controllers.navigator.replaceTop(target)
            } else {
                controllers.navigator.navigate(target)
            }
        }
        is CommunityMapNavigationEvent.OpenSavedHike -> {
            val target = HikeDetailRoute(event.hikeId)
            if (controllers.backStack.lastOrNull() is CommunityTrailPreviewRoute) {
                controllers.navigator.replaceTop(target)
            } else {
                controllers.navigator.navigate(target)
            }
        }
        is CommunityMapNavigationEvent.OpenCommonsPhoto -> {
            controllers.navigator.navigate(CommonsPhotoDetailRoute(event.photoId))
        }
        is CommunityMapNavigationEvent.OpenCommonsPhotoGroup -> {
            controllers.navigator.navigate(CommonsPhotoGroupRoute(event.groupId))
        }
    }
}

/**
 * The one rule for a screen asked for by something that is not on the open one: a notification, a
 * widget, a launcher shortcut, the Quick Settings tile, an `openhikes://` link, and the map's own
 * activity capsule. A screen already open is returned to, never opened again over what covers it,
 * and what covers it closes as Back would close it; see [OpenHikesNavigator.returnTo]. [next] then
 * opens over it.
 *
 * A peeking sheet is raised last, once closing Map Modes or the forecast has given it back the
 * height it had before them: at its peek the screen asked for would not be seen.
 */
internal fun ShellNavControllers.returnToOrOpen(
    route: OpenHikesRoute,
    exitSearch: () -> Unit,
    next: OpenHikesRoute? = null,
    guard: OpenHikesNavigator.ReturnGuard? = null
) {
    if (guard?.isCurrent() == false) {
        guard.finish(reached = false)
        return
    }
    if (isSearchActive) exitSearch()
    if (next == null) navigator.returnTo(route, guard) else navigator.returnTo(route, next)
    val currentStack = backStack.toList()
    reconcileMapModesDetent(this, currentStack, currentStack.lastOrNull())
    reconcileWeatherDetent(this, currentStack)
    if (sheetDetent == SheetDetent.PEEK) sheetDetent = SheetDetent.HALF
}

@Composable
internal fun SyncShellBackStackEffect(controllers: ShellNavControllers, onSyncBackStack: (List<Any>) -> Unit) {
    LaunchedEffect(controllers.backStack.toList()) {
        val currentStack = controllers.backStack.toList()
        onSyncBackStack(currentStack)
        val top = currentStack.lastOrNull()
        reconcileMapModesDetent(controllers, currentStack, top)
        reconcileWeatherDetent(controllers, currentStack)
    }
}

private fun reconcileMapModesDetent(controllers: ShellNavControllers, currentStack: List<Any>, top: Any?) {
    if (MapModesRoute in currentStack) return
    val previousDetent = controllers.detentBeforeMapModes ?: return
    if (top !is OfflineMapsRoute) {
        controllers.sheetDetent = previousDetent
    }
    controllers.detentBeforeMapModes = null
}

private fun reconcileWeatherDetent(controllers: ShellNavControllers, currentStack: List<Any>) {
    controllers.detentMemory.onForecastsClosed(currentStack)?.let { controllers.sheetDetent = it }
}

internal fun ShellNavControllers.openSettings(exitSearch: () -> Unit) {
    if (isSearchActive) exitSearch()
    navigator.navigate(SettingsRoute)
}

internal fun ShellNavControllers.openTotals(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    if (isSearchActive) exitSearch()
    clearFocus()
    navigateHalfSheetIfPeek(LibraryTotalsRoute)
}

internal fun ShellNavControllers.toggleMapModesRoute(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    if (backStack.lastOrNull() == MapModesRoute) {
        navigator.pop()
    } else {
        if (isSearchActive) exitSearch()
        clearFocus()
        if (detentBeforeMapModes == null) detentBeforeMapModes = sheetDetent
        sheetDetent = SheetDetent.HALF
        navigator.removeRoutesMatching { it == MapModesRoute }
        navigator.navigate(MapModesRoute)
    }
}

/** Opens the forecast from the home sheet's weather chip, ending a search first. */
internal fun ShellNavControllers.openWeatherDetail(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    if (isSearchActive) exitSearch()
    clearFocus()
    navigator.openForecast(WeatherDetailRoute)
}

internal fun ShellNavControllers.proceedToRecordingRoute(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    clearFocus()
    returnToOrOpen(RecordingRoute, exitSearch)
}

internal fun ShellNavControllers.openAddPlace(
    activeRecordingHikeId: HikeId?,
    defaultAddPlaceCoordinateProvider: (HikeId) -> GeoCoordinate,
    latestRecordingCoordinateProvider: () -> GeoCoordinate?
) {
    when (val top = backStack.lastOrNull()) {
        is HikeDetailRoute -> {
            val coord = defaultAddPlaceCoordinateProvider(top.hikeId)
            navigateHalfSheetIfPeek(AddHikePlaceRoute(top.hikeId, coord.latitude, coord.longitude))
        }
        RecordingRoute -> if (activeRecordingHikeId != null) {
            val coord = latestRecordingCoordinateProvider()
            navigateHalfSheetIfPeek(
                RecordingAddPlaceRoute(activeRecordingHikeId, coord?.latitude, coord?.longitude)
            )
        }
        else -> Unit
    }
}
