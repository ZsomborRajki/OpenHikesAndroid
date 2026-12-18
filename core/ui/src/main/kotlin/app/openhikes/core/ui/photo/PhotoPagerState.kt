package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
    var lastTargetPage by remember { mutableIntStateOf(targetPage) }
    var lastPageKeys by remember { mutableStateOf(pageKeys) }
    var awaitingPage by remember { mutableStateOf<Int?>(null) }

    if ((targetPage != lastTargetPage || pageKeys != lastPageKeys) && pagerState.currentPage != targetPage) {
        awaitingPage = targetPage
    }
    lastTargetPage = targetPage
    lastPageKeys = pageKeys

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
