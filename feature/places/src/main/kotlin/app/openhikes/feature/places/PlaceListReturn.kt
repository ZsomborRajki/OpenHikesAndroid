package app.openhikes.feature.places

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import app.openhikes.core.ui.components.FocusReturn
import app.openhikes.core.ui.components.FocusReturnKey
import app.openhikes.core.ui.components.rememberFocusReturnKey
import app.openhikes.core.ui.components.rememberRowFocusReturn

/**
 * The hiker's place in a list of places while the card of one of them takes the list's place:
 * *Places Around Trail* and *Places Nearby* show one or the other, so the list and its rows leave
 * composition under the card. Remembered above that choice, it gives the list back as it was left.
 *
 * [listState] puts back how far the list was scrolled. The same rows are there only as long as the
 * list is the same, and it can change under the card: a search is answered, or the window turns. So
 * the row that was opened is also brought back into view when it is no longer there, and has focus
 * again if it had it ([FocusReturn]). A place no longer listed as the list comes back leaves the
 * list where it stood and is forgotten, so finding it again later never pulls the list to it.
 */
@Stable
internal class PlaceListReturn(
    val listState: LazyListState,
    private val openedRow: MutableState<String?>,
    val focusedRow: FocusReturnKey
) {
    fun opening(placeId: String) {
        openedRow.value = placeId
    }

    /** Whether the list comes back to the row of [placeId], which is asked once. */
    fun takeReturnTo(placeId: String): Boolean {
        if (openedRow.value != placeId) return false
        openedRow.value = null
        return true
    }

    /**
     * The list is shown, with the row of a place in the item [itemOf] answers, or in none. A row
     * that is composed takes the return itself; one in an item out of sight needs that item first.
     */
    suspend fun onListShown(itemOf: (String) -> Int?) {
        val item = openedRow.value?.let(itemOf)
        if (item == null) {
            openedRow.value = null
            focusedRow.clear()
            return
        }
        withFrameNanos {}
        if (openedRow.value != null) listState.scrollToItem(item)
    }
}

@Composable
internal fun rememberPlaceListReturn(): PlaceListReturn {
    val listState = rememberLazyListState()
    val openedRow = rememberSaveable { mutableStateOf<String?>(null) }
    val focusedRow = rememberFocusReturnKey()
    return remember(listState, openedRow, focusedRow) { PlaceListReturn(listState, openedRow, focusedRow) }
}

/**
 * One row's part in a [PlaceListReturn]. Put [modifier] before the row's clickable, and call
 * [opening] from its click.
 */
@Stable
internal class PlaceRowReturn(
    private val placeId: String,
    private val listReturn: PlaceListReturn,
    private val focusReturn: FocusReturn
) {
    private val viewport = BringIntoViewRequester()

    val modifier: Modifier = Modifier.bringIntoViewRequester(viewport).then(focusReturn.modifier)

    fun opening() {
        listReturn.opening(placeId)
        focusReturn.opening()
    }

    suspend fun onRowShown() {
        if (listReturn.takeReturnTo(placeId)) viewport.bringIntoView()
    }
}

@Composable
internal fun rememberPlaceRowReturn(placeId: String, listReturn: PlaceListReturn): PlaceRowReturn {
    val focusReturn = rememberRowFocusReturn(key = placeId, opened = listReturn.focusedRow)
    val rowReturn = remember(placeId, listReturn, focusReturn) { PlaceRowReturn(placeId, listReturn, focusReturn) }
    LaunchedEffect(rowReturn) { rowReturn.onRowShown() }
    return rowReturn
}
