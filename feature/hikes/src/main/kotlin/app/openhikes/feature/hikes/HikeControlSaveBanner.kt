package app.openhikes.feature.hikes

import androidx.annotation.StringRes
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
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ControlSaveBannerCornerRadius = 16.dp
private val ControlSaveBannerTouchTargetMinSize = 48.dp

/**
 * Tells the hiker that a switch in the hike sheet did not save, so it still shows its earlier
 * value, and offers to save it again. TalkBack reads it once, politely, when it appears.
 */
@Composable
internal fun HikeControlSaveBanner(
    failedControls: Set<HikeControl>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val singleControl = failedControls.singleOrNull()
    val message = if (singleControl != null) {
        stringResource(R.string.hikes_control_save_failed_error, stringResource(singleControl.titleRes()))
    } else {
        stringResource(R.string.hikes_save_failed_error)
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(ControlSaveBannerCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.testTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_ERROR)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = ControlSaveBannerTouchTargetMinSize)
                ) {
                    Text(
                        text = stringResource(R.string.hikes_error_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .defaultMinSize(minHeight = ControlSaveBannerTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.HIKE_CONTROL_SAVE_RETRY)
                ) {
                    Text(
                        text = stringResource(R.string.hikes_control_save_try_again),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@StringRes
private fun HikeControl.titleRes(): Int = when (this) {
    HikeControl.FOLLOW_TRAIL -> R.string.walk_follow_trail_title
    HikeControl.JUNCTION_WARNINGS -> CoreUiR.string.sheet_action_junction_warnings
    HikeControl.PLACE_PINS -> R.string.hike_detail_places_pins_label
}
