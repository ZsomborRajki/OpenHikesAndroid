package app.openhikes.core.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * The scroll state of a photo strip whose items are keyed by [photoIds], for photos that arrive one
 * at a time in any order.
 *
 * A lazy list holds on to its first visible key, so left alone a strip nobody has touched would
 * hide every photo that lands before the first one it drew. Here a strip at its start stays at its
 * start, and one the hiker has scrolled stays on the photos it shows, also when the first of them
 * leaves the strip.
 *
 * With [assistiveServiceOn] a strip at its start keeps its first tile as well: photos landing before
 * it could otherwise push the tile a screen reader is on out of the strip, and its focus with it.
 */
@Composable
fun rememberPhotoStripState(
    photoIds: List<String>,
    assistiveServiceOn: Boolean = rememberAssistiveServiceOn()
): LazyListState {
    val listState = rememberLazyListState()
    val drawn = remember(listState) { DrawnPhotos(photoIds) }
    // After composition and before layout, so the list still says where the previous photos stood.
    SideEffect {
        if (photoIds != drawn.ids) {
            drawn.ids = photoIds
            listState.keepPlace(photoIds, holdsStart = !assistiveServiceOn)
        }
    }
    return listState
}

private fun LazyListState.keepPlace(photoIds: List<String>, holdsStart: Boolean) {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
        if (holdsStart && !isScrollInProgress) requestScrollToItem(0)
        return
    }
    val visible = layoutInfo.visibleItemsInfo.filter { it.index >= firstVisibleItemIndex }
    val staying = visible.firstOrNull { it.key in photoIds } ?: return
    // The list finds its first visible item again by itself, but not the next one if that is gone.
    if (staying != visible.first()) requestScrollToItem(photoIds.indexOf(staying.key), -staying.offset)
}

/** The photos last composed. A plain field, so writing it recomposes nothing. */
private class DrawnPhotos(var ids: List<String>)
