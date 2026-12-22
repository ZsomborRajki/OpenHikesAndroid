package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.map.CommunityMapNavigationEvent
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.ActivityEndingEvent
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import app.openhikes.core.ui.navigation.CommonsPhotoDetailRoute
import app.openhikes.core.ui.navigation.CommonsPhotoGroupRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.LibraryTotalsRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.navigation.RecordingAddPlaceRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute

@Composable
internal fun HandleExternalNavigationRequests(
    controllers: ShellNavControllers,
    openRecordingRequestCount: Int,
    openWalkHikeRequest: Pair<Int, HikeId>?,
    openSharedHikeRequest: Pair<Int, SharedHikeLinkId>?,
    openLibraryLineHikeRequest: Pair<Int, HikeId>?,
    communityMapNavigationEvent: CommunityMapNavigationEvent?,
    activityEndingEvent: ActivityEndingEvent?,
    onConsumeLibraryLineHikeRequest: (Int) -> Unit,
    onConsumeCommunityMapNavigationEvent: (Long) -> Unit,
    onConsumeActivityEndingEvent: (Long) -> Unit,
    onExitSearch: () -> Unit
) {
    LaunchedEffect(openRecordingRequestCount) {
        if (openRecordingRequestCount > 0) controllers.returnToOrOpen(RecordingRoute, onExitSearch)
    }
    LaunchedEffect(openWalkHikeRequest) {
        val targetHikeId = openWalkHikeRequest?.second ?: return@LaunchedEffect
        controllers.returnToOrOpen(HikeDetailRoute(targetHikeId), onExitSearch)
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
 * Opens a screen each time something outside the shell asks for it: Trail Maker for the *Make a
 * trail* launcher shortcut, as the home chip does, and the forecast for a tapped weather warning.
 */
@Composable
internal fun OpenOnRequest(requestCount: Int, onOpen: () -> Unit) {
    val currentOnOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(requestCount) {
        if (requestCount > 0) currentOnOpen()
    }
}

private fun handleActivityEnding(controllers: ShellNavControllers, ending: ActivityEnding, onExitSearch: () -> Unit) {
    when (ending) {
        is ActivityEnding.RecordingSaved -> {
            if (controllers.isSearchActive) onExitSearch()
            if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
            controllers.navigator.removeRoutesForHike(ending.hikeId)
            controllers.navigator.removeRoutesMatching { route ->
                route == RecordingRoute || route is RecordingAddPlaceRoute || route is PlacesNearbyRoute
            }
            controllers.navigator.navigate(HikeDetailRoute(ending.hikeId))
        }
        ActivityEnding.RecordingKept -> showKeptRecording(controllers, onExitSearch)
        is ActivityEnding.RecordingDiscarded -> {
            ending.hikeId?.let { controllers.navigator.removeRoutesForHike(it) }
            controllers.navigator.removeRoutesMatching { it == RecordingRoute }
        }
        is ActivityEnding.WalkKept -> {
            if (controllers.isSearchActive) onExitSearch()
            if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
            val detailRoute = HikeDetailRoute(ending.hikeId)
            val existingIndex = controllers.backStack.indexOfLast { it == detailRoute }
            if (existingIndex >= 1) {
                while (controllers.backStack.lastIndex > existingIndex) {
                    controllers.backStack.removeAt(controllers.backStack.lastIndex)
                }
            } else if (controllers.backStack.lastOrNull() != detailRoute) {
                controllers.navigator.navigate(detailRoute)
            }
            controllers.navigator.navigate(WalkSummaryRoute(ending.hikeId, ending.walkId))
        }
    }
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
 * and what covers it closes as Back would close it; see [OpenHikesNavigator.returnTo].
 *
 * A peeking sheet is raised last, once closing Map Modes or the forecast has given it back the
 * height it had before them: at its peek the screen asked for would not be seen.
 */
internal fun ShellNavControllers.returnToOrOpen(route: OpenHikesRoute, exitSearch: () -> Unit) {
    if (isSearchActive) exitSearch()
    navigator.returnTo(route)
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
        if (top == MapHomeRoute) {
            controllers.detentBeforeSettings?.let { previous ->
                controllers.sheetDetent = previous
                controllers.detentBeforeSettings = null
            }
        }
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
    if (currentStack.any { it == WeatherDetailRoute || it is PlaceWeatherRoute }) return
    val previousDetent = controllers.detentBeforeWeather ?: return
    controllers.sheetDetent = previousDetent
    controllers.detentBeforeWeather = null
}

internal fun ShellNavControllers.openSettings(exitSearch: () -> Unit) {
    if (isSearchActive) exitSearch()
    if (detentBeforeSettings == null) detentBeforeSettings = sheetDetent
    sheetDetent = SheetDetent.EXPANDED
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

internal fun ShellNavControllers.toggleWeatherDetailRoute(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    if (backStack.lastOrNull() == WeatherDetailRoute) {
        navigator.pop()
    } else {
        if (isSearchActive) exitSearch()
        clearFocus()
        if (detentBeforeWeather == null) detentBeforeWeather = sheetDetent
        sheetDetent = SheetDetent.EXPANDED
        navigator.removeRoutesMatching { it == WeatherDetailRoute }
        navigator.navigate(WeatherDetailRoute)
    }
}

/**
 * Shows the forecast for a tapped weather warning at the height its badge opens it at, over the
 * screen already open: Back returns there, a recording or a half-filled form included.
 */
internal fun ShellNavControllers.openForecast(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    clearFocus()
    val detentBefore = detentBeforeWeather ?: sheetDetent
    returnToOrOpen(WeatherDetailRoute, exitSearch)
    // A screen over an open forecast that asks before it closes stays up, at its own height.
    if (navigator.currentRoute != WeatherDetailRoute) return
    detentBeforeWeather = detentBefore
    sheetDetent = SheetDetent.EXPANDED
}

internal fun ShellNavControllers.proceedToRecordingRoute(
    isRecordingActive: Boolean,
    exitSearch: () -> Unit,
    clearFocus: () -> Unit,
    carrying: RecordingSeed?,
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit
) {
    clearFocus()
    if (!isRecordingActive) onRequestAutoStartRecording(carrying)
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
