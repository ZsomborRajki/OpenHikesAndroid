package app.openhikes.core.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.HikeId

/**
 * App-owned Navigation 3 back stack wrapper enforcing duplicate-push prevention,
 * root preservation, sheet collapse coordination, and atomic removal of deleted hike routes.
 */
@Stable
class OpenHikesNavigator(
    val backStack: NavBackStack<NavKey>,
    private val onCollapseSheet: () -> Unit = {},
    private val onRevealMap: () -> Unit = {},
    /** Where the current detail entry can place chips above the map, or null in a side panel. */
    val hikeDetailMapActions: () -> HikeDetailMapActions? = { null }
) {
    val currentRoute: NavKey?
        get() = backStack.lastOrNull()

    val canPop: Boolean
        get() = backStack.size > 1

    /** The screen on top that [returnTo] handed Back, until it takes it ([onBackRequestTaken]). */
    var backRequestedOn: NavKey? by mutableStateOf(null)
        private set

    /**
     * Pushes [route] unless it is already the top entry on [backStack].
     */
    fun navigate(route: OpenHikesRoute) {
        if (backStack.lastOrNull() == route) return
        backRequestedOn = null
        backStack.add(route)
    }

    /**
     * Shows [route] as the one entry for what it is about: the entry already on [backStack] comes
     * back to the front, with the screens over it closed as Back would close them one after another,
     * and only a route that is not there is pushed.
     *
     * A screen that may ask before it closes ([AsksBeforeClosingRoute]) is handed Back instead, in
     * [backRequestedOn], with [route] left straight underneath. Closing it leads to [route] then,
     * and a hiker who answers its question by staying is one Back away from it, so the request is
     * neither forced on them nor lost.
     */
    fun returnTo(route: OpenHikesRoute) {
        val openAt = backStack.indexOfLast { it == route }
        if (openAt < 1) {
            navigate(route)
            return
        }
        for (index in backStack.lastIndex downTo openAt + 1) {
            if (backStack[index] !is AsksBeforeClosingRoute) backStack.removeAt(index)
        }
        backRequestedOn = currentRoute.takeIf { it != route }
    }

    /** The screen on top has taken the Back that [returnTo] handed it. */
    fun onBackRequestTaken() {
        backRequestedOn = null
    }

    /**
     * Replaces the current top destination above the root entry with [route], or pushes [route]
     * if currently at the root entry.
     */
    fun replaceTop(route: OpenHikesRoute) {
        if (backStack.size > 1) {
            backStack[backStack.lastIndex] = route
        } else if (backStack.lastOrNull() != route) {
            backStack.add(route)
        }
    }

    /**
     * Pops the top destination while always keeping the root entry intact.
     */
    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    /**
     * Pops every destination above the root entry.
     */
    fun popToRoot() {
        while (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    /**
     * Requests the bottom sheet (when in portrait/bottom-sheet layout) to collapse to peek.
     */
    fun collapseSheet() {
        onCollapseSheet()
    }

    /**
     * Closes [route], a screen over the whole window, onto the screen beneath once it has asked the
     * map to show something there, and lowers a fully expanded bottom sheet to half height so that
     * is in sight above it. A lower sheet and the side panel stay as they are. A [route] already
     * closed, by a back gesture meanwhile, is not closed again.
     */
    fun closeOntoMap(route: FullWindowRoute) {
        if (currentRoute == route) pop()
        onRevealMap()
    }

    /**
     * Atomically removes all pushed entries associated with [hikeId].
     */
    fun removeRoutesForHike(hikeId: HikeId) {
        removeRoutesMatching { route ->
            route is HikeScopedRoute && route.hikeId == hikeId
        }
    }

    /**
     * Atomically removes all pushed entries matching [predicate], never removing the root entry.
     */
    fun removeRoutesMatching(predicate: (NavKey) -> Boolean) {
        for (index in backStack.lastIndex downTo 1) {
            if (predicate(backStack[index])) {
                backStack.removeAt(index)
            }
        }
    }
}
