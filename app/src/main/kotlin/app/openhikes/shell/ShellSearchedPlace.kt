package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import app.openhikes.feature.map.SearchedPlaceActions
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter

/**
 * What a looked-up place's sheet offers. *Trails nearby* closes the place and lists the community
 * trails around it, which the map is already framing; it is left out where community trails are not.
 */
internal fun searchedPlaceActions(
    navigator: OpenHikesNavigator,
    chips: HomeChipsState,
    onOpenWeather: () -> Unit
): SearchedPlaceActions = SearchedPlaceActions(
    onClose = { navigator.pop() },
    onOpenWeather = onOpenWeather,
    onShowTrailsNearby = if (chips.showsCommunityChip) {
        {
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

internal fun MapPlaceSuggestion.toRoute(): SearchedPlaceRoute = SearchedPlaceRoute(
    title = title,
    subtitle = subtitle,
    latitude = coordinate.latitude,
    longitude = coordinate.longitude
)
