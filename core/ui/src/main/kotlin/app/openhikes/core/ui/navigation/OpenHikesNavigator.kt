package app.openhikes.core.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherSubject

/**
 * App-owned Navigation 3 back stack wrapper enforcing duplicate-push prevention,
 * root preservation, sheet collapse coordination, and atomic removal of deleted hike routes.
 */
@Stable
class OpenHikesNavigator(
    val backStack: NavBackStack<NavKey>,
    private val onCollapseSheet: () -> Unit = {},
    private val onRevealMap: () -> Unit = {},
    /** Show both the current sheet and the map, including when a picker is already open underneath. */
    val openMapSheet: () -> Unit = {},
    private val onShowForecast: (forecast: OpenHikesRoute) -> Unit = {},
    /** Where the current detail entry can place chips above the map, or null in a side panel. */
    val hikeDetailMapActions: () -> HikeDetailMapActions? = { null },
    /**
     * The shell's weather chip, for a sheet's header. `about` is the trail or place the screen shows,
     * or null on a screen about the hiker themselves; the chip never shows another place's weather
     * under a trail's name. A tap hands over the forecast to open, for [openForecast]. Nothing is
     * drawn while the app has no weather at all.
     */
    val weatherChip: @Composable (about: WeatherSubject?, onOpenForecast: (OpenHikesRoute) -> Unit) -> Unit =
        { _, _ -> },
    /**
     * How many entries a [returnTo] that closes the screens over its own leaves on [backStack], or 0
     * once that is over. The shell saves it beside the stack, so a request a screen is holding
     * survives the activity being recreated.
     */
    returnDepthState: MutableIntState = mutableIntStateOf(0)
) {
    private var savedReturnDepth by returnDepthState

    internal var backCommit: BackCommit? = null

    /** Valid only for one outside request. A form can hold the request until its target changes. */
    interface ReturnGuard {
        fun isCurrent(): Boolean

        fun finish(reached: Boolean)
    }

    // Only ordinary returns save a bare depth. A guarded request is saved by its owner, which
    // must revalidate it against the restored stack before it can ask any form to close.
    var returnGuard by mutableStateOf<ReturnGuard?>(null)
        private set
    private var guardedDepth by mutableIntStateOf(0)
    private var returnDepth: Int
        get() = returnGuard?.let { if (it.isCurrent()) guardedDepth else 0 } ?: savedReturnDepth
        set(value) {
            if (value == 0) finishGuard(reached = false)
            if (returnGuard == null) savedReturnDepth = value else guardedDepth = value
        }

    /** Withdraw only this request, even when a newer one has arrived in the meantime. */
    fun cancelReturn(guard: ReturnGuard) {
        if (returnGuard === guard) returnDepth = 0
    }

    private fun finishGuard(reached: Boolean) {
        val guard = returnGuard ?: return
        returnGuard = null
        guardedDepth = 0
        guard.finish(reached && guard.isCurrent())
    }

    val currentRoute: NavKey?
        get() = backStack.lastOrNull()

    val canPop: Boolean
        get() = backStack.size > 1

    /** The screen on top that [returnTo] hands Back, until it closes or takes it ([onBackRequestTaken]). */
    val backRequestedOn: NavKey?
        get() = currentRoute.takeIf { returnDepth in 1..<backStack.size }

    /**
     * The screen on top that [returnTo] brought back from under others, until it takes note of that
     * ([onBackRequestTaken]). One the hiker's own Back led to is not: nobody asked for it.
     */
    val returnedTo: NavKey?
        get() = currentRoute.takeIf { returnDepth == backStack.size }

    /** A selection made before the detail has a ViewModel must also end before the next frame. */
    var onStackChanged: (() -> Unit)? = null

    /**
     * Pushes [route] unless it is already the top entry on [backStack].
     */
    fun navigate(route: OpenHikesRoute) {
        if (backStack.lastOrNull() == route) return
        returnDepth = 0
        backStack.add(route)
        onStackChanged?.invoke()
    }

    /**
     * Shows [route] as the one entry for what it is about: the entry already on [backStack] comes
     * back to the front, with the screens over it closed as Back would close them one after another,
     * and only a route that is not there is pushed. Older entries for the same [route] go.
     *
     * A screen that may hold Back ([HoldsBackRoute]) is handed it instead, in [backRequestedOn],
     * with [route] left underneath. Closing it leads to [route] then, and a hiker who answers its
     * question by staying is one Back away from it, so the request is neither forced on them nor
     * lost. A request tied to a particular session can supply a [guard]. If it becomes
     * invalid while a form asks, closing the form is an ordinary Back from then on.
     */
    fun returnTo(route: OpenHikesRoute, guard: ReturnGuard? = null) {
        if (guard?.isCurrent() == false) {
            guard.finish(reached = false)
            return
        }
        returnDepth = 0
        val newest = backStack.indexOfLast { it == route }
        if (newest < 1) {
            navigate(route)
            guard?.finish(reached = true)
            return
        }
        val isCovered = newest < backStack.lastIndex
        for (index in backStack.lastIndex downTo 1) {
            val key = backStack[index]
            val closes = if (index > newest) key !is HoldsBackRoute else index < newest && key == route
            if (closes) backStack.removeAt(index)
        }
        onStackChanged?.invoke()
        if (isCovered && guard == null) {
            returnDepth = backStack.indexOf(route) + 1
        } else if (currentRoute == route) {
            guard?.finish(reached = true)
        } else {
            returnGuard = guard
            guardedDepth = backStack.indexOf(route) + 1
        }
    }

    /**
     * Shows [next] over [route], as a walk's summary over its hike, with [route] found or pushed as
     * [returnTo] does. A screen that is handed Back stays over both, so closing it leads to [next].
     */
    fun returnTo(route: OpenHikesRoute, next: OpenHikesRoute) {
        returnTo(route)
        if (backRequestedOn == null) {
            navigate(next)
        } else {
            backStack.add(returnDepth, next)
            onStackChanged?.invoke()
            returnDepth += 1
        }
    }

    /**
     * The [returnTo] that [screen] was told of is over: one it was handed Back for, because it stays
     * open or asks first, or one that led to it. A [screen] that has closed instead ends nothing: the
     * request has gone on to the one beneath, which may have to be handed Back too.
     */
    fun onBackRequestTaken(screen: OpenHikesRoute) {
        if (currentRoute == screen) returnDepth = 0
    }

    /**
     * Replaces the current top destination above the root entry with [route], or pushes [route]
     * if currently at the root entry. If [route] is immediately underneath, reveal that entry
     * with its state intact. A screen that held up a [returnTo] gives way to that request first.
     */
    fun replaceTop(route: OpenHikesRoute) {
        if (backRequestedOn != null || backStack.getOrNull(backStack.lastIndex - 1) == route) {
            pop()
        } else if (backStack.size > 1) {
            returnDepth = 0
            backStack[backStack.lastIndex] = route
        } else if (backStack.lastOrNull() != route) {
            backStack.add(route)
        }
        onStackChanged?.invoke()
    }

    /**
     * Opens [route] in the place of [screen], which is done and may be covered by now: a screen asked
     * for meanwhile stays in front, with [route] under it unless that is what was asked for. A
     * [returnTo] that [screen] held up goes first, as in [replaceTop].
     */
    fun replace(screen: OpenHikesRoute, route: OpenHikesRoute) {
        val index = backStack.lastIndexOf(screen)
        if (index < 1) return
        val givesWay = returnDepth in 1..index || backStack.lastIndexOf(route) > index
        if (givesWay) removeEntry(index) else backStack[index] = route
        onStackChanged?.invoke()
    }

    /**
     * Pops the top destination while always keeping the root entry intact.
     */
    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        removeEntry(backStack.lastIndex)
        onStackChanged?.invoke()
        return true
    }

    /**
     * Requests the bottom sheet (when in portrait/bottom-sheet layout) to collapse to peek.
     */
    fun collapseSheet() {
        onCollapseSheet()
    }

    /**
     * Opens [forecast] ([WeatherDetailRoute] or a [PlaceWeatherRoute]) over the current screen, with
     * the bottom sheet at half height.
     */
    fun openForecast(forecast: OpenHikesRoute) {
        if (currentRoute == forecast) return
        removeRoutesMatching { it == forecast }
        onShowForecast(forecast)
        navigate(forecast)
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
                removeEntry(index)
            }
        }
        onStackChanged?.invoke()
    }

    /**
     * Takes the entry at [index] off. A [returnTo] under way keeps to its screen when one below that
     * goes, and is over when the screen itself does.
     */
    private fun removeEntry(index: Int) {
        if (returnGuard?.isCurrent() == false) finishGuard(reached = false)
        backStack.removeAt(index)
        if (index == returnDepth - 1) {
            returnDepth = 0
        } else if (index < returnDepth) {
            returnDepth -= 1
        }
        if (returnGuard != null && guardedDepth == backStack.size) finishGuard(reached = true)
    }
}
