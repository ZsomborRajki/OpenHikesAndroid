package app.openhikes.core.ui.components

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos

private const val MAX_REVEAL_STEPS = 3

/**
 * The row the hiker last moved and the place it is on its way to, until the list shows it there. A
 * plain holder, not state: writing it at the tap must not recompose the list, which the move itself
 * is about to do.
 */
private class MovedRow {
    var rowId: String? = null
        private set
    private var target = 0

    fun move(rowIds: List<String>, rowId: String, offset: Int) {
        val from = if (rowId == this.rowId) target else rowIds.indexOf(rowId)
        val to = from + offset
        if (from < 0 || to !in rowIds.indices) return
        this.rowId = rowId
        target = to
    }

    /** Where the moved row is in [rowIds], or null when there is none, forgetting one that has arrived. */
    fun locate(rowIds: List<String>): Int? {
        val index = rowIds.indexOf(rowId ?: return null)
        if (index < 0 || index == target) forget()
        return index.takeIf { it >= 0 }
    }

    fun forget() {
        rowId = null
    }
}

/** A hand-ordered list's scroll state, and its rows' moves, which keep the row moved in sight. */
class ReorderListState internal constructor(
    val listState: LazyListState,
    /**
     * Moves a row by an offset, noting it so the list can follow it. One function for as long as
     * this state lasts: every row's moves hold it, so a new one would run them all.
     */
    val onMoveRow: (rowId: String, offset: Int) -> Unit
)

/**
 * The state of a lazy list whose rows, keyed by [rowIds] in the order shown, the hiker can move with
 * [onMoveRow] while [isReordering]. Other items may stand around the rows, but none between them.
 *
 * A lazy list keeps its first visible item where it is when rows change places, so on its own a row
 * moved up past the top of the viewport, the one that takes the place of a top row moved down, or a
 * row moved down past the bottom leaves the screen (and its TalkBack focus with it) while the hiker
 * is still moving it. This keeps the list where it is for a move instead, and scrolls it only as far
 * as shows the moved row whole. The new order may come later than the tap, and after that of an
 * earlier move. A change no move asked for never scrolls the list.
 */
@Composable
fun rememberReorderListState(
    rowIds: List<String>,
    isReordering: Boolean,
    onMoveRow: (rowId: String, offset: Int) -> Unit,
    listState: LazyListState = rememberLazyListState()
): ReorderListState {
    val movedRow = remember { MovedRow() }
    val latestRowIds = rememberUpdatedState(rowIds)
    // A move that never came (it could not be saved) must not scroll a later change.
    LaunchedEffect(isReordering) {
        if (!isReordering) movedRow.forget()
    }
    // Before the new order is laid out, which is when the list would follow its first visible item.
    DisposableEffect(rowIds) {
        if (movedRow.rowId != null) {
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        onDispose {}
    }
    LaunchedEffect(rowIds) {
        val rowId = movedRow.rowId ?: return@LaunchedEffect
        val rowIndex = movedRow.locate(rowIds) ?: return@LaunchedEffect
        repeat(MAX_REVEAL_STEPS) {
            // Measured against the frame that lays the new order out, not the one before it.
            withFrameNanos {}
            if (!listState.revealStep(rowId, rowIndex, rowIds)) return@LaunchedEffect
        }
    }
    return remember(listState, movedRow, onMoveRow) {
        ReorderListState(listState) { rowId, offset ->
            movedRow.move(latestRowIds.value, rowId, offset)
            onMoveRow(rowId, offset)
        }
    }
}

/**
 * One step towards showing [rowId] whole, returning whether it scrolled. A row that is laid out is
 * scrolled just far enough to show it; one moved past the first row laid out is brought to the top,
 * and one moved past the last is scrolled towards by a row's height, then aligned.
 */
private suspend fun LazyListState.revealStep(rowId: String, rowIndex: Int, rowIds: List<String>): Boolean {
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    val item = visible.firstOrNull { it.key == rowId }
    // Not laid out: its lazy index is its place in [rowIds] plus the items above the rows, which
    // any row that is laid out tells.
    val laidOutRow = if (item != null) {
        null
    } else {
        visible.firstNotNullOfOrNull { laidOut ->
            val index = rowIds.indexOfFirst { it == laidOut.key }
            if (index >= 0) laidOut to index else null
        }
    }
    val delta = when {
        item == null -> 0
        item.offset < info.viewportStartOffset -> item.offset - info.viewportStartOffset
        item.offset + item.size > info.viewportEndOffset -> minOf(
            item.offset + item.size - info.viewportEndOffset,
            item.offset - info.viewportStartOffset
        )
        else -> 0
    }
    val target = laidOutRow?.let { (laidOut, index) -> laidOut.index - index + rowIndex }
    when {
        delta != 0 -> animateScrollBy(delta.toFloat())
        laidOutRow == null || target == null -> Unit
        target < visible.first().index -> animateScrollToItem(target)
        else -> animateScrollBy((laidOutRow.first.size + info.mainAxisItemSpacing).toFloat())
    }
    return delta != 0 || target != null
}
