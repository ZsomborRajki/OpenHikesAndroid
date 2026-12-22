package app.openhikes.core.ui.photo

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow

/**
 * The pager of a [FullScreenPhotoViewer] whose pages are [pageKeys], reporting the page the hiker
 * turns to through [onPageChange]. The viewer's `pageKey` must give these same keys: they are how
 * a photo is known when the list changes under it.
 *
 * While the photo shown is in the list, the hiker's pager leads. A photo landing before it moves
 * its index and nothing on screen, a swipe under the finger included, and a [currentPage] that has
 * yet to hear of the last page turn never turns it back. Only when the photo shown is not in the
 * list (it is gone, or nothing has shown yet) does the pager go to [currentPage], taking the scroll
 * from a finger still holding the page. The pages it passes on the way there are not reported.
 */
@Composable
fun rememberPhotoPagerState(pageKeys: List<Any>, currentPage: Int, onPageChange: (page: Int) -> Unit): PagerState {
    val targetPage = currentPage.coerceIn(0, (pageKeys.size - 1).coerceAtLeast(0))
    val latestPageKeys by rememberUpdatedState(pageKeys)
    val pagerState = rememberPagerState(initialPage = targetPage) { latestPageKeys.size }
    val latestOnPageChange by rememberUpdatedState(onPageChange)
    val lead = remember { PhotoPagerLead() }

    // Once the composition is applied and before the pager is laid out with the new list, so the
    // page it still has is the photo that was showing. Neither read runs the calling screen again.
    SideEffect {
        if (pageKeys != lead.pageKeys) {
            lead.pageKeys = pageKeys
            lead.isWithState = pagerState.shownPageKey() !in pageKeys
        }
    }

    LaunchedEffect(targetPage, pageKeys) {
        if (lead.isWithState) {
            if (pagerState.currentPage != targetPage && targetPage in pageKeys.indices) {
                pagerState.jumpTo(targetPage)
            }
            lead.isWithState = false
        }
        // The state may have missed the page shown, or answered with an older one.
        val shownPage = latestPageKeys.indexOf(pagerState.shownPageKey())
        if (shownPage >= 0 && shownPage != targetPage) latestOnPageChange(shownPage)
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect {
            val shownPage = latestPageKeys.indexOf(pagerState.shownPageKey())
            if (!lead.isWithState && shownPage >= 0) latestOnPageChange(shownPage)
        }
    }
    return pagerState
}

/** The key of the photo at the current page as last laid out, or `null` before there is one. */
private fun PagerState.shownPageKey(): Any? = layoutInfo.visiblePagesInfo.firstOrNull { it.index == currentPage }?.key

/** Like `scrollToPage`, which a finger on the page would refuse. */
private suspend fun PagerState.jumpTo(page: Int) = scroll(MutatePriority.PreventUserInput) { updateCurrentPage(page) }

/**
 * Whether the state or the hiker's pager says which photo shows, decided anew for each list. Plain
 * fields, not snapshot state, which would run the screen that calls [rememberPhotoPagerState] a
 * second time after every page turn.
 */
private class PhotoPagerLead(var pageKeys: List<Any>? = null, var isWithState: Boolean = true)
