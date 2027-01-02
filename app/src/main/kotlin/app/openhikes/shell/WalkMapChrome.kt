package app.openhikes.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.OffTrailQuestion
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.TrailWalkStartNotice
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.ScrollingAlertDialog
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR
import kotlinx.coroutines.flow.StateFlow

/**
 * Floating map controls chrome specific to Places (the *Search This Area* pill).
 */
@Immutable
data class MapPlacesChromeState(val searchAreaPill: () -> MapSearchAreaPillState? = { null })

private val WalkChromeTouchMin = 48.dp
private val WalkPillElevation = 3.dp
private val WalkIconSize = 18.dp

/**
 * Trail-following overlay state and actions hosted by [MapFloatingControls].
 */
@Immutable
data class MapWalkChromeState(
    val session: TrailWalkSessionState = TrailWalkSessionState(),
    val onOpenWalkedHike: (HikeId) -> Unit = {},
    val onDismissStartNotice: () -> Unit = {}
)

/**
 * Dismissible map pill announced when movement along a trail starts a walk automatically.
 */
@Composable
internal fun WalkStartedPill(
    notice: TrailWalkStartNotice,
    onOpenHike: (HikeId) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = CircleShape,
        shadowElevation = WalkPillElevation,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    // The name gives way, never Close.
                    .weight(1f, fill = false)
                    .defaultMinSize(minHeight = WalkChromeTouchMin)
                    .clickable(role = Role.Button) { onOpenHike(notice.hikeId) }
                    .semantics(mergeDescendants = true) {}
                    .padding(start = 12.dp, end = 8.dp)
                    .testTag(OpenHikesTestTags.WALK_STARTED_PILL)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Hiking),
                    contentDescription = null,
                    modifier = Modifier.size(WalkIconSize)
                )
                Text(
                    text = stringResource(R.string.walk_started_pill_label, notice.title),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = WalkChromeTouchMin, minHeight = WalkChromeTouchMin)
                    .testTag(OpenHikesTestTags.WALK_STARTED_PILL_DISMISS)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Close),
                    contentDescription = stringResource(R.string.walk_started_pill_dismiss_description),
                    modifier = Modifier.size(WalkIconSize)
                )
            }
        }
    }
}

@Composable
internal fun EndWalkForRecordingDialog(trailTitle: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ScrollingAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.WALK_RECORDING_CONFIRM_DIALOG),
        title = { Text(text = stringResource(R.string.walk_recording_confirm_title)) },
        text = { Text(text = stringResource(R.string.walk_recording_confirm_body, trailTitle)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = stringResource(R.string.walk_recording_confirm_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = stringResource(R.string.walk_recording_confirm_cancel))
            }
        }
    )
}

@Composable
internal fun EndWalkForRecordingRefusedDialog(onRetry: () -> Unit, onKeepFollowing: () -> Unit) {
    ScrollingAlertDialog(
        onDismissRequest = onKeepFollowing,
        modifier = Modifier.testTag(OpenHikesTestTags.WALK_RECORDING_REFUSED_DIALOG),
        title = { Text(text = stringResource(R.string.walk_recording_refused_title)) },
        text = { Text(text = stringResource(R.string.walk_recording_refused_body)) },
        confirmButton = {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = stringResource(R.string.walk_recording_retry))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepFollowing,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = stringResource(R.string.walk_off_trail_keep))
            }
        }
    )
}

@Composable
internal fun OffTrailQuestionDialog(
    question: OffTrailQuestion,
    onKeepFollowing: () -> Unit,
    onRecordInstead: () -> Unit
) {
    val bodyText = if (question.handOffFailed) {
        stringResource(R.string.walk_off_trail_failed_body, question.trailTitle)
    } else {
        stringResource(R.string.walk_off_trail_body, question.trailTitle)
    }
    val confirmLabel = if (question.handOffFailed) {
        stringResource(R.string.walk_recording_retry)
    } else {
        stringResource(R.string.walk_off_trail_record)
    }
    ScrollingAlertDialog(
        onDismissRequest = onKeepFollowing,
        modifier = Modifier.testTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG),
        title = { Text(text = stringResource(R.string.walk_off_trail_title)) },
        text = { Text(text = bodyText) },
        confirmButton = {
            TextButton(
                onClick = onRecordInstead,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepFollowing,
                modifier = Modifier.defaultMinSize(minHeight = WalkChromeTouchMin)
            ) {
                Text(text = stringResource(R.string.walk_off_trail_keep))
            }
        }
    )
}

/** Saving the map switch can fail with no hike sheet open to show a banner. */
@Composable
internal fun JunctionWarningsSaveError(failed: StateFlow<Boolean>, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val show by failed.collectAsStateWithLifecycle()
    if (!show) return
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Text(
                text = stringResource(
                    HikesR.string.hikes_control_save_failed_error,
                    stringResource(CoreUiR.string.sheet_action_junction_warnings)
                ),
                modifier = Modifier.testTag(OpenHikesTestTags.MAP_JUNCTION_SAVE_ERROR)
            )
        },
        confirmButton = {
            TextButton(onClick = onRetry, modifier = Modifier.testTag(OpenHikesTestTags.MAP_JUNCTION_SAVE_RETRY)) {
                Text(text = stringResource(HikesR.string.hikes_control_save_try_again))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(HikesR.string.hikes_error_dismiss)) }
        }
    )
}
