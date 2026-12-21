package app.openhikes.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingSummary
import app.openhikes.core.location.KeptRecordingWait
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.ui.format.HikeMetricsFormatter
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
 * Stands where Start would: a stopped hike waits unsaved on this device, and no new recording can
 * begin while it does, since it would replace this one. The header's phase line says the hike is
 * kept; this shows which hike, says why it waits, when it is saved without the hiker doing anything,
 * and what its two actions are for. *Share GPX File* shares the track and available places. *Discard*
 * deletes the recording once confirmed, so a new hike can be recorded. A hike whose save
 * failed also offers *Try again*. A hike whose journal could not be read can only be tried again or
 * discarded: there is nothing to share.
 */
@Composable
internal fun RecordingKeptCard(
    kept: KeptRecording,
    cardState: KeptRecordingCardState,
    distanceUnit: DistanceUnit,
    onAction: (RecordingAction) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            kept.summary?.let { summary -> KeptRecordingSummaryLines(summary = summary, distanceUnit = distanceUnit) }
            Text(
                text = stringResource(keptBodyRes(kept)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_KEPT_NOTICE)
            )
            kept.summary?.let { summary ->
                Text(
                    text = stringResource(R.string.recording_kept_actions_hint),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(keptShareContentsRes(summary)),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            cardState.problem?.let { problem -> KeptRecordingProblemLine(problem) }
            KeptRecordingButtons(kept = kept, cardState = cardState, onAction = onAction)
        }
    }
}

private fun keptBodyRes(kept: KeptRecording): Int = when {
    kept.summary == null -> R.string.recording_kept_unreadable_body
    kept.waitsFor == KeptRecordingWait.SAVE_RETRY -> R.string.recording_kept_retry_body
    else -> R.string.recording_kept_body
}

private fun keptShareContentsRes(summary: KeptRecordingSummary): Int = if (summary.placesAvailable) {
    R.string.recording_kept_share_without_photos
} else {
    R.string.recording_kept_share_track_only
}

/** The kept hike's name, then when it began, how far it went and the time it took, read as one. */
@Composable
private fun KeptRecordingSummaryLines(summary: KeptRecordingSummary, distanceUnit: DistanceUnit) {
    val date = HikeMetricsFormatter.formatDate(summary.startedAtEpochMillis)
    val distance = HikeMetricsFormatter.formatDistance(summary.distanceMeters, distanceUnit)
    val spokenDistance = HikeMetricsFormatter.formatSpokenDistance(summary.distanceMeters, distanceUnit)
    val details = listOfNotNull(
        date,
        distance,
        summary.recordedSeconds?.let(HikeMetricsFormatter::formatDuration)
    ).joinToString(separator = DETAIL_SEPARATOR)
    val spokenDetails = listOfNotNull(
        date,
        spokenDistance,
        summary.recordedSeconds?.let(HikeMetricsFormatter::formatSpokenDuration)
    ).joinToString(separator = SPOKEN_DETAIL_SEPARATOR)
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = summary.name,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = details,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .semantics { contentDescription = spokenDetails }
                .testTag(OpenHikesTestTags.RECORDING_KEPT_SUMMARY)
        )
    }
}

@Composable
private fun KeptRecordingProblemLine(problem: KeptRecordingProblem) {
    Text(
        text = stringResource(
            when (problem) {
                KeptRecordingProblem.SHARE_FAILED -> R.string.recording_kept_share_failed
                KeptRecordingProblem.DISCARD_FAILED -> R.string.recording_failure_discard
            }
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(OpenHikesTestTags.RECORDING_KEPT_PROBLEM)
    )
}

@Composable
private fun KeptRecordingButtons(
    kept: KeptRecording,
    cardState: KeptRecordingCardState,
    onAction: (RecordingAction) -> Unit
) {
    val enabled = !cardState.isBusy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (kept.waitsFor == KeptRecordingWait.SAVE_RETRY) {
            Button(
                onClick = { onAction(RecordingAction.TryAgainKeptRecording) },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_KEPT_TRY_AGAIN_BUTTON)
            ) {
                Text(stringResource(R.string.recording_action_try_again))
            }
        }
        if (kept.summary != null) {
            FilledTonalButton(
                onClick = { onAction(RecordingAction.ShareKeptRecording) },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_KEPT_SHARE_BUTTON)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Share),
                    contentDescription = null,
                    modifier = Modifier.size(IconSize)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.recording_kept_share_gpx))
            }
        }
        OutlinedButton(
            onClick = { onAction(RecordingAction.RequestDiscardKeptRecording) },
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TouchTargetMin)
                .testTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_BUTTON)
        ) {
            Text(stringResource(R.string.recording_action_discard))
        }
    }
}

/** Asks before the kept hike is deleted from this device, naming it, since it cannot come back. */
@Composable
internal fun KeptRecordingDiscardDialog(kept: KeptRecording, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val summary = kept.summary
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recording_kept_discard_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (summary != null) {
                    Text(stringResource(R.string.recording_kept_discard_body, summary.name))
                    Text(stringResource(keptShareContentsRes(summary)))
                } else {
                    Text(stringResource(R.string.recording_kept_discard_body_unreadable))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_CONFIRM_BUTTON)
            ) {
                Text(stringResource(R.string.recording_kept_discard_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_CANCEL_BUTTON)
            ) {
                Text(stringResource(R.string.recording_kept_discard_cancel))
            }
        },
        modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_DIALOG)
    )
}

private const val DETAIL_SEPARATOR = " · "
private const val SPOKEN_DETAIL_SEPARATOR = ", "
