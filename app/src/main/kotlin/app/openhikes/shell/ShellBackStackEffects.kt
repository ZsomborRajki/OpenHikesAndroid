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
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import app.openhikes.core.ui.navigation.LibraryTotalsRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.MapModesRoute
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.navigation.RecordingAddPlaceRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SettingsRoute
import app.openhikes.core.ui.navigation.SharedHikeRoute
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
        if (openRecordingRequestCount > 0) {
            if (controllers.isSearchActive) onExitSearch()
            if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
            if (controllers.backStack.lastOrNull() != RecordingRoute) {
                controllers.navigator.navigate(RecordingRoute)
            }
        }
    }
    LaunchedEffect(openWalkHikeRequest) {
        val targetHikeId = openWalkHikeRequest?.second ?: return@LaunchedEffect
        openHikeFromExternalRequest(controllers, targetHikeId, onExitSearch)
    }
    LaunchedEffect(openSharedHikeRequest) {
        val linkId = openSharedHikeRequest?.second ?: return@LaunchedEffect
        openSharedHikeFromLink(controllers, linkId, onExitSearch)
    }
    LaunchedEffect(openLibraryLineHikeRequest) {
        val (requestToken, targetHikeId) = openLibraryLineHikeRequest ?: return@LaunchedEffect
        openHikeFromExternalRequest(controllers, targetHikeId, onExitSearch)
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

/** Opens Trail Maker when the *Make a trail* launcher shortcut asks for it, as the home chip does. */
@Composable
internal fun OpenTrailMakerOnRequest(requestCount: Int, onOpenTrailMaker: () -> Unit) {
    val currentOnOpenTrailMaker by rememberUpdatedState(onOpenTrailMaker)
    LaunchedEffect(requestCount) {
        if (requestCount > 0) currentOnOpenTrailMaker()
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

private fun openHikeFromExternalRequest(
    controllers: ShellNavControllers,
    targetHikeId: HikeId,
    onExitSearch: () -> Unit
) {
    if (controllers.isSearchActive) onExitSearch()
    if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
    val targetRoute = HikeDetailRoute(targetHikeId)
    if (controllers.backStack.lastOrNull() != targetRoute) {
        controllers.navigator.navigate(targetRoute)
    }
}

/**
 * Shows a hike opened from its `openhikes.app` link over whatever is open, a recording or a walk
 * included, so Back returns to it. A second link replaces a shared hike already on top rather than
 * piling up, the same link again leaves it as it is, and a link already open deeper down is brought
 * to the top instead of being opened twice.
 */
private fun openSharedHikeFromLink(
    controllers: ShellNavControllers,
    linkId: SharedHikeLinkId,
    onExitSearch: () -> Unit
) {
    if (controllers.isSearchActive) onExitSearch()
    if (controllers.sheetDetent == SheetDetent.PEEK) controllers.sheetDetent = SheetDetent.HALF
    val target = SharedHikeRoute(linkId.value)
    if (controllers.backStack.lastOrNull() == target) return
    // The same link deeper in the stack moves up rather than appearing twice.
    controllers.navigator.removeRoutesMatching { it == target }
    if (controllers.backStack.lastOrNull() is SharedHikeRoute) {
        controllers.navigator.replaceTop(target)
    } else {
        controllers.navigator.navigate(target)
    }
}

@Composable
internal fun SyncShellBackStackEffect(controllers: ShellNavControllers, onSyncBackStack: (List<Any>) -> Unit) {
    LaunchedEffect(controllers.backStack.toList()) {
        val currentStack = controllers.backStack.toList()
        onSyncBackStack(currentStack)
        val top = currentStack.lastOrNull()
        reconcileMapModesDetent(controllers, currentStack, top)
        reconcileWeatherDetent(controllers, currentStack)
        reconcilePhotoViewerDetent(controllers, top)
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

private fun reconcilePhotoViewerDetent(controllers: ShellNavControllers, top: Any?) {
    if (top is HikePhotoViewerRoute || top is CommunityPhotoViewerRoute) {
        if (controllers.detentBeforePhotoViewer == null) {
            controllers.detentBeforePhotoViewer = controllers.sheetDetent
            controllers.sheetDetent = SheetDetent.EXPANDED
            controllers.isPhotoViewerExpanded = true
        }
    } else {
        val beforePhoto = controllers.detentBeforePhotoViewer
        if (beforePhoto != null) {
            if (controllers.sheetDetent == SheetDetent.EXPANDED) {
                controllers.sheetDetent = beforePhoto
            }
            controllers.detentBeforePhotoViewer = null
        }
        controllers.isPhotoViewerExpanded = true
    }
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

internal fun ShellNavControllers.proceedToRecordingRoute(
    isRecordingActive: Boolean,
    exitSearch: () -> Unit,
    clearFocus: () -> Unit,
    carrying: RecordingSeed?,
    onRequestAutoStartRecording: (RecordingSeed?) -> Unit
) {
    if (isSearchActive) exitSearch()
    clearFocus()
    if (!isRecordingActive) onRequestAutoStartRecording(carrying)
    navigateHalfSheetIfPeek(RecordingRoute)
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
