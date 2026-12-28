package app.openhikes.core.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey

// This belongs to each NavEntry subtree, including handlers in nested content. Only the handler
// reads the current route, so navigating does not recompose the entire screen.
@Suppress("ComposeCompositionLocalUsage")
private val LocalIsTopRoute = compositionLocalOf<() -> Boolean> { { true } }

// Even a callback from the previous frame must belong to a still-current return.
@Suppress("ComposeCompositionLocalUsage")
internal val LocalBackRequestActive = compositionLocalOf<() -> Boolean> { { true } }

/**
 * Give each entry the identity of the route that owns its Back handlers. During a crossfade the
 * outgoing and incoming screens are both STARTED, even though only one can answer Back.
 */
fun ((NavKey) -> NavEntry<NavKey>).withRouteBackHandlers(navigator: OpenHikesNavigator): (NavKey) -> NavEntry<NavKey> =
    { route ->
        val entry = this(route)
        NavEntry(key = route, contentKey = entry.contentKey, metadata = entry.metadata) {
            CompositionLocalProvider(
                LocalIsTopRoute provides { navigator.currentRoute == route },
                LocalBackRequestActive provides { navigator.backRequestedOn == route }
            ) {
                entry.Content()
            }
        }
    }

/** A screen's own Back action, suspended while another route covers it. */
@Composable
fun RouteBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    BackHandler(enabled = enabled && LocalIsTopRoute.current(), onBack = onBack)
}
