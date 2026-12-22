package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.map.MapFocus
import app.openhikes.core.map.MapFocusGate

/**
 * Tells [gate] what the hiker has in front of them whenever that changes: the back stack, Search,
 * and community trails on the home sheet. Sheet height, the camera and the layout stay out, so
 * panning, raising the sheet or turning the phone changes nothing; see [MapFocus].
 *
 * A change is told once it is drawn, and the gate can also ask at any moment between
 * ([MapFocusGate.follow]). Both read the same live state, [currentSearchQuery] included, which is
 * ahead of [searchQueryState] by up to a frame: a report never takes the gate back to an older one.
 *
 * Search counts only once it holds a query. An empty search field can take focus without the
 * hiker: with a keyboard attached, Android focuses the first field of a window that regains focus,
 * which is the side panel's docked field after a rotation, a closed dialog or a trip to another
 * app, and a change of layout hands an empty search from one field to the other without keeping it
 * open. Typing is always the hiker's, and an empty search holds nothing an import could take from
 * them.
 */
@Composable
internal fun ReportMapFocusEffect(
    controllers: ShellNavControllers,
    searchQueryState: State<String>,
    currentSearchQuery: () -> String,
    gate: MapFocusGate
) {
    val latestSearchQuery by rememberUpdatedState(currentSearchQuery)
    val current: () -> MapFocus = remember(controllers) {
        { controllers.mapFocus(hasQuery = latestSearchQuery().isNotBlank()) }
    }
    DisposableEffect(gate, current) {
        gate.follow(current)
        onDispose { gate.unfollow(current) }
    }
    val hasQuery by remember(searchQueryState) { derivedStateOf { searchQueryState.value.isNotBlank() } }
    LaunchedEffect(gate, current, controllers.mapFocus(hasQuery)) {
        gate.observe(current())
    }
}

private fun ShellNavControllers.mapFocus(hasQuery: Boolean) = MapFocus(
    screens = backStack.toList(),
    isSearching = isSearchActive && hasQuery,
    isBrowsingCommunity = isCommunitySelected
)
