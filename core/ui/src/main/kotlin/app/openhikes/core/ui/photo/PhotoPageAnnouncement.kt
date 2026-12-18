package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import app.openhikes.core.ui.R

/**
 * What a screen reader says of the page showing once the pager settles on it, as the iOS app
 * words it: which photo of how many, and whose it is or when it was taken.
 *
 * It changes only once the pager has come to rest. The [caption] follows the page the pager is
 * passing, which turns halfway through a swipe, so mid-turn it would pair the photo being left
 * with the next one's credit and a polite live region would read both that and the settled line.
 */
@Composable
internal fun rememberPageAnnouncement(pagerState: PagerState, caption: PhotoCaption?): String {
    val latest = pageAnnouncement(number = pagerState.settledPage + 1, count = pagerState.pageCount, caption = caption)
    val atRest by remember(pagerState) {
        derivedStateOf { !pagerState.isScrollInProgress && pagerState.currentPage == pagerState.settledPage }
    }
    val spoken = remember { mutableStateOf(latest) }
    LaunchedEffect(atRest, latest) {
        if (atRest) spoken.value = latest
    }
    return spoken.value
}

@Composable
private fun pageAnnouncement(number: Int, count: Int, caption: PhotoCaption?): String {
    val credit = caption?.spokenCredit
    return if (credit != null) {
        stringResource(R.string.photo_viewer_position_credit, number, count, credit)
    } else {
        stringResource(R.string.photo_viewer_position, number, count)
    }
}
