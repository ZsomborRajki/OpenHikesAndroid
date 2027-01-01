package app.openhikes.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.NeutralButton
import app.openhikes.core.ui.openAppSettings
import app.openhikes.core.ui.testing.OpenHikesTestTags

@Composable
internal fun RecordingFailureBanner(
    failure: RecordingFailure,
    session: RecordingSessionState,
    onAction: (RecordingAction) -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    if (visible) {
        RecordingScreenSeenEffect(session) { onAction(RecordingAction.FailureSeen(it)) }
    }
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
                    modifier = Modifier.onVisibilityChanged(minFractionVisible = 1f) { visible = it },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            RecordingFailureActions(
                canRetrySave = session.canRetrySave,
                // A confirmed discard that failed is finished by Try Again, never set aside.
                canDismiss = failure !is RecordingFailure.Discard,
                // Android may no longer show its question, and then only its settings can allow location.
                needsSettings = failure == RecordingFailure.LocationDenied ||
                    failure == RecordingFailure.PreciseLocationRequired,
                onAction = onAction
            )
        }
    }
}

@Composable
private fun RecordingFailureActions(
    canRetrySave: Boolean,
    canDismiss: Boolean,
    needsSettings: Boolean,
    onAction: (RecordingAction) -> Unit
) {
    val context = LocalContext.current
    // A button that does not fit beside the one before it goes below, rather than being squeezed.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canRetrySave) {
            Button(
                onClick = { onAction(RecordingAction.RetrySave) },
                modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_RETRY_SAVE)
            ) {
                Text(stringResource(R.string.recording_action_retry_save))
            }
            NeutralButton(
                onClick = { onAction(RecordingAction.RequestDiscard) },
                ground = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON)
            ) {
                Text(stringResource(R.string.recording_action_discard))
            }
        } else {
            Button(
                onClick = { onAction(RecordingAction.TryAgain) },
                modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_TRY_AGAIN_BUTTON)
            ) {
                Text(stringResource(R.string.recording_action_try_again))
            }
            if (needsSettings) {
                NeutralButton(
                    onClick = { context.openAppSettings() },
                    ground = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_OPEN_SETTINGS_BUTTON)
                ) {
                    Text(stringResource(R.string.recording_action_open_settings))
                }
            }
            if (canDismiss) {
                TextButton(
                    onClick = { onAction(RecordingAction.DismissFailure) },
                    modifier = Modifier.defaultMinSize(minHeight = TouchTargetMin)
                ) {
                    Text(
                        text = stringResource(R.string.recording_action_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun failureMessage(failure: RecordingFailure): String = when (failure) {
    RecordingFailure.LocationDenied -> stringResource(R.string.recording_failure_location_denied)
    RecordingFailure.PreciseLocationRequired -> stringResource(R.string.recording_failure_precise_required)
    RecordingFailure.LocationUnavailable -> stringResource(R.string.recording_failure_location_unavailable)
    RecordingFailure.StartRefused -> stringResource(CoreUiR.string.activity_walk_start_refused_body)
    RecordingFailure.ResumeRefused,
    RecordingFailure.TakeOverRefused -> stringResource(CoreUiR.string.activity_walk_resume_refused_body)
    RecordingFailure.TooShort -> stringResource(R.string.recording_failure_too_short)
    is RecordingFailure.Storage -> stringResource(
        if (failure.isPhoneFull) R.string.recording_failure_storage_full else R.string.recording_failure_storage
    )
    is RecordingFailure.Save -> stringResource(R.string.recording_failure_save_generic)
    is RecordingFailure.Discard -> stringResource(R.string.recording_failure_discard)
}
