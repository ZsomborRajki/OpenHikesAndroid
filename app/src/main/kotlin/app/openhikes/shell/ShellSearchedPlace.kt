package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.PlaceWeatherRoute
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import app.openhikes.feature.map.SearchedPlaceActions
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter

/**
 * What a looked-up place's sheet offers. *Weather* opens the forecast for this place itself, not
 * whatever the map's weather badge is about. *Trails nearby* searches for community trails around
 * the place, closes it, and lists them; it is left out where community trails are not.
 */
internal fun searchedPlaceActions(
    route: SearchedPlaceRoute,
    navigator: OpenHikesNavigator,
    chips: HomeChipsState,
    callbacks: SearchedPlaceCallbacks
): SearchedPlaceActions = SearchedPlaceActions(
    onClose = { navigator.pop() },
    onOpenWeather = {
        callbacks.onOpenWeather(PlaceWeatherRoute(route.title, route.latitude, route.longitude))
    },
    onShowTrailsNearby = if (chips.showsCommunityChip) {
        {
            callbacks.onBrowseTrailsAround(GeoCoordinate(latitude = route.latitude, longitude = route.longitude))
            navigator.pop()
            if (!chips.isCommunitySelected) chips.onToggleCommunity()
        }
    } else {
        null
    }
)

/**
 * Clears the search once a looked-up place leaves the back stack, however it left (Close, system
 * Back, *Trails nearby*), so the home screen it returns to is not left holding the place's name.
 * Only a place leaving counts: recreating the shell with a place open clears nothing.
 */
@Composable
internal fun ClearSearchWhenPlaceCloses(controllers: ShellNavControllers, onClearSearch: () -> Unit) {
    val currentOnClearSearch by rememberUpdatedState(onClearSearch)
    LaunchedEffect(controllers.backStack) {
        snapshotFlow { controllers.backStack.any { it is SearchedPlaceRoute } }
            .distinctUntilChanged()
            .drop(1)
            .filter { hasPlace -> !hasPlace }
            .collect { currentOnClearSearch() }
    }
}

/**
 * Opens a place's forecast full height, like the weather badge's forecast, remembering the sheet's
 * height so leaving the forecast restores it.
 */
private fun ShellNavControllers.openPlaceWeather(route: PlaceWeatherRoute) {
    if (detentBeforeWeather == null) detentBeforeWeather = sheetDetent
    sheetDetent = SheetDetent.EXPANDED
    if (backStack.lastOrNull() != route) navigator.navigate(route)
}

/** The place sheet's reach outside the navigator, from the shell's controllers and chip hooks. */
internal fun ShellNavControllers.searchedPlaceCallbacks(hooks: ShellHomeChipHooks): SearchedPlaceCallbacks =
    SearchedPlaceCallbacks(onOpenWeather = ::openPlaceWeather, onBrowseTrailsAround = hooks.onBrowseTrailsAround)

internal fun MapPlaceSuggestion.toRoute(): SearchedPlaceRoute = SearchedPlaceRoute(
    title = title,
    subtitle = subtitle,
    latitude = coordinate.latitude,
    longitude = coordinate.longitude
)

/**
 * Opens a dropped pin's sheet at whatever height the sheet already has. Unlike a searched place,
 * the hiker is looking at the very spot they pressed, and raising the sheet could cover it.
 */
internal fun ShellNavControllers.dropPin(route: OpenHikesRoute, clearFocus: () -> Unit) {
    isSearchActive = false
    clearFocus()
    if (backStack.lastOrNull() != route) navigator.navigate(route)
}
