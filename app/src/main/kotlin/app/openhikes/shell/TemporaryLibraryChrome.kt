package app.openhikes.shell

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.picker.launchPicker
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.feature.recording.R as RecordingR
import app.openhikes.feature.settings.InterruptedLibraryTransferHost
import app.openhikes.feature.settings.R as SettingsR
import kotlinx.coroutines.flow.StateFlow

private val TemporaryLibraryTouchTarget = 48.dp
private val TemporaryLibraryParagraphSpacing = 12.dp

/** What this launch says once about where the library is kept, and about a phone with no storage left. */
internal class TemporaryLibraryChrome(
    val showsNotice: StateFlow<Boolean>,
    /** Null until this launch has asked. */
    val isPhoneFull: StateFlow<Boolean?>,
    val canRecover: StateFlow<Boolean>,
    val recovery: StateFlow<LibraryRecoveryState>,
    val onSourcePicked: (String?) -> Unit,
    val onDismiss: () -> Unit
)

/** What a launch has to say about the library itself, over whatever the shell shows. */
internal class LibraryNoticeChrome(
    val temporaryLibrary: TemporaryLibraryChrome,
    /** Shown only when an earlier launch left a backup or restore unfinished. */
    val transfer: StateFlow<LibraryBackupState>,
    val onDismissInterruptedTransfer: () -> Unit
)

/**
 * One dialog at a time, so that none lies over another. While [isStartLost] nothing is told here yet: a
 * hiker who believes they are being recorded has to know first. Then comes the storage, since a new
 * backup needs the room, and last an unfinished backup or restore, which stays on record until it is
 * dismissed.
 */
@Composable
internal fun LibraryNoticeHosts(chrome: LibraryNoticeChrome, isStartLost: Boolean) {
    if (isStartLost) return
    TemporaryLibraryNoticeHost(chrome.temporaryLibrary)
    val isPhoneFull by chrome.temporaryLibrary.isPhoneFull.collectAsStateWithLifecycle()
    if (isPhoneFull == false) InterruptedLibraryTransferHost(chrome.transfer, chrome.onDismissInterruptedTransfer)
}

@Composable
internal fun TemporaryLibraryNoticeHost(chrome: TemporaryLibraryChrome) {
    val showsNotice by chrome.showsNotice.collectAsStateWithLifecycle()
    val isPhoneFull by chrome.isPhoneFull.collectAsStateWithLifecycle()
    if (!showsNotice) {
        if (isPhoneFull == true) FullPhoneDialog(onDismiss = chrome.onDismiss)
        return
    }
    val canRecover by chrome.canRecover.collectAsStateWithLifecycle()
    val recovery by chrome.recovery.collectAsStateWithLifecycle()
    var pickerFailures by rememberSaveable { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerFailures = 0
        chrome.onSourcePicked(uri?.toString())
    }
    TemporaryLibraryDialog(
        onDismiss = chrome.onDismiss,
        onPickBackup = if (canRecover) {
            { picker.launchPicker(LibraryBackupRepository.pickerTypes()) { pickerFailures++ } }
        } else {
            null
        },
        isPhoneFull = isPhoneFull == true,
        recovery = recovery,
        pickerFailures = pickerFailures
    )
}

/** The saved hikes opened, but nothing can be saved: the phone has no storage left. */
@Composable
internal fun FullPhoneDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Text(
                text = stringResource(RecordingR.string.recording_failure_storage_full),
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = { TemporaryLibraryDismissButton(onDismiss) }
    )
}

/**
 * On temporary launches the hiker can record. Confirmed corruption also offers backup recovery, and a
 * phone with no storage left ([isPhoneFull]) is named first, since freeing some is what helps.
 * [pickerFailures] is how often in a row the phone has opened no file picker to choose the backup in.
 */
@Composable
internal fun TemporaryLibraryDialog(
    onDismiss: () -> Unit,
    onPickBackup: (() -> Unit)? = null,
    isPhoneFull: Boolean = false,
    recovery: LibraryRecoveryState = LibraryRecoveryState.Idle,
    pickerFailures: Int = 0
) {
    val working = recovery == LibraryRecoveryState.Restoring
    val canPickBackup = onPickBackup != null && !working && recovery !is LibraryRecoveryState.Ready
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(text = stringResource(R.string.library_storage_temporary_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(TemporaryLibraryParagraphSpacing),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                TemporaryLibraryMessage(
                    recovery = recovery,
                    offersRecovery = onPickBackup != null,
                    isPhoneFull = isPhoneFull,
                    pickerFailures = pickerFailures
                )
            }
        },
        confirmButton = {
            if (canPickBackup) {
                TextButton(
                    onClick = checkNotNull(onPickBackup),
                    modifier = Modifier
                        .defaultMinSize(minHeight = TemporaryLibraryTouchTarget)
                        .testTag(LibraryStorageTestTags.PICK_RECOVERY_BACKUP)
                ) {
                    Text(text = stringResource(SettingsR.string.settings_restore_title))
                }
            } else if (!working) {
                TemporaryLibraryDismissButton(onDismiss)
            }
        },
        dismissButton = if (canPickBackup) {
            { TemporaryLibraryDismissButton(onDismiss) }
        } else {
            null
        }
    )
}

@Composable
private fun TemporaryLibraryMessage(
    recovery: LibraryRecoveryState,
    offersRecovery: Boolean,
    isPhoneFull: Boolean,
    pickerFailures: Int
) {
    when (recovery) {
        LibraryRecoveryState.Restoring -> {
            Text(text = stringResource(SettingsR.string.settings_restore_running))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        is LibraryRecoveryState.Ready -> {
            Text(text = stringResource(R.string.library_recovery_ready))
            val restored = recovery.restored
            if (restored.missingPhotoCount > 0) {
                Text(
                    text = pluralStringResource(
                        SettingsR.plurals.settings_restore_photos_missing,
                        restored.missingPhotoCount,
                        restored.missingPhotoCount
                    )
                )
            }
            if (restored.invalidPhotoCount > 0) {
                Text(
                    text = pluralStringResource(
                        SettingsR.plurals.settings_restore_photos_invalid,
                        restored.invalidPhotoCount,
                        restored.invalidPhotoCount
                    )
                )
            }
        }
        else -> {
            if (isPhoneFull) Text(text = stringResource(RecordingR.string.recording_failure_storage_full))
            Text(text = stringResource(R.string.library_storage_temporary_body))
            if (offersRecovery) Text(text = stringResource(R.string.library_recovery_offer))
            Text(text = stringResource(R.string.library_storage_temporary_recording))
            val failure = when {
                pickerFailures > 0 -> SettingsR.string.settings_restore_error_no_file_picker
                recovery is LibraryRecoveryState.Failed -> recoveryFailureMessage(recovery.reason)
                else -> null
            }
            // Another failure is another message, not new words in the last one, which TalkBack
            // would read twice.
            key(failure) {
                if (failure != null) Text(text = stringResource(failure), modifier = Modifier.announced(pickerFailures))
            }
        }
    }
}

private fun recoveryFailureMessage(reason: LibraryBackupFailure): Int = when (reason) {
    LibraryBackupFailure.NOT_A_BACKUP -> SettingsR.string.settings_restore_error_not_backup
    LibraryBackupFailure.NEWER_VERSION -> SettingsR.string.settings_restore_error_newer
    LibraryBackupFailure.TOO_LARGE -> SettingsR.string.settings_restore_error_too_large
    LibraryBackupFailure.INSUFFICIENT_SPACE -> SettingsR.string.settings_restore_error_space
    LibraryBackupFailure.UNREADABLE -> SettingsR.string.settings_restore_error_unreadable
    else -> R.string.library_recovery_failed
}

@Composable
private fun TemporaryLibraryDismissButton(onDismiss: () -> Unit) {
    TextButton(
        onClick = onDismiss,
        modifier = Modifier
            .defaultMinSize(minHeight = TemporaryLibraryTouchTarget)
            .testTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS)
    ) {
        Text(text = stringResource(R.string.library_storage_temporary_dismiss))
    }
}
