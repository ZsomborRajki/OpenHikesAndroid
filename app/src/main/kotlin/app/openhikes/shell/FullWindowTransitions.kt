package app.openhikes.shell

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.defaultPopTransitionSpec
import androidx.navigation3.ui.defaultPredictivePopTransitionSpec
import androidx.navigation3.ui.defaultTransitionSpec

/** Entry metadata naming the route of an entry the shell draws over the whole window in some layout. */
private const val FULL_WINDOW_ROUTE = "openhikes.fullWindowRoute"

/**
 * Names the routes drawn over the whole window in some layout (see [fillsWindow]) on their entries, so
 * [FullWindowTransitions] can tell them from the sheet's screens. Not whether they fill it now: the
 * navigation display keeps an entry for as long as the back stack stays, through a change of layout.
 */
internal fun ((NavKey) -> NavEntry<NavKey>).markingFullWindowEntries(): (NavKey) -> NavEntry<NavKey> = { key ->
    val entry = this(key)
    if (ShellLayout.entries.any { key.fillsWindow(it) }) {
        NavEntry(key = key, contentKey = entry.contentKey, metadata = entry.metadata + (FULL_WINDOW_ROUTE to key)) {
            entry.Content()
        }
    } else {
        entry
    }
}

/** Whether this entry, once marked by [markingFullWindowEntries], takes the whole window in [shellLayout]. */
internal fun NavEntry<NavKey>.fillsWindow(shellLayout: ShellLayout): Boolean =
    metadata[FULL_WINDOW_ROUTE].fillsWindow(shellLayout)

/**
 * Transitions of the one `NavDisplay` the shell moves out of the sheet or side panel into the
 * whole window while a route that fills it is on top, and back again.
 *
 * Between two screens in the same place the usual crossfade plays. Across that edge it would draw
 * the screen beneath over the whole window for a moment, or squeeze the full-window screen into
 * the sheet, so the screen being left goes at once: a full-window screen fades in over the map,
 * and closing one cuts straight back to the sheet. The full-window screen plays its own way out,
 * as the photo viewer does when dragged down or followed by the back gesture, and [SettingsWindow]
 * for the latter.
 *
 * [shellLayout] is asked as each transition begins, because Settings fills the window in one layout only.
 */
internal class FullWindowTransitions(private val shellLayout: () -> ShellLayout) {
    private val defaultPush = defaultTransitionSpec<NavKey>()
    private val defaultPop = defaultPopTransitionSpec<NavKey>()
    private val defaultPredictivePop = defaultPredictivePopTransitionSpec<NavKey>()

    val push: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
        when {
            !crossesWindowEdge() -> defaultPush()
            targetState.fillsWindow() -> fadeIn() togetherWith fadeOut(animationSpec = snap())
            else -> cut()
        }
    }

    val pop: AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform = {
        if (crossesWindowEdge()) cut() else defaultPop()
    }

    val predictivePop: AnimatedContentTransitionScope<Scene<NavKey>>.(Int) -> ContentTransform = { swipeEdge ->
        if (crossesWindowEdge()) cut() else defaultPredictivePop(swipeEdge)
    }

    private fun AnimatedContentTransitionScope<Scene<NavKey>>.crossesWindowEdge(): Boolean =
        initialState.fillsWindow() != targetState.fillsWindow()

    private fun Scene<NavKey>.fillsWindow(): Boolean = entries.lastOrNull()?.fillsWindow(shellLayout()) == true

    private fun cut(): ContentTransform = EnterTransition.None togetherWith ExitTransition.None
}
