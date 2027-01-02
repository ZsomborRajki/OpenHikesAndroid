package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DialogButtonMinHeight = 48.dp
private val StopDialogMinWidth = 280.dp
private val StopDialogMaxWidth = 560.dp
private val StopDialogOuterHorizontalPadding = 24.dp
private val StopDialogOuterVerticalPadding = 12.dp
private val StopDialogInnerHorizontalPadding = 24.dp
private val StopDialogInnerVerticalPadding = 16.dp

/**
 * The name question asked when a recording with a saveable route is stopped, from the Recording
 * screen, the Map Activity Capsule, the Quick Settings tile's prompt or an `ask-stop` link alike.
 *
 * It is shown in a [QuestionWindow], a dialog window of its own (see there why, #393): the name
 * field has focus as it opens and again after its clear button, and no key or focus move reaches
 * the screen behind. Back and a tap outside the card keep recording ([onKeepRecording]).
 * [nameDraft] reads the name as [onNameDraftChange] left it, see [rememberTypedText].
 */
@Composable
fun RecordingStopSaveDialog(
    nameDraft: () -> String,
    onNameDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    val nameFocus = remember { FocusRequester() }
    QuestionWindow(
        onDismissRequest = onKeepRecording,
        margin = PaddingValues(
            horizontal = StopDialogOuterHorizontalPadding,
            vertical = StopDialogOuterVerticalPadding
        ),
        focusOnOpen = nameFocus
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            modifier = modifier
                .widthIn(min = StopDialogMinWidth, max = StopDialogMaxWidth)
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)
        ) {
            StopSaveDialogContent(
                nameDraft = nameDraft,
                nameFocus = nameFocus,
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
    nameDraft: () -> String,
    nameFocus: FocusRequester,
    onNameDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onKeepRecording: () -> Unit
) {
    val typedName = rememberTypedText(ownerText = nameDraft, onTextChange = onNameDraftChange)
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
                state = typedName.state,
                inputTransformation = typedName.report,
                label = { Text(stringResource(R.string.activity_stop_name_label)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                trailingIcon = if (!typedName.isEmpty) {
                    {
                        IconButton(
                            onClick = {
                                typedName.clear()
                                // The button leaves with the text, so the field takes what is typed next.
                                nameFocus.requestFocus()
                            },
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
                    .focusRequester(nameFocus)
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
            modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON)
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
    ScrollingAlertDialog(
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
    ScrollingAlertDialog(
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
 * Confirmation dialog asked before ending an active or paused trail walk. It says the shortest walk
 * that is saved to the whole foot or meter of [distanceUnit]: rounded further, it would be wrong
 * about a walk just over or under it.
 */
@Composable
fun WalkEndConfirmationDialog(
    distanceUnit: DistanceUnit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shortest = HikeMetricsFormatter.formatDistance(TrailWalkPolicy.MINIMUM_COVERAGE_METERS, distanceUnit)
    val spokenShortest =
        HikeMetricsFormatter.formatSpokenDistance(TrailWalkPolicy.MINIMUM_COVERAGE_METERS, distanceUnit)
    val spokenBody = stringResource(R.string.activity_walk_end_dialog_body, spokenShortest)
    ScrollingAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_END_DIALOG),
        title = { Text(text = stringResource(R.string.activity_walk_end_dialog_title)) },
        text = {
            Text(
                text = stringResource(R.string.activity_walk_end_dialog_body, shortest),
                modifier = Modifier.semantics { contentDescription = spokenBody }
            )
        },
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
    ScrollingAlertDialog(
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
 * Error dialog shown when Start leaves no hike under way, such as when a walk's first checkpoint or
 * a recording's draft cannot be saved, or the foreground service cannot start.
 */
@Composable
fun WalkStartRefusedDialog(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    ScrollingAlertDialog(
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
 * Error dialog shown when pausing or resuming a trail walk from the Map Activity Capsule fails, or
 * resuming a recording there.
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
    ScrollingAlertDialog(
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
    ScrollingAlertDialog(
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
    ScrollingAlertDialog(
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
