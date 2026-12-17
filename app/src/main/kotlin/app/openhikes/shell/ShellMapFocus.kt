package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.map.MapFocus

/**
 * Tells [onMapFocusChanged] what the hiker has in front of them whenever that changes: the back
 * stack, Search, and community trails on the home sheet. Sheet height, the camera and the layout
 * stay out, so panning, raising the sheet or turning the phone changes nothing; see [MapFocus].
 */
@Composable
internal fun ReportMapFocusEffect(controllers: ShellNavControllers, onMapFocusChanged: (MapFocus) -> Unit) {
    val currentOnMapFocusChanged by rememberUpdatedState(onMapFocusChanged)
    val focus = MapFocus(
        screens = controllers.backStack.toList(),
        isSearching = controllers.isSearchActive,
        isBrowsingCommunity = controllers.isCommunitySelected
    )
    LaunchedEffect(focus) {
        currentOnMapFocusChanged(focus)
    }
}
