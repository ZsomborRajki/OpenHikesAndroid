package app.openhikes.feature.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DoneButtonMinHeight = 48.dp
private const val MAX_REVEAL_STEPS = 3

/** How the nearby rows can be moved right now, handed to each row as one value. */
internal class RowReorder(
    val isReordering: Boolean,
    val canReorder: Boolean,
    val onEnterReorderMode: () -> Unit,
    val onMoveListing: (listingId: String, offset: Int) -> Unit
)

internal enum class HeaderReorderControl {
    NONE,
    REORDER,
    DONE;

    companion object {
        fun of(isReordering: Boolean, canReorder: Boolean): HeaderReorderControl = when {
            isReordering -> DONE
            canReorder -> REORDER
            else -> NONE
        }
    }
}

/**
 * The ways out of reorder mode besides *Done*: Back, and typing a title search, whose matches are
 * listed as found and cannot be moved.
 */
@Composable
internal fun ReorderModeExits(isReordering: Boolean, isFiltering: Boolean, onExit: () -> Unit) {
    BackHandler(enabled = isReordering && !isFiltering, onBack = onExit)
    LaunchedEffect(isFiltering) {
        if (isFiltering && isReordering) onExit()
    }
}

/** *Reorder List* at the end of the list's header, or *Done* while the move controls are out. */
@Composable
internal fun HeaderReorderAction(
    control: HeaderReorderControl,
    onEnterReorderMode: () -> Unit,
    onExitReorderMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (control) {
        HeaderReorderControl.REORDER -> IconButton(
            onClick = onEnterReorderMode,
            modifier = modifier.testTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.SwapVert),
                contentDescription = stringResource(R.string.community_reorder_action)
            )
        }
        HeaderReorderControl.DONE -> Button(
            onClick = onExitReorderMode,
            modifier = modifier
                .defaultMinSize(minHeight = DoneButtonMinHeight)
                .testTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Check),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.community_reorder_done))
        }
        HeaderReorderControl.NONE -> Unit
    }
}

/**
 * The row the hiker last moved, until the list shows it in its new place. A plain holder, not
 * state: writing it at the tap must not recompose the list, which the move itself is about to do.
 */
internal class MovedRow {
    var listingId: String? = null
}

/** The nearby list's scroll state, and the row a move must keep in sight ([KeepMovedRowInView]). */
internal class ReorderListState(
    val listState: LazyListState,
    movedRow: MovedRow,
    onMoveListing: (listingId: String, offset: Int) -> Unit
) {
    /**
     * `onMoveListing`, noting the row it moves so the list can follow it. One function for as long
     * as this state lasts: every row's moves hold it, so a new one would run them all.
     */
    val onMoveRow: (listingId: String, offset: Int) -> Unit = { listingId, offset ->
        movedRow.listingId = listingId
        onMoveListing(listingId, offset)
    }
}

@Composable
internal fun rememberReorderListState(
    listings: List<CommunityListing>,
    isReordering: Boolean,
    onMoveListing: (listingId: String, offset: Int) -> Unit
): ReorderListState {
    val listState = rememberLazyListState()
    val movedRow = remember { MovedRow() }
    KeepMovedRowInView(listState = listState, movedRow = movedRow, listings = listings, isReordering = isReordering)
    return remember(listState, movedRow, onMoveListing) { ReorderListState(listState, movedRow, onMoveListing) }
}

/**
 * Scrolls the list so a row the hiker just moved stays in sight.
 *
 * A lazy list keeps its first visible item where it is when rows change places, so without this a
 * row moved up past the top of the viewport, or down past its bottom, leaves the screen (and its
 * TalkBack focus with it) while the hiker is still moving it. Runs only for the move just made: a
 * refresh that reorders nothing by hand never scrolls the list.
 */
@Composable
internal fun KeepMovedRowInView(
    listState: LazyListState,
    movedRow: MovedRow,
    listings: List<CommunityListing>,
    isReordering: Boolean
) {
    // A move that changed nothing (a second tap past an end) must not scroll a later refresh.
    LaunchedEffect(isReordering) {
        if (!isReordering) movedRow.listingId = null
    }
    LaunchedEffect(listings) {
        val listingId = movedRow.listingId ?: return@LaunchedEffect
        movedRow.listingId = null
        val listingIndex = listings.indexOfFirst { it.id == listingId }
        if (listingIndex < 0) return@LaunchedEffect
        repeat(MAX_REVEAL_STEPS) {
            // Measured against the frame that lays the new order out, not the one before it.
            withFrameNanos {}
            if (!listState.revealStep(listingId, listingIndex, listings)) return@LaunchedEffect
        }
    }
}

/**
 * One step towards showing [listingId] whole, returning whether it scrolled. A row that is laid
 * out is scrolled just far enough to show it; one moved past the first row laid out is brought to
 * the top, and one moved past the last is scrolled towards by a row's height, then aligned.
 */
private suspend fun LazyListState.revealStep(
    listingId: String,
    listingIndex: Int,
    listings: List<CommunityListing>
): Boolean {
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    val item = visible.firstOrNull { it.key == listingId }
    // Not laid out: its lazy index is its place in [listings] plus the items above the rows,
    // which any row that is laid out tells.
    val laidOutRow = if (item != null) {
        null
    } else {
        visible.firstNotNullOfOrNull { laidOut ->
            val index = listings.indexOfFirst { it.id == laidOut.key }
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
    val target = laidOutRow?.let { (laidOut, index) -> laidOut.index - index + listingIndex }
    when {
        delta != 0 -> animateScrollBy(delta.toFloat())
        laidOutRow == null || target == null -> Unit
        target < visible.first().index -> animateScrollToItem(target)
        else -> animateScrollBy((laidOutRow.first.size + info.mainAxisItemSpacing).toFloat())
    }
    return delta != 0 || target != null
}
