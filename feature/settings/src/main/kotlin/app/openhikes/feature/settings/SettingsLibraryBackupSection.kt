package app.openhikes.feature.settings

import androidx.annotation.PluralsRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.ui.components.ScrollingAlertDialog
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ActionRowMinHeight = 56.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val StatusSpacing = 8.dp
private val ChevronSize = 20.dp
private val DismissMinHeight = 48.dp

/**
 * Settings section offering *Back Up Library* and *Restore Library*, with the running operation's
 * progress or its finished outcome above the two rows until the hiker dismisses it. A [pickerFailure]
 * is said there first, and the outcome after it.
 */
@Composable
internal fun SettingsLibraryBackupSection(
    state: LibraryBackupState,
    library: LibraryToBackUp,
    onBackUpLibrary: () -> Unit,
    onRestoreLibrary: () -> Unit,
    onDismissOutcome: () -> Unit,
    pickerFailure: BackupPickerFailure? = null,
    retainedLibrary: RetainedLibraryState = RetainedLibraryState(),
    onDeleteRetainedLibrary: () -> Unit = {}
) {
    val isIdle = state !is LibraryBackupState.Running
    SettingsSection(
        footer = stringResource(R.string.settings_backup_footer)
    ) {
        when {
            state is LibraryBackupState.Running -> LibraryBackupProgress(state)
            // Another operation's failure is another message: new words and a new occurrence in the
            // same node would each have TalkBack read it.
            pickerFailure != null -> key(pickerFailure.operation) {
                LibraryBackupMessage(
                    text = stringResource(pickerFailureMessage(pickerFailure.operation)),
                    isFailure = true,
                    onDismiss = onDismissOutcome,
                    occurrence = pickerFailure.occurrence
                )
            }
            state is LibraryBackupState.Finished -> LibraryBackupMessage(
                text = outcomeMessage(state.outcome),
                isFailure = state.outcome is LibraryBackupOutcome.Failed ||
                    state.outcome is LibraryBackupOutcome.Interrupted,
                onDismiss = onDismissOutcome
            )
        }
        if (state != LibraryBackupState.Idle || pickerFailure != null) SectionDivider()
        LibraryBackupActionRow(
            title = stringResource(R.string.settings_backup_title),
            summary = stringResource(
                when (library) {
                    LibraryToBackUp.READING, LibraryToBackUp.HAS_HIKES -> R.string.settings_backup_summary
                    LibraryToBackUp.EMPTY -> R.string.settings_backup_summary_empty
                    LibraryToBackUp.UNAVAILABLE -> R.string.settings_library_unavailable_error
                }
            ),
            enabled = isIdle && library == LibraryToBackUp.HAS_HIKES,
            onClick = onBackUpLibrary,
            testTag = OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY
        )
        SectionDivider()
        LibraryBackupActionRow(
            title = stringResource(R.string.settings_restore_title),
            summary = stringResource(R.string.settings_restore_summary),
            enabled = isIdle && library != LibraryToBackUp.UNAVAILABLE,
            onClick = onRestoreLibrary,
            testTag = OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY
        )
        if (retainedLibrary.hasFiles) {
            SectionDivider()
            RetainedLibraryAction(retainedLibrary, enabled = isIdle, onDelete = onDeleteRetainedLibrary)
        }
    }
}

@Composable
private fun RetainedLibraryAction(state: RetainedLibraryState, enabled: Boolean, onDelete: () -> Unit) {
    var asksToDelete by rememberSaveable { mutableStateOf(false) }
    val summary = if (state.deleteFailed) {
        R.string.settings_remove_recovery_failed
    } else {
        R.string.settings_recovery_files_summary
    }
    LibraryBackupActionRow(
        title = stringResource(R.string.settings_remove_recovery_files),
        summary = stringResource(summary),
        enabled = enabled && !state.isDeleting,
        onClick = { asksToDelete = true },
        testTag = LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY
    )
    if (asksToDelete) {
        ScrollingAlertDialog(
            onDismissRequest = { asksToDelete = false },
            title = { Text(text = stringResource(R.string.settings_remove_recovery_files)) },
            text = { Text(text = stringResource(R.string.settings_remove_recovery_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        asksToDelete = false
                        onDelete()
                    },
                    modifier = Modifier.testTag(LibraryStorageTestTags.CONFIRM_REMOVE_RETAINED_LIBRARY)
                ) {
                    Text(text = stringResource(R.string.settings_delete_saved_tiles_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { asksToDelete = false }) {
                    Text(text = stringResource(R.string.settings_delete_saved_tiles_cancel))
                }
            }
        )
    }
}

@Composable
private fun LibraryBackupActionRow(
    title: String,
    summary: String,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ActionRowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StatusSpacing)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = contentColor)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            painter = painterResource(OpenHikesIcons.ChevronRight),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(ChevronSize)
        )
    }
}

@Composable
@ReadOnlyComposable
internal fun backupProgressLabel(state: LibraryBackupState.Running): String {
    val total = state.totalHikes
    return when (state.operation) {
        LibraryBackupOperation.BACK_UP -> if (total == null) {
            stringResource(R.string.settings_backup_running)
        } else {
            pluralStringResource(R.plurals.settings_backup_progress, total, state.completedHikes, total)
        }
        LibraryBackupOperation.RESTORE -> if (total == null) {
            stringResource(R.string.settings_restore_running)
        } else {
            pluralStringResource(R.plurals.settings_restore_progress, total, state.completedHikes, total)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LibraryBackupProgress(state: LibraryBackupState.Running) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
        verticalArrangement = Arrangement.spacedBy(StatusSpacing)
    ) {
        Text(
            text = backupProgressLabel(state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        Text(
            text = stringResource(R.string.settings_backup_keep_open),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val fraction = state.fraction
        val indicatorModifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_PROGRESS)
        if (fraction == null) {
            LinearWavyProgressIndicator(modifier = indicatorModifier)
        } else {
            LinearWavyProgressIndicator(progress = { fraction }, modifier = indicatorModifier)
        }
    }
}

/** TalkBack reads [text] out as it appears, and again with each new [occurrence]. */
@Composable
private fun LibraryBackupMessage(text: String, isFailure: Boolean, onDismiss: () -> Unit, occurrence: Int = 0) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = RowHorizontalPadding, end = RowHorizontalPadding, top = RowVerticalPadding)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .announced(occurrence)
                .testTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_OUTCOME)
        )
        TextButton(
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.End)
                .defaultMinSize(minHeight = DismissMinHeight)
                .testTag(OpenHikesTestTags.SETTINGS_LIBRARY_BACKUP_DISMISS)
        ) {
            Text(text = stringResource(R.string.settings_backup_outcome_dismiss))
        }
    }
}

@Composable
private fun outcomeMessage(outcome: LibraryBackupOutcome): String = when (outcome) {
    is LibraryBackupOutcome.BackedUp -> backedUpMessage(outcome)
    is LibraryBackupOutcome.Restored -> restoredMessage(outcome)
    // Only the damaged-route message has a place for the hike's name; the others ignore it.
    is LibraryBackupOutcome.Failed -> stringResource(failureMessage(outcome), outcome.hikeTitle.orEmpty())
    is LibraryBackupOutcome.Interrupted -> interruptedMessage(outcome)
}

@Composable
private fun backedUpMessage(outcome: LibraryBackupOutcome.BackedUp): String = listOfNotNull(
    pluralStringResource(R.plurals.settings_backup_done, outcome.hikeCount, outcome.hikeCount),
    pluralOrNull(R.plurals.settings_backup_done_photos, outcome.photoCount),
    pluralOrNull(R.plurals.settings_backup_photos_unavailable, outcome.unavailablePhotoCount),
    pluralOrNull(R.plurals.settings_backup_photos_left_out, outcome.oversizedPhotoCount),
    if (outcome.photosLeftOut > 0) stringResource(R.string.settings_backup_incomplete_guidance) else null
).joinToString(" ")

@Composable
private fun restoredMessage(outcome: LibraryBackupOutcome.Restored): String {
    val restored = if (outcome.restoredHikeCount > 0) {
        pluralStringResource(R.plurals.settings_restore_done, outcome.restoredHikeCount, outcome.restoredHikeCount)
    } else {
        stringResource(R.string.settings_restore_nothing_new)
    }
    return listOfNotNull(
        restored,
        pluralOrNull(R.plurals.settings_restore_already_present, outcome.alreadyPresentCount),
        pluralOrNull(R.plurals.settings_restore_unreadable, outcome.unreadableCount),
        pluralOrNull(R.plurals.settings_restore_photos_missing, outcome.missingPhotoCount),
        pluralOrNull(R.plurals.settings_restore_photos_invalid, outcome.invalidPhotoCount),
        if (outcome.missingOrInvalidPhotoCount > 0) {
            stringResource(R.string.settings_restore_photos_incomplete_guidance)
        } else {
            null
        }
    ).joinToString(" ")
}

@Composable
private fun pluralOrNull(@PluralsRes id: Int, count: Int): String? =
    if (count > 0) pluralStringResource(id, count, count) else null

private fun pickerFailureMessage(operation: LibraryBackupOperation): Int = when (operation) {
    LibraryBackupOperation.BACK_UP -> R.string.settings_backup_error_no_file_picker
    LibraryBackupOperation.RESTORE -> R.string.settings_restore_error_no_file_picker
}

private fun failureMessage(outcome: LibraryBackupOutcome.Failed): Int = when (outcome.reason) {
    LibraryBackupFailure.WRITE_FAILED -> R.string.settings_backup_error_write
    LibraryBackupFailure.NOT_A_BACKUP -> R.string.settings_restore_error_not_backup
    LibraryBackupFailure.NEWER_VERSION -> R.string.settings_restore_error_newer
    LibraryBackupFailure.TOO_LARGE -> when (outcome.operation) {
        LibraryBackupOperation.BACK_UP -> R.string.settings_backup_error_too_large
        LibraryBackupOperation.RESTORE -> R.string.settings_restore_error_too_large
    }
    LibraryBackupFailure.INSUFFICIENT_SPACE -> R.string.settings_restore_error_space
    LibraryBackupFailure.UNREADABLE -> R.string.settings_restore_error_unreadable
    LibraryBackupFailure.UNREADABLE_ROUTE -> R.string.settings_backup_error_unreadable_route
    LibraryBackupFailure.SAVE_FAILED -> R.string.settings_restore_error_save
    LibraryBackupFailure.LIBRARY_UNAVAILABLE -> R.string.settings_library_unavailable_error
}

private const val DISABLED_CONTENT_ALPHA = 0.38f
