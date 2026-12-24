package app.openhikes.feature.map

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.round

/**
 * Where the list of search results stands. Results arrive in steps: saved hikes as the hiker types,
 * places and community trails once they are answered, all above the *Near Here* trails that may fill
 * the screen already. A lazy list holds on to the row it shows first, so left alone it would keep
 * out of sight whatever lands above that row, and the search would read as if nothing had matched.
 *
 * One rule places every row, the notice that the saved hikes could not be opened included:
 * - A new query, or a cleared one, asks for another list. That one is shown from its start, however
 *   far the last was scrolled.
 * - While the query stands, a list at its start stays at its start, and one the hiker has scrolled
 *   stays on the rows it shows.
 *
 * A row that a screen reader or a keyboard is on is the exception: rows landing above could push it
 * out of the list, and the focus with it. The list then keeps its first row, and what landed is found
 * by going back from there. While either is still at the search field, the list stays at its start as
 * for anybody else.
 *
 * Asking for the start cancels a scroll that begins in the very frame results are composed, also when
 * they land below the first row: only the list itself knows its new first row, and not before layout.
 *
 * Where the list stands is read only as new results are composed, never as it scrolls.
 */
internal class MapSearchResultsListState(val lazyListState: LazyListState, private val view: View, query: String) {
    private var shownQuery = query
    private var coordinates: LayoutCoordinates? = null
    private var hasInputFocus = false

    /** Goes on the list, so that its place on the screen is known, and whether a row has the input focus. */
    val modifier: Modifier = Modifier
        .onPlaced { coordinates = it }
        .onFocusChanged { hasInputFocus = it.hasFocus }

    /** Called after composition and before layout, while the list still stands where it did without the new rows. */
    fun onResultsComposed(query: String) {
        val isNewQuery = query != shownQuery
        shownQuery = query
        if (isNewQuery || (isAtStart() && !isFocusOnRow())) lazyListState.requestScrollToItem(0)
    }

    private fun isAtStart(): Boolean =
        lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0

    private fun isFocusOnRow(): Boolean = hasInputFocus || isScreenReaderOnRow()

    private fun isScreenReaderOnRow(): Boolean {
        val list = coordinates
        val manager = view.context.getSystemService(AccessibilityManager::class.java)
        if (list?.isAttached != true || manager?.isTouchExplorationEnabled != true) return false
        val focus = view.accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val focusBounds = Rect().also { focus?.getBoundsInScreen(it) }
        return focus != null && list.boundsOnScreen().contains(focusBounds.centerX(), focusBounds.centerY())
    }
}

private fun LayoutCoordinates.boundsOnScreen(): Rect {
    val start = positionOnScreen().round()
    return Rect(start.x, start.y, start.x + size.width, start.y + size.height)
}

/** The [MapSearchResultsListState] of a list that shows the results for [query]. */
@Composable
internal fun rememberMapSearchResultsListState(query: String): MapSearchResultsListState {
    val lazyListState = rememberLazyListState()
    val view = LocalView.current
    val state = remember(lazyListState, view) { MapSearchResultsListState(lazyListState, view, query) }
    SideEffect { state.onResultsComposed(query) }
    return state
}
