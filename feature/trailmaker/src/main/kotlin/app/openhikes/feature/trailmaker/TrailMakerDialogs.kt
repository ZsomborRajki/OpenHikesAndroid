package app.openhikes.feature.trailmaker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.data.AndroidHikeTitleWords
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DialogTouchTarget = 48.dp
private val DialogContentSpacing = 12.dp
private val OverlayPadding = 20.dp
private val OverlayMinWidth = 260.dp
private val OverlayMaxWidth = 400.dp
private val OverlayButtonSpacing = 8.dp
private const val SCRIM_ALPHA = 0.32f

@Composable
internal fun TrailMakerDialogs(
    uiState: TrailMakerUiState,
    onBack: () -> Unit,
    onDiscardTrail: () -> Unit,
    onKeepForLater: () -> Unit,
    onConfirmSave: () -> Unit,
    onRetryClose: () -> Unit,
    onAction: (TrailMakerAction) -> Unit
) {
    uiState.restoreFailure?.let { failure ->
        TrailRestoreFailureDialog(
            failure = failure,
            startFreshFailed = uiState.startFreshFailed,
            onTryAgain = { onAction(TrailMakerAction.RetryRestore) },
            onStartFresh = { onAction(TrailMakerAction.StartFreshAfterRestoreFailure) },
            onClose = onBack
        )
    }
    if (uiState.showCloseDialog) {
        CloseTrailConfirmDialog(
            isTemporaryStorage = uiState.isTemporaryStorage,
            onDiscard = onDiscardTrail,
            onKeepLater = onKeepForLater,
            onDismiss = { onAction(TrailMakerAction.DismissCloseDialog) }
        )
    }
    if (uiState.showNameDialog) {
        NameTrailOverlay(
            nameDraft = uiState.nameDraft,
            placeholder = drawnTrailPlaceholder(uiState.namingStartedAtEpochMillis),
            onValueChange = { onAction(TrailMakerAction.UpdateNameDraft(it)) },
            onSave = onConfirmSave,
            onDismiss = { onAction(TrailMakerAction.DismissNameDialog) }
        )
    }
    uiState.refusal?.let { reason ->
        TrailRefusalDialog(
            refusal = reason,
            onDismiss = { onAction(TrailMakerAction.DismissRefusal) }
        )
    }
    uiState.closeFailure?.let { failure ->
        TrailCloseFailureDialog(
            failure = failure,
            onTryAgain = onRetryClose,
            onDiscard = onDiscardTrail,
            onDismiss = { onAction(TrailMakerAction.DismissCloseFailure) }
        )
    }
}

@Composable
private fun TrailRestoreFailureDialog(
    failure: TrailDraftRestoreFailure,
    startFreshFailed: Boolean,
    onTryAgain: () -> Unit,
    onStartFresh: () -> Unit,
    onClose: () -> Unit
) {
    val titleRes = when (failure) {
        TrailDraftRestoreFailure.READ_FAILED -> R.string.trail_restore_failure_read_title
        TrailDraftRestoreFailure.MALFORMED -> R.string.trail_restore_failure_malformed_title
    }
    val messageRes = when (failure) {
        TrailDraftRestoreFailure.READ_FAILED -> R.string.trail_restore_failure_read_message
        TrailDraftRestoreFailure.MALFORMED -> R.string.trail_restore_failure_malformed_message
    }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DialogContentSpacing)) {
                Text(text = stringResource(messageRes))
                if (startFreshFailed) {
                    Text(
                        text = stringResource(R.string.trail_restore_failure_start_fresh_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_START_FRESH_ERROR)
                    )
                }
                if (failure == TrailDraftRestoreFailure.READ_FAILED) {
                    TextButton(
                        onClick = onTryAgain,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DialogTouchTarget)
                            .testTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_RETRY)
                    ) {
                        Text(text = stringResource(R.string.trail_draft_try_again))
                    }
                }
                TextButton(
                    onClick = onStartFresh,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = DialogTouchTarget)
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_START_FRESH)
                ) {
                    Text(text = stringResource(R.string.trail_restore_failure_start_fresh))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onClose,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogTouchTarget)
                    .testTag(OpenHikesTestTags.TRAIL_DRAFT_RESTORE_FAILURE_CLOSE)
            ) {
                Text(text = stringResource(R.string.trail_restore_failure_close))
            }
        }
    )
}

/**
 * The name an unnamed trail is saved under, offered in the field: the same words and time the
 * repository writes, in the app's language now.
 */
@Composable
private fun drawnTrailPlaceholder(namingStartedAtEpochMillis: Long?): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(namingStartedAtEpochMillis, context, configuration) {
        namingStartedAtEpochMillis?.let { HikeTitle.drawn(null, it, AndroidHikeTitleWords(context)) }.orEmpty()
    }
}

@Composable
private fun CloseTrailConfirmDialog(
    isTemporaryStorage: Boolean,
    onDiscard: () -> Unit,
    onKeepLater: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_DIALOG),
        title = { Text(text = stringResource(R.string.trail_close_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DialogContentSpacing)) {
                Text(
                    text = stringResource(
                        if (isTemporaryStorage) {
                            R.string.trail_temporary_close_dialog_message
                        } else {
                            R.string.trail_close_dialog_message
                        }
                    )
                )
                TextButton(
                    onClick = onDiscard,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = DialogTouchTarget)
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD)
                ) {
                    Text(text = stringResource(R.string.trail_close_discard))
                }
                if (!isTemporaryStorage) {
                    TextButton(
                        onClick = onKeepLater,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DialogTouchTarget)
                            .testTag(OpenHikesTestTags.TRAIL_DRAFT_KEEP_LATER)
                    ) {
                        Text(text = stringResource(R.string.trail_close_keep_later))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogTouchTarget)
            ) {
                Text(text = stringResource(R.string.trail_close_keep_drawing))
            }
        }
    )
}

@Composable
private fun NameTrailOverlay(
    nameDraft: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = SCRIM_ALPHA))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss
            )
            .padding(OverlayPadding),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            modifier = Modifier
                .widthIn(min = OverlayMinWidth, max = OverlayMaxWidth)
                .fillMaxWidth()
                .semantics(mergeDescendants = false) {}
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) {}
        ) {
            NameTrailOverlayContent(
                nameDraft = nameDraft,
                placeholder = placeholder,
                onValueChange = onValueChange,
                onSave = onSave,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun NameTrailOverlayContent(
    nameDraft: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier.padding(OverlayPadding),
        verticalArrangement = Arrangement.spacedBy(DialogContentSpacing)
    ) {
        Text(
            text = stringResource(R.string.trail_name_dialog_title),
            style = MaterialTheme.typography.headlineSmall,
            color = AlertDialogDefaults.titleContentColor
        )
        Text(
            text = stringResource(R.string.trail_name_dialog_message),
            style = MaterialTheme.typography.bodyMedium,
            color = AlertDialogDefaults.textContentColor
        )
        OutlinedTextField(
            value = nameDraft,
            onValueChange = onValueChange,
            singleLine = true,
            label = { Text(text = stringResource(R.string.trail_name_dialog_label)) },
            placeholder = { Text(text = placeholder) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_NAME)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OverlayButtonSpacing, Alignment.End)
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogTouchTarget)
            ) {
                Text(text = stringResource(R.string.trail_name_dialog_cancel))
            }
            Button(
                onClick = onSave,
                modifier = Modifier
                    .defaultMinSize(minHeight = DialogTouchTarget)
                    .testTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE)
            ) {
                Text(text = stringResource(R.string.trail_name_dialog_save))
            }
        }
    }
}

@Composable
private fun TrailRefusalDialog(refusal: TrailDraftRefusal, onDismiss: () -> Unit) {
    val titleRes = when (refusal) {
        TrailDraftRefusal.TOO_SHORT -> R.string.trail_refusal_too_short_title
        TrailDraftRefusal.NOT_SAVED -> R.string.trail_refusal_not_saved_title
    }
    val messageRes = when (refusal) {
        TrailDraftRefusal.TOO_SHORT -> R.string.trail_refusal_too_short_message
        TrailDraftRefusal.NOT_SAVED -> R.string.trail_refusal_not_saved_message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_REFUSAL_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(messageRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogTouchTarget)
            ) {
                Text(text = stringResource(R.string.trail_refusal_ok))
            }
        }
    )
}

@Composable
private fun TrailCloseFailureDialog(
    failure: TrailDraftCloseFailure,
    onTryAgain: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit
) {
    val titleRes = when (failure) {
        TrailDraftCloseFailure.KEEP_FOR_LATER -> R.string.trail_close_failure_keep_title
        TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY -> R.string.trail_temporary_keep_title
        TrailDraftCloseFailure.DISCARD -> R.string.trail_close_failure_discard_title
        TrailDraftCloseFailure.CLEAR_AFTER_SAVE -> R.string.trail_close_failure_saved_title
    }
    val messageRes = when (failure) {
        TrailDraftCloseFailure.KEEP_FOR_LATER -> R.string.trail_close_failure_keep_message
        TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY -> R.string.trail_temporary_keep_message
        TrailDraftCloseFailure.DISCARD -> R.string.trail_close_failure_discard_message
        TrailDraftCloseFailure.CLEAR_AFTER_SAVE -> R.string.trail_close_failure_saved_message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(messageRes)) },
        confirmButton = {
            if (failure == TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY) {
                TextButton(
                    onClick = onDiscard,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = DialogTouchTarget)
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_DISCARD)
                ) {
                    Text(text = stringResource(R.string.trail_close_discard))
                }
            } else {
                TextButton(
                    onClick = onTryAgain,
                    modifier = Modifier
                        .defaultMinSize(minHeight = DialogTouchTarget)
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE_FAILURE_RETRY)
                ) {
                    Text(text = stringResource(R.string.trail_draft_try_again))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DialogTouchTarget)
            ) {
                Text(text = stringResource(R.string.trail_close_keep_drawing))
            }
        }
    )
}
