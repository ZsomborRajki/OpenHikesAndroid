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
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineRemovalKind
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
 * It explains an option that did not save ([OfflineMapsUiState.failedOptions]) and a cancel or
 * removal that did not happen ([OfflineMapsUiState.failedRemovals]), all in one notice with one
 * [onRetry], so the hiker always looks in one place and the list keeps its room.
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

/**
 * What to say about everything that failed: the options first, then each cancel or removal on its
 * own line, naming the area and what is still there, then what the hiker can do about them.
 */
@Composable
internal fun actionFailureMessage(
    failedOptions: Set<OfflineMapsOption>,
    failedRemovals: List<OfflineRemovalNotice>
): String {
    val lines = ArrayList<String>(failedRemovals.size + 1)
    if (failedOptions.isNotEmpty()) lines.add(optionSaveFailureMessage(failedOptions))
    if (failedRemovals.isNotEmpty()) {
        val advice = stringResource(R.string.offline_maps_removal_failed_advice)
        val sentences = failedRemovals.map { removalFailureSentence(it) }
        // One failure reads as one paragraph; several as a list, with the advice once at its end.
        lines.add(if (sentences.size == 1) "${sentences.single()} $advice" else (sentences + advice).joinToString("\n"))
    }
    return lines.joinToString("\n")
}

@Composable
private fun removalFailureSentence(notice: OfflineRemovalNotice): String = when (notice.kind) {
    OfflineRemovalKind.CANCEL_DOWNLOAD -> stringResource(
        if (notice.downloadGoesOn) R.string.offline_maps_cancel_failed_running else R.string.offline_maps_cancel_failed,
        notice.countryName
    )
    OfflineRemovalKind.DELETE_COUNTRY -> stringResource(R.string.offline_maps_delete_failed, notice.countryName)
    OfflineRemovalKind.REMOVE_EXTRAS -> stringResource(
        when {
            OfflineCountryExtra.DETAIL !in notice.extras -> R.string.offline_maps_remove_elevation_failed
            OfflineCountryExtra.ELEVATION !in notice.extras -> R.string.offline_maps_remove_detail_failed
            else -> R.string.offline_maps_remove_both_failed
        },
        notice.countryName
    )
}
