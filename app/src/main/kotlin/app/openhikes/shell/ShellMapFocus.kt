package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.map.MapFocus

/**
 * Tells [onMapFocusChanged] what the hiker has in front of them whenever that changes: the back
 * stack, Search, and community trails on the home sheet. Sheet height, the camera and the layout
 * stay out, so panning, raising the sheet or turning the phone changes nothing; see [MapFocus].
 *
 * Search counts only once it holds a query ([searchQueryState]). An empty search field can take
 * focus without the hiker: with a keyboard attached, Android focuses the first field of a window
 * that regains focus, which is the side panel's docked field after a rotation, a closed dialog or a
 * trip to another app, and a change of layout hands an empty search from one field to the other
 * without keeping it open. Typing is always the hiker's, and an empty search holds nothing an
 * import could take from them.
 */
@Composable
internal fun ReportMapFocusEffect(
    controllers: ShellNavControllers,
    searchQueryState: State<String>,
    onMapFocusChanged: (MapFocus) -> Unit
) {
    val currentOnMapFocusChanged by rememberUpdatedState(onMapFocusChanged)
    val hasQuery by remember(searchQueryState) { derivedStateOf { searchQueryState.value.isNotBlank() } }
    val focus = MapFocus(
        screens = controllers.backStack.toList(),
        isSearching = controllers.isSearchActive && hasQuery,
        isBrowsingCommunity = controllers.isCommunitySelected
    )
    LaunchedEffect(focus) {
        currentOnMapFocusChanged(focus)
    }
}
