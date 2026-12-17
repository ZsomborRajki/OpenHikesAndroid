package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ActionFailureCornerRadius = 16.dp
private val ActionFailureTouchTargetMinSize = 48.dp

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
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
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
