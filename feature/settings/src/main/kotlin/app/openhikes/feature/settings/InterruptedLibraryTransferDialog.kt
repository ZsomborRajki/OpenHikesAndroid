package app.openhikes.feature.settings

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import kotlinx.coroutines.flow.StateFlow

private val DismissTouchTarget = 48.dp

/**
 * Says over whatever is open that a library backup or restore did not finish before OpenHikes
 * ended, so the hiker hears of it without opening Settings. Shows nothing in any other [state].
 */
@Composable
fun InterruptedLibraryTransferHost(state: StateFlow<LibraryBackupState>, onDismiss: () -> Unit) {
    val current by state.collectAsStateWithLifecycle()
    val interrupted = (current as? LibraryBackupState.Finished)?.outcome as? LibraryBackupOutcome.Interrupted ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (interrupted.backupFile == null) {
                        R.string.settings_restore_interrupted_title
                    } else {
                        R.string.settings_backup_interrupted_title
                    }
                )
            )
        },
        text = {
            Text(text = interruptedMessage(interrupted), modifier = Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = DismissTouchTarget)
                    .testTag(LibraryStorageTestTags.INTERRUPTED_TRANSFER_DISMISS)
            ) {
                Text(text = stringResource(R.string.settings_backup_outcome_dismiss))
            }
        }
    )
}

@Composable
internal fun interruptedMessage(outcome: LibraryBackupOutcome.Interrupted): String {
    val file = outcome.backupFile ?: return stringResource(R.string.settings_restore_interrupted)
    return listOf(
        stringResource(R.string.settings_backup_interrupted),
        when (file.fate) {
            InterruptedBackupFile.Fate.REMOVED -> stringResource(R.string.settings_backup_interrupted_removed)
            InterruptedBackupFile.Fate.OLDER_FILE_LOST ->
                stringResource(R.string.settings_backup_interrupted_older_lost)
            InterruptedBackupFile.Fate.OLDER_FILE_KEPT ->
                stringResource(R.string.settings_backup_interrupted_older_kept)
            InterruptedBackupFile.Fate.LEFT_BEHIND ->
                stringResource(R.string.settings_backup_interrupted_left_behind, file.name)
        },
        stringResource(R.string.settings_backup_interrupted_again)
    ).joinToString(" ")
}
