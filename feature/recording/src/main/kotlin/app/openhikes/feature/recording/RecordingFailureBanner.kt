package app.openhikes.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.ui.testing.OpenHikesTestTags

@Composable
internal fun RecordingFailureBanner(
    failure: RecordingFailure,
    canRetrySave: Boolean,
    onAction: (RecordingAction) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_FAILURE_DIALOG)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Warning),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(IconSize)
                )
                Text(
                    text = failureMessage(failure),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            RecordingFailureActions(failure = failure, canRetrySave = canRetrySave, onAction = onAction)
        }
    }
}

@Composable
private fun RecordingFailureActions(
    failure: RecordingFailure,
    canRetrySave: Boolean,
    onAction: (RecordingAction) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canRetrySave) {
            Button(
                onClick = { onAction(RecordingAction.RetrySave) },
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_RETRY_SAVE)
            ) {
                Text(stringResource(R.string.recording_action_retry_save))
            }
            OutlinedButton(
                onClick = { onAction(RecordingAction.RequestDiscard) },
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON)
            ) {
                Text(stringResource(R.string.recording_action_discard))
            }
        } else {
            // A library this launch could not open stays closed until the next one.
            if (failure != RecordingFailure.LibraryUnavailable) {
                Button(
                    onClick = { onAction(RecordingAction.TryAgain) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = TouchTargetMin)
                        .testTag(OpenHikesTestTags.RECORDING_TRY_AGAIN_BUTTON)
                ) {
                    Text(stringResource(R.string.recording_action_try_again))
                }
            }
            TextButton(
                onClick = { onAction(RecordingAction.DismissFailure) },
                modifier = Modifier.defaultMinSize(minHeight = TouchTargetMin)
            ) {
                Text(stringResource(R.string.recording_action_dismiss))
            }
        }
    }
}

@Composable
private fun failureMessage(failure: RecordingFailure): String = when (failure) {
    RecordingFailure.LocationDenied -> stringResource(R.string.recording_failure_location_denied)
    RecordingFailure.PreciseLocationRequired -> stringResource(R.string.recording_failure_precise_required)
    RecordingFailure.TooShort -> stringResource(R.string.recording_failure_too_short)
    RecordingFailure.StorageUnavailable -> stringResource(R.string.recording_failure_storage_unavailable)
    RecordingFailure.LibraryUnavailable -> stringResource(R.string.recording_failure_library_unavailable)
    is RecordingFailure.Storage -> stringResource(R.string.recording_failure_storage)
    is RecordingFailure.Save -> stringResource(R.string.recording_failure_save_generic)
    is RecordingFailure.Discard -> stringResource(R.string.recording_failure_discard)
}
