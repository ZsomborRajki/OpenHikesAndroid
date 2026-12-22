package app.openhikes.wear.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/**
 * A watch screen's list, opened at its first item, as Wear Material 3's own scrolling dialogs open.
 *
 * Pass `autoCentering = null` to the list as well. The list's default centers its second item,
 * which pushes a first item taller than one line (a title in a long-worded language or at a large
 * font size, a button) up under the time and the curve of a small round screen.
 */
@Composable
internal fun rememberWatchListState(): ScalingLazyListState = rememberScalingLazyListState(initialCenterItemIndex = 0)

/**
 * Scrolls to the first item, however the hiker is moving the list just then: a finger on it or a turn
 * of the crown takes the scroll over, so it waits for the list to come to rest and goes again.
 */
internal suspend fun ScalingLazyListState.bringToTop() {
    var isThere = false
    while (!isThere) {
        withFrameNanos {}
        snapshotFlow { isScrollInProgress }.first { !it }
        isThere = try {
            animateScrollToItem(0)
            true
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        }
    }
}

/**
 * Keeps a line of free text in a list as far from the screen's edge as the list header is. Below
 * the middle of a round screen the edge closes in, and a full-width line runs under the bezel.
 */
internal fun Modifier.watchListTextPadding(): Modifier = padding(horizontal = 14.dp)
