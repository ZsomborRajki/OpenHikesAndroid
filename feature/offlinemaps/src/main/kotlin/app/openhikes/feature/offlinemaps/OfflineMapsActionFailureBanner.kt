package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.roundToInt

private val ActionFailureCornerRadius = 16.dp
private val ActionFailureTouchTargetMinSize = 48.dp
private val MessageFadeHeight = 24.dp

/** The most of the height left under search that the notice takes; the list keeps the rest. */
private const val ACTION_FAILURE_MAX_HEIGHT_FRACTION = 0.6f

/**
 * The one place on the Offline Maps screen that says an action the hiker took did not happen, and
 * offers to try it again. It sits above the list, not in it, so it stays in view on the compact
 * sheet and in a short side panel where only a little of the list shows, wherever the list is
 * scrolled.
 *
 * Today it explains an option that did not save ([OfflineMapsUiState.failedOptions]). Anything
 * else the screen asks of the disk and can fail, such as canceling a download or removing files,
 * reports here too, with its own [message] and [onRetry], so the hiker always looks in one place.
 *
 * It never takes more than [ACTION_FAILURE_MAX_HEIGHT_FRACTION] of the height it is given, so in a
 * short side panel at a large font size the list under it can still be scrolled and used. When the
 * message does not fit, it scrolls inside the notice, its last visible line fades out to show there
 * is more, and Try Again and Dismiss stay in view. The fade is drawn in the notice's own color, not
 * with an off-screen layer.
 *
 * The message is a polite live region: TalkBack reads it once when it appears, and again only when
 * what it says changes.
 */
@Composable
internal fun OfflineMapsActionFailureBanner(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(ActionFailureCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .atMostFractionOfHeight(ACTION_FAILURE_MAX_HEIGHT_FRACTION)
    ) {
        val messageScroll = rememberScrollState()
        val containerColor = MaterialTheme.colorScheme.errorContainer
        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fadeWhenMoreBelow(messageScroll, containerColor)
                    .verticalScroll(messageScroll)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minHeight = ActionFailureTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_DISMISS)
                ) {
                    Text(
                        text = stringResource(R.string.offline_maps_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .defaultMinSize(minHeight = ActionFailureTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.OFFLINE_MAPS_ACTION_FAILURE_RETRY)
                ) {
                    Text(
                        text = stringResource(R.string.offline_maps_try_again),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

/** Fades the bottom of a clipped, scrollable message into [color] while more of it lies below. */
private fun Modifier.fadeWhenMoreBelow(scroll: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val fadeHeight = MessageFadeHeight.toPx().coerceAtMost(size.height)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0f), color),
                startY = size.height - fadeHeight,
                endY = size.height
            ),
            topLeft = Offset(0f, size.height - fadeHeight),
            size = Size(size.width, fadeHeight)
        )
    }
}

private fun Modifier.atMostFractionOfHeight(fraction: Float): Modifier = layout { measurable, constraints ->
    val maxHeight = if (constraints.hasBoundedHeight) {
        (constraints.maxHeight * fraction).roundToInt().coerceAtLeast(constraints.minHeight)
    } else {
        constraints.maxHeight
    }
    val placeable = measurable.measure(constraints.copy(maxHeight = maxHeight))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** What to say about the options in [failedOptions], which all failed to save. */
@Composable
internal fun optionSaveFailureMessage(failedOptions: Set<OfflineMapsOption>): String =
    when (failedOptions.singleOrNull()) {
        OfflineMapsOption.EXTRA_DETAIL -> stringResource(
            R.string.offline_maps_option_save_failed,
            stringResource(R.string.offline_maps_extra_detail_title)
        )
        OfflineMapsOption.ELEVATION_DATA -> stringResource(
            R.string.offline_maps_option_save_failed,
            stringResource(R.string.offline_maps_elevation_data_title)
        )
        OfflineMapsOption.OPENHIKES_MAP -> stringResource(R.string.offline_maps_use_openhikes_map_failed)
        null -> stringResource(R.string.offline_maps_options_save_failed)
    }
