package app.openhikes.core.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DialogButtonMinHeight = 48.dp
private val StopDialogMinWidth = 280.dp
private val StopDialogMaxWidth = 560.dp
private val StopDialogOuterHorizontalPadding = 24.dp
private val StopDialogOuterVerticalPadding = 12.dp
private val StopDialogInnerHorizontalPadding = 24.dp
private val StopDialogInnerVerticalPadding = 16.dp
private const val SCRIM_ALPHA = 0.32f

/**
 * Shared Material 3 in-tree naming overlay shown when stopping a recording with a saveable route,
 * reused by both the Recording screen and the Map Activity Capsule.
 */
@Composable
fun RecordingStopSaveDialog(
    nameDraft: String,
    onNameDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onKeepRecording)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = SCRIM_ALPHA))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onKeepRecording
            )
            .padding(
                horizontal = StopDialogOuterHorizontalPadding,
                vertical = StopDialogOuterVerticalPadding
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            modifier = Modifier
                .widthIn(min = StopDialogMinWidth, max = StopDialogMaxWidth)
                .fillMaxWidth()
                .semantics(mergeDescendants = false) {}
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) {}
                .testTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)
        ) {
            StopSaveDialogContent(
                nameDraft = nameDraft,
                onNameDraftChange = onNameDraftChange,
                onSave = onSave,
                onDiscard = onDiscard,
                onKeepRecording = onKeepRecording
            )
        }
    }
}

@Composable
private fun StopSaveDialogContent(
    nameDraft: String,
    onNameDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepRecording: () -> Unit
) {
    Column(
        modifier = Modifier.padding(
            horizontal = StopDialogInnerHorizontalPadding,
            vertical = StopDialogInnerVerticalPadding
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.activity_stop_save_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
                color = AlertDialogDefaults.titleContentColor
            )
            OutlinedTextField(
                value = nameDraft,
                onValueChange = onNameDraftChange,
                label = { Text(stringResource(R.string.activity_stop_name_label)) },
                singleLine = true,
                trailingIcon = if (nameDraft.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { onNameDraftChange("") },
                            modifier = Modifier.defaultMinSize(
                                minWidth = DialogButtonMinHeight,
                                minHeight = DialogButtonMinHeight
                            )
                        ) {
                            Icon(
                                painter = painterResource(OpenHikesIcons.Close),
                                contentDescription = stringResource(R.string.activity_stop_clear_name)
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)
            )
        }
        StopSaveDialogActions(
            onSave = onSave,
            onDiscard = onDiscard,
            onKeepRecording = onKeepRecording
        )
    }
}

@Composable
private fun StopSaveDialogActions(onSave: () -> Unit, onDiscard: () -> Unit, onKeepRecording: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TextButton(
            onClick = onDiscard,
            modifier = Modifier
                .defaultMinSize(minHeight = DialogButtonMinHeight)
                .testTag(OpenHikesTestTags.RECORDING_STOP_DISCARD_BUTTON)
        ) {
            Text(stringResource(R.string.activity_stop_discard))
        }
        TextButton(
            onClick = onKeepRecording,
            modifier = Modifier
                .defaultMinSize(minHeight = DialogButtonMinHeight)
                .testTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON)
        ) {
            Text(stringResource(R.string.activity_stop_keep))
        }
        Button(
            onClick = onSave,
            modifier = Modifier
                .defaultMinSize(minHeight = DialogButtonMinHeight)
                .testTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON)
        ) {
            Text(stringResource(R.string.activity_stop_save))
        }
    }
}

/**
 * Confirmation dialog raised when stopping a recording that lacks enough trail geometry to save
 * but holds keepsakes (places or photos) that would be deleted with the draft.
 */
@Composable
fun RecordingStopConfirmDiscardDialog(
    onConfirmDiscard: () -> Unit,
    onKeepRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onKeepRecording,
        title = { Text(stringResource(R.string.activity_stop_short_title)) },
        text = { Text(stringResource(R.string.activity_stop_short_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirmDiscard,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogButtonMinHeight)
                    .testTag(OpenHikesTestTags.RECORDING_STOP_DISCARD_BUTTON)
            ) {
                Text(stringResource(R.string.activity_stop_discard_confirm_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepRecording,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogButtonMinHeight)
                    .testTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON)
            ) {
                Text(stringResource(R.string.activity_stop_keep))
            }
        },
        modifier = modifier.testTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)
    )
}

/**
 * Explicit destructive confirmation dialog before discarding a recording draft permanently.
 */
@Composable
fun RecordingDiscardConfirmationDialog(
    onConfirmDiscard: () -> Unit,
    onKeepRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onKeepRecording,
        title = { Text(stringResource(R.string.activity_stop_discard_confirm_title)) },
        text = { Text(stringResource(R.string.activity_stop_discard_confirm_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirmDiscard,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogButtonMinHeight)
                    .testTag(OpenHikesTestTags.RECORDING_DISCARD_CONFIRM_BUTTON)
            ) {
                Text(stringResource(R.string.activity_stop_discard_confirm_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepRecording,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogButtonMinHeight)
                    .testTag(OpenHikesTestTags.RECORDING_DISCARD_CANCEL_BUTTON)
            ) {
                Text(stringResource(R.string.activity_stop_keep))
            }
        },
        modifier = modifier.testTag(OpenHikesTestTags.RECORDING_DISCARD_DIALOG)
    )
}

/**
 * Confirmation dialog asked before ending an active or paused trail walk.
 */
@Composable
fun WalkEndConfirmationDialog(onConfirm: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_END_DIALOG),
        title = { Text(text = stringResource(R.string.activity_walk_end_dialog_title)) },
        text = { Text(text = stringResource(R.string.activity_walk_end_dialog_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogButtonMinHeight)
                    .testTag(OpenHikesTestTags.WALK_END_CONFIRM_BUTTON)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_dialog_cancel))
            }
        }
    )
}

/**
 * Error dialog shown when ending a trail walk fails to persist its record.
 */
@Composable
fun WalkEndRefusedDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_END_REFUSED_DIALOG),
        title = { Text(text = stringResource(R.string.activity_walk_end_refused_title)) },
        text = { Text(text = stringResource(R.string.activity_walk_end_refused_body)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_refused_ok))
            }
        }
    )
}

/**
 * Error dialog shown when Start leaves no walk under way, such as when its first checkpoint
 * cannot be saved or the foreground service cannot start.
 */
@Composable
fun WalkStartRefusedDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG),
        title = { Text(text = stringResource(R.string.activity_walk_start_refused_title)) },
        text = { Text(text = stringResource(R.string.activity_walk_start_refused_body)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_refused_ok))
            }
        }
    )
}

/**
 * Error dialog shown when pausing or resuming a trail walk from the Map Activity Capsule fails.
 */
@Composable
fun WalkPhaseRefusedDialog(requestedPhase: TrailWalkPhase, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val titleRes = when (requestedPhase) {
        TrailWalkPhase.PAUSED -> R.string.activity_walk_pause_refused_title
        TrailWalkPhase.FOLLOWING -> R.string.activity_walk_resume_refused_title
    }
    val bodyRes = when (requestedPhase) {
        TrailWalkPhase.PAUSED -> R.string.activity_walk_pause_refused_body
        TrailWalkPhase.FOLLOWING -> R.string.activity_walk_resume_refused_body
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_PHASE_REFUSED_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(bodyRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_refused_ok))
            }
        }
    )
}

/**
 * Dialog shown when resuming a walk from the Map Activity Capsule finds no location provider that
 * will take the registration; the walk stays paused until the hiker turns Location on and retries.
 */
@Composable
fun WalkLocationUnavailableDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_PERMISSION_DIALOG),
        title = { Text(text = stringResource(R.string.activity_walk_resume_refused_title)) },
        text = { Text(text = stringResource(R.string.activity_walk_location_unavailable_body)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_refused_ok))
            }
        }
    )
}

/**
 * Dialog shown when resuming a walk from the Map Activity Capsule is blocked by missing location
 * or precise-location permissions.
 */
@Composable
fun WalkPermissionIssueDialog(requiresPrecise: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val titleRes = if (requiresPrecise) {
        R.string.activity_walk_permission_precise_title
    } else {
        R.string.activity_walk_permission_denied_title
    }
    val bodyRes = if (requiresPrecise) {
        R.string.activity_walk_permission_precise_body
    } else {
        R.string.activity_walk_permission_denied_body
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_PERMISSION_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(bodyRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight)
            ) {
                Text(text = stringResource(R.string.activity_walk_end_refused_ok))
            }
        }
    )
}
