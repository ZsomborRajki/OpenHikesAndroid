package app.openhikes.shell

import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.ActivityEnding
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikeScopedRoute
import app.openhikes.core.ui.navigation.HoldsBackRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import app.openhikes.core.ui.navigation.RecordingAddPlaceRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.WalkSummaryRoute

/**
 * Takes the hiker where an activity ended from the map leads. The activity is over by then: only the
 * screen waits for an open form that may hold Back, as in [returnToOrOpen]. A discarded recording
 * leaves nothing to save to, so its forms go with it. A walk that ended by itself opens its summary
 * only where that takes nothing away ([hasRoomForSummary]); it is in *History* either way.
 */
internal fun handleActivityEnding(
    controllers: ShellNavControllers,
    ending: ActivityEnding,
    currentSearchQuery: () -> String,
    onExitSearch: () -> Unit
) {
    when (ending) {
        is ActivityEnding.RecordingSaved -> showSavedRecording(controllers, ending.hikeId, onExitSearch)
        ActivityEnding.RecordingKept -> showKeptRecording(controllers, onExitSearch)
        is ActivityEnding.RecordingDiscarded -> {
            ending.hikeId?.let { controllers.navigator.removeRoutesForHike(it) }
            controllers.navigator.removeRoutesMatching { it == RecordingRoute }
        }
        is ActivityEnding.WalkKept -> showWalkSummary(controllers, ending.hikeId, ending.walkId, onExitSearch)
        is ActivityEnding.WalkEndedItself -> if (controllers.hasRoomForSummary(ending, currentSearchQuery)) {
            showWalkSummary(controllers, ending.hikeId, ending.walkId, onExitSearch)
        }
    }
}

/** Over the trail's own screen and, for a finished trail, over My Hikes with no search under way. */
private fun ShellNavControllers.hasRoomForSummary(
    ending: ActivityEnding.WalkEndedItself,
    currentSearchQuery: () -> String
): Boolean = when (backStack.lastOrNull()) {
    HikeDetailRoute(ending.hikeId) -> true
    MapHomeRoute ->
        ending is ActivityEnding.TrailFinished &&
            !isCommunitySelected &&
            !isSearchActive &&
            currentSearchQuery().isBlank()
    else -> false
}

private fun showWalkSummary(
    controllers: ShellNavControllers,
    hikeId: HikeId,
    walkId: String,
    onExitSearch: () -> Unit
) = controllers.returnToOrOpen(
    route = HikeDetailRoute(hikeId),
    exitSearch = onExitSearch,
    next = WalkSummaryRoute(hikeId, walkId)
)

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
