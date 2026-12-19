package app.openhikes.feature.photos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val OverlayControlTouchTarget = 48.dp
private val UnavailableIconSize = 48.dp
private val UnavailableMaxWidth = 320.dp
private val RetryProgressSize = 18.dp
private val RetryProgressStroke = 2.dp

/**
 * The red of the viewer's Delete and Remove controls. The viewer is black in either theme, so
 * they take one light red that reads on black rather than `errorContainer`, which turns a dark red
 * that barely shows on black in the dark theme.
 */
internal val ViewerDestructiveContent = Color(0xFFFFDAD6)

@Composable
internal fun PhotoUnavailableView(
    reason: PhotoUnavailableReason,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    isRetrying: Boolean = false
) {
    val descriptor = unavailableDescriptor(reason)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .widthIn(max = UnavailableMaxWidth)
            .padding(24.dp)
            .testTag(descriptor.tag)
    ) {
        Icon(
            painter = painterResource(descriptor.iconRes),
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(UnavailableIconSize)
        )
        Text(
            text = stringResource(descriptor.titleRes),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(descriptor.bodyRes),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.78f),
            textAlign = TextAlign.Center
        )
        if (descriptor.showRetry) {
            PhotoRetryButton(isRetrying = isRetrying, onRetry = onRetry)
        }
        if (descriptor.showRemove) {
            OutlinedButton(
                onClick = onRemove,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ViewerDestructiveContent),
                modifier = Modifier
                    .defaultMinSize(minHeight = OverlayControlTouchTarget)
                    .testTag(OpenHikesTestTags.PHOTO_REMOVE_BUTTON)
            ) {
                Text(text = stringResource(R.string.photos_action_remove))
            }
        }
    }
}

/** Try Again, disabled while a download is out so repeated taps start one request only. */
@Composable
private fun PhotoRetryButton(isRetrying: Boolean, onRetry: () -> Unit) {
    FilledTonalButton(
        onClick = onRetry,
        enabled = !isRetrying,
        modifier = Modifier
            .defaultMinSize(minHeight = OverlayControlTouchTarget)
            .testTag(OpenHikesTestTags.PHOTO_RETRY_BUTTON)
    ) {
        if (isRetrying) {
            CircularProgressIndicator(
                strokeWidth = RetryProgressStroke,
                modifier = Modifier.size(RetryProgressSize)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.photos_downloading))
        } else {
            Text(text = stringResource(R.string.photos_action_try_again))
        }
    }
}

private data class UnavailableDescriptor(
    val tag: String,
    val iconRes: Int,
    val titleRes: Int,
    val bodyRes: Int,
    val showRetry: Boolean,
    val showRemove: Boolean
)

private fun unavailableDescriptor(reason: PhotoUnavailableReason): UnavailableDescriptor = when (reason) {
    PhotoUnavailableReason.PLACE_ONLY -> UnavailableDescriptor(
        tag = OpenHikesTestTags.PHOTO_PLACE_ONLY,
        iconRes = OpenHikesIcons.Place,
        titleRes = R.string.photos_unavailable_place_only_title,
        bodyRes = R.string.photos_unavailable_place_only_body,
        showRetry = false,
        showRemove = false
    )
    PhotoUnavailableReason.NOT_ON_THIS_DEVICE -> UnavailableDescriptor(
        tag = OpenHikesTestTags.PHOTO_NOT_ON_THIS_DEVICE,
        iconRes = OpenHikesIcons.CloudOff,
        titleRes = R.string.photos_unavailable_not_on_device_title,
        bodyRes = R.string.photos_unavailable_not_on_device_body,
        showRetry = false,
        showRemove = false
    )
    PhotoUnavailableReason.NOT_DOWNLOADED -> UnavailableDescriptor(
        tag = OpenHikesTestTags.PHOTO_NOT_DOWNLOADED,
        iconRes = OpenHikesIcons.CloudDownload,
        titleRes = R.string.photos_unavailable_not_downloaded_title,
        bodyRes = R.string.photos_unavailable_not_downloaded_body,
        showRetry = true,
        showRemove = false
    )
    PhotoUnavailableReason.GONE_FROM_COMMONS -> UnavailableDescriptor(
        tag = OpenHikesTestTags.PHOTO_GONE_FROM_COMMONS,
        iconRes = OpenHikesIcons.BrokenImage,
        titleRes = R.string.photos_unavailable_gone_title,
        bodyRes = R.string.photos_unavailable_gone_body,
        showRetry = false,
        showRemove = true
    )
    PhotoUnavailableReason.UNREADABLE -> UnavailableDescriptor(
        tag = OpenHikesTestTags.PHOTO_UNAVAILABLE,
        iconRes = OpenHikesIcons.Warning,
        titleRes = R.string.photos_unavailable_unreadable_title,
        bodyRes = R.string.photos_unavailable_unreadable_body,
        showRetry = true,
        showRemove = true
    )
}
