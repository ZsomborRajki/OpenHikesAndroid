package app.openhikes.feature.hikes

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * The History list's scroll state, saved by the row at the top of the list as well as by where that
 * row stood, and brought back onto that row once the list has rows again.
 *
 * After the system ends the app in the background the History comes back on, since its switch is
 * kept in the screen's saved state ([LibraryHistoryViewModel]), but its rows come back only once
 * the library has been swept again, so the restored list first draws its loading placeholder. A
 * [LazyListState] restores an index alone, and a list holding only the placeholder clamps it to its
 * top before any row arrives. The saved row waits here instead until the first read is drawn, and
 * the list is asked for it in that same frame ([LazyListState.requestScrollToItem]), so the rows
 * first appear where the hiker left them. The placeholder shows meanwhile, and nothing waits to be
 * drawn. My Hikes needs none of this: its list is composed only once it has hikes, so its saved
 * state meets its rows, where the History's placeholder shares a list with the hike under way.
 *
 * The row is found again by its key, because the History can change while the list is away: an
 * outing saved while the app was closed, such as a hike the watch handed over, adds rows above it,
 * and a hike deleted from the screen its row opened takes its rows with it. A row gone by then
 * leaves the list where that row stood: on the row that took its place, or at the end of a list
 * that no longer reaches that far.
 *
 * A rotation, the sheet turning into the side panel and Back from a walk's summary or a hike come
 * back the same way, with their rows there from the first frame. The list's position is read only
 * when the screen's state is saved, never as it scrolls.
 */
internal class LibraryHistoryListPosition private constructor(
    val listState: LazyListState,
    private var awaitedRow: SavedRow?
) {
    constructor() : this(LazyListState(), awaitedRow = null)

    /**
     * Brings the list onto the row it was saved on, once [content] has been read, in the order
     * [LibraryHistoryList] draws it under [pinned]; nothing after that, nor for a list never saved.
     */
    fun restoreOnto(content: LibraryHistoryContent, pinned: LibraryHistoryPinnedHike?) {
        val saved = awaitedRow ?: return
        if (content !is LibraryHistoryContent.Read) return
        awaitedRow = null
        val keys = historyItemKeys(content, pinned)
        val index = keys.indexOf(saved.key)
        if (index >= 0) {
            listState.requestScrollToItem(index, saved.offset)
        } else {
            listState.requestScrollToItem(saved.index.coerceAtMost(keys.lastIndex))
        }
    }

    /** The row at the top of the list now, or the one still awaited when no row has come back yet. */
    private fun rowToSave(): SavedRow {
        awaitedRow?.let { return it }
        val index = listState.firstVisibleItemIndex
        val key = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
        return SavedRow(key = key, index = index, offset = listState.firstVisibleItemScrollOffset)
    }

    /** The list's first item by [key], with [index] where it stood and [offset] how far it was scrolled past. */
    private class SavedRow(val key: String?, val index: Int, val offset: Int)

    companion object {
        val Saver: Saver<LibraryHistoryListPosition, Any> = listSaver(
            save = { position ->
                val row = position.rowToSave()
                listOf(row.key, row.index, row.offset)
            },
            restore = { saved ->
                val row = SavedRow(key = saved[0] as String?, index = saved[1] as Int, offset = saved[2] as Int)
                LibraryHistoryListPosition(LazyListState(row.index, row.offset), awaitedRow = row)
            }
        )
    }
}

/**
 * The History list's [LazyListState], kept in the screen's saved state by its row and brought back
 * onto that row once [content] is read ([LibraryHistoryListPosition]).
 */
@Composable
internal fun rememberLibraryHistoryListState(
    content: LibraryHistoryContent,
    pinned: LibraryHistoryPinnedHike?
): LazyListState {
    val position = rememberSaveable(saver = LibraryHistoryListPosition.Saver) { LibraryHistoryListPosition() }
    // After the frame's composition and before its layout, so the rows are first laid out on the row.
    SideEffect { position.restoreOnto(content, pinned) }
    return position.listState
}

/** The keys of the items [LibraryHistoryList] draws for [content] under [pinned], in its order. */
private fun historyItemKeys(content: LibraryHistoryContent.Read, pinned: LibraryHistoryPinnedHike?): List<String> =
    buildList {
        pinned?.let { add(historyPinnedItemKey(it)) }
        if (content.months.isEmpty()) {
            add(HISTORY_EMPTY_ITEM_KEY)
        } else {
            content.months.forEach { month ->
                add(month.key)
                month.rows.forEach { row -> add(row.key) }
            }
        }
    }
