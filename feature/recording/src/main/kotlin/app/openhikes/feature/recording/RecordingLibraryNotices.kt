package app.openhikes.feature.recording

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.testing.OpenHikesTestTags

/**
 * Says that this launch could not open the saved hikes, so the recording under way is kept on the
 * device and saved when they can be opened, and why it offers no photo or place meanwhile. Shown
 * while such a recording is under way.
 */
@Composable
internal fun RecordingLibraryUnavailableNotice() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_LIBRARY_UNAVAILABLE_NOTICE)
    ) {
        Text(
            text = stringResource(R.string.recording_library_unavailable_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(14.dp)
        )
    }
}

/**
 * Stands where Start would: the stopped recording is kept on this device, unsaved, and no new one
 * can begin until a launch that can open the saved hikes has saved it. The header's phase line
 * says the hike is kept; this says why, and when.
 */
@Composable
internal fun RecordingKeptCard() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_KEPT_NOTICE)
    ) {
        Text(
            text = stringResource(R.string.recording_kept_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(16.dp)
        )
    }
}
