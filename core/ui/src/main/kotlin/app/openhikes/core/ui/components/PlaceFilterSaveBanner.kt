package app.openhikes.core.ui.components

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
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val FilterSaveBannerCornerRadius = 16.dp
private val FilterSaveBannerTouchTargetMinSize = 48.dp

/**
 * Tells the hiker that toggling one or more place-category filter chips did not save, so the last
 * saved filter stays in place, and offers to try again or dismiss. TalkBack announces it politely
 * when it appears.
 */
@Composable
fun PlaceFilterSaveBanner(
    failedSymbols: Set<TrailPlaceSymbol>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    otherFailedChip: String? = null
) {
    val label = when {
        failedSymbols.isEmpty() -> otherFailedChip
        failedSymbols.size == 1 && otherFailedChip == null -> stringResource(failedSymbols.single().chipLabelRes())
        else -> null
    }
    val message = if (label != null) {
        stringResource(R.string.place_filter_save_failed_single, label)
    } else {
        stringResource(R.string.place_filter_save_failed_multiple)
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(FilterSaveBannerCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.testTag(OpenHikesTestTags.PLACE_FILTER_SAVE_ERROR)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minHeight = FilterSaveBannerTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.PLACE_FILTER_SAVE_DISMISS)
                ) {
                    Text(
                        text = stringResource(R.string.place_filter_save_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .defaultMinSize(minHeight = FilterSaveBannerTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.PLACE_FILTER_SAVE_RETRY)
                ) {
                    Text(
                        text = stringResource(R.string.place_filter_save_try_again),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}
