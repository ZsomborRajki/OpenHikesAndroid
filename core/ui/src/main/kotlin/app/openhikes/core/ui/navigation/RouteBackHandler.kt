package app.openhikes.core.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey

// This belongs to each NavEntry subtree, including handlers in nested content. Only the handler
// reads the current route, so navigating does not recompose the entire screen.
private data class RouteOwner(val navigator: OpenHikesNavigator, val route: NavKey) {
    val isTop: Boolean get() = navigator.currentRoute == route
}

@Suppress("ComposeCompositionLocalUsage")
private val LocalRouteOwner = compositionLocalOf<RouteOwner?> { null }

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
                LocalRouteOwner provides RouteOwner(navigator, route),
                LocalBackRequestActive provides { navigator.backRequestedOn == route }
            ) {
                entry.Content()
            }
        }
    }

/** A screen's own Back action, suspended while another route covers it. */
@Composable
fun RouteBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    BackHandler(enabled = enabled && LocalRouteOwner.current?.isTop != false, onBack = onBack)
}

internal class BackCommit(val route: NavKey, val commit: () -> Unit)

/**
 * Let NavDisplay preview and cancel a swipe normally, but check live state on commit. An edit
 * can arrive before the next frame enables the screen's own [RouteBackHandler].
 */
@Composable
fun RouteBackCommitEffect(onBack: () -> Unit) {
    val owner = LocalRouteOwner.current ?: return
    if (!owner.isTop) return
    val currentBack by rememberUpdatedState(onBack)
    DisposableEffect(owner) {
        val registration = BackCommit(owner.route) { currentBack() }
        owner.navigator.backCommit = registration
        onDispose {
            if (owner.navigator.backCommit === registration) owner.navigator.backCommit = null
        }
    }
}

/** NavDisplay's committed Back only. A previewed or outgoing entry cannot answer for the top. */
fun OpenHikesNavigator.commitBack() {
    val handler = backCommit
    if (handler != null && handler.route == currentRoute) handler.commit() else pop()
}
