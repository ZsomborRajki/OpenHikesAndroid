package app.openhikes.feature.places

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import app.openhikes.core.model.TrailPlaceAroundEntry
import app.openhikes.core.ui.components.FocusReturn
import app.openhikes.core.ui.components.FocusReturnKey
import app.openhikes.core.ui.components.RowFocusReturnList
import app.openhikes.core.ui.components.rememberFocusReturnKey
import app.openhikes.core.ui.components.rememberRowFocusReturn
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The hiker's place in a list of places while the card of one of them takes the list's place:
 * *Places Around Trail* and *Places Nearby* show one or the other, so the list and its rows leave
 * composition under the card. Remembered above that choice, it gives the list back with the row that
 * was opened where it stood, and with focus if it had it ([FocusReturn]).
 *
 * The list can change under the card: a search is answered, the place is added, or the window turns.
 * So the list is scrolled to the row and not to where the list stood, the least it takes to have all
 * of the row in view. That is done as the list is laid out for the first time, before it is drawn
 * and before TalkBack learns what is on it, so that the row only has to be given focus. Focus itself
 * must find nothing to scroll: that would be passed on to the sheet the list is in, as if the hiker
 * had scrolled, and raise it.
 *
 * Without a row to come back to, [listState] leaves the list where it stood: a place opened from the
 * map, or one no longer listed. The latter is forgotten, so finding it again later never pulls the
 * list to it.
 *
 * Rows go by [TrailPlaceAroundEntry.rowKey].
 */
@Stable
internal class PlaceListReturn(
    val listState: LazyListState,
    private val openedRow: MutableState<String?>,
    private val openedRowTop: MutableIntState,
    val focusedRow: FocusReturnKey,
    private val scope: CoroutineScope
) {
    private var list: LayoutCoordinates? = null

    /** The row the list is coming back to, until it stands where it should, and that row once placed. */
    private var returningTo: String? = null
    private var returningRow: LayoutCoordinates? = null

    /** Put on the list itself. */
    val modifier: Modifier = Modifier.onGloballyPositioned { coordinates ->
        list = coordinates
        putRowBack(coordinates)
    }

    fun opening(rowKey: String, row: LayoutCoordinates?) {
        openedRow.value = rowKey
        openedRowTop.intValue = row?.let { list?.topOf(it) } ?: 0
    }

    /**
     * The list is composed again and not laid out yet, with the row of a key in the item [itemOf]
     * answers, or in none. Bringing that item to the top has the row laid out, wherever it is now.
     */
    fun onListShown(itemOf: (rowKey: String) -> Int?) {
        val item = openedRow.value?.let(itemOf)
        if (item == null) {
            focusedRow.clear()
        } else {
            returningTo = openedRow.value
            listState.requestScrollToItem(item)
        }
        openedRow.value = null
    }

    fun onListHidden() {
        list = null
        returningTo = null
        returningRow = null
    }

    fun onRowPlaced(rowKey: String, row: LayoutCoordinates) {
        if (rowKey == returningTo) returningRow = row
    }

    private fun putRowBack(list: LayoutCoordinates) {
        val row = returningRow?.takeIf { it.isAttached && list.size.height > 0 } ?: return
        returningTo = null
        returningRow = null
        val lowestTop = (list.size.height - row.size.height).coerceAtLeast(0)
        val distance = list.topOf(row) - openedRowTop.intValue.coerceIn(0, lowestTop)
        if (distance == 0) return
        // Undispatched, it lays the list out again before this returns, and so before it is drawn.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            listState.scrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset + distance)
        }
    }
}

private fun LayoutCoordinates.topOf(row: LayoutCoordinates): Int = localPositionOf(row).y.roundToInt()

@Composable
internal fun rememberPlaceListReturn(): PlaceListReturn {
    val listState = rememberLazyListState()
    val openedRow = rememberSaveable { mutableStateOf<String?>(null) }
    val openedRowTop = rememberSaveable { mutableIntStateOf(0) }
    val focusedRow = rememberFocusReturnKey()
    val scope = rememberCoroutineScope()
    return remember(listState, openedRow, openedRowTop, focusedRow, scope) {
        PlaceListReturn(listState, openedRow, openedRowTop, focusedRow, scope)
    }
}

/**
 * Shows the list of places that [listReturn] gives back, with the row of a key in the item [itemOf]
 * answers, or in none.
 */
@Composable
internal fun ReturningPlaceList(
    listReturn: PlaceListReturn,
    itemOf: (rowKey: String) -> Int?,
    list: @Composable () -> Unit
) {
    DisposableEffect(listReturn) {
        listReturn.onListShown(itemOf)
        onDispose { listReturn.onListHidden() }
    }
    RowFocusReturnList(opened = listReturn.focusedRow, content = list)
}

/**
 * One row's part in a [PlaceListReturn]. Put [modifier] before the row's clickable, and call
 * [opening] from its click.
 */
@Stable
internal class PlaceRowReturn(
    private val rowKey: String,
    private val listReturn: PlaceListReturn,
    private val focusReturn: FocusReturn
) {
    private var row: LayoutCoordinates? = null

    val modifier: Modifier = Modifier
        .onPlaced { coordinates ->
            row = coordinates
            listReturn.onRowPlaced(rowKey, coordinates)
        }
        .then(focusReturn.modifier)

    fun opening() {
        listReturn.opening(rowKey, row?.takeIf { it.isAttached })
        focusReturn.opening()
    }
}

@Composable
internal fun rememberPlaceRowReturn(rowKey: String, listReturn: PlaceListReturn): PlaceRowReturn {
    val focusReturn = rememberRowFocusReturn(key = rowKey, opened = listReturn.focusedRow)
    return remember(rowKey, listReturn, focusReturn) { PlaceRowReturn(rowKey, listReturn, focusReturn) }
}
