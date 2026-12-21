package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The pager of a [FullScreenPhotoViewer] whose pages are [pageKeys], kept on [currentPage] when
 * the screen's state moves it (a photo deleted, the list changed) and reporting the page the hiker
 * turns to through [onPageChange].
 *
 * While the pager is on its way to a page the state asked for, the pages it passes are not
 * reported, so a late page change never takes the state back to a photo that is gone.
 */
@Composable
fun rememberPhotoPagerState(pageKeys: List<Any>, currentPage: Int, onPageChange: (page: Int) -> Unit): PagerState {
    val targetPage = currentPage.coerceIn(0, (pageKeys.size - 1).coerceAtLeast(0))
    val pageCount by rememberUpdatedState(pageKeys.size)
    val pagerState = rememberPagerState(initialPage = targetPage) { pageCount }
    val latestOnPageChange by rememberUpdatedState(onPageChange)
    val lastAsked = remember { LastAskedPage(targetPage, pageKeys) }
    var awaitingPage by remember { mutableStateOf<Int?>(null) }

    if (targetPage != lastAsked.page || pageKeys != lastAsked.pageKeys) {
        // Unobserved: this function has no scope of its own, so watching the pager here would run
        // the whole screen once for the page that shows and again for the state that follows it.
        val shownPage = Snapshot.withoutReadObservation { pagerState.currentPage }
        if (shownPage != targetPage) awaitingPage = targetPage
    }
    // Only once this composition is applied: an abandoned one has asked the pager for nothing.
    SideEffect {
        lastAsked.page = targetPage
        lastAsked.pageKeys = pageKeys
    }

    LaunchedEffect(targetPage, pageKeys) {
        if (pagerState.currentPage != targetPage && targetPage in pageKeys.indices) {
            awaitingPage = targetPage
            pagerState.scrollToPage(targetPage)
        }
        awaitingPage = null
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                val expected = awaitingPage
                if (expected != null && page != expected) return@collect
                awaitingPage = null
                if (page < pageCount) latestOnPageChange(page)
            }
    }
    return pagerState
}

/**
 * The page and list the state last asked for. Plain fields, not snapshot state, which would run the
 * screen that calls [rememberPhotoPagerState] a second time after every page turn.
 */
private class LastAskedPage(var page: Int, var pageKeys: List<Any>)
