package app.openhikes.shell

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.ui.testing.LibraryStorageTestTags

private val TemporaryLibraryTouchTarget = 48.dp

/** Shows [TemporaryLibraryDialog] while the shell has the notice to give. */
@Composable
internal fun TemporaryLibraryNoticeHost(showsNotice: Boolean, onDismiss: () -> Unit) {
    if (showsNotice) TemporaryLibraryDialog(onDismiss = onDismiss)
}

/**
 * Tells the hiker, as the launch opens, that the hike library on this device could not be opened:
 * the launch runs on temporary storage, nothing saved in it survives, and the library's files were
 * left as they were for a version of OpenHikes that can read them.
 */
@Composable
internal fun TemporaryLibraryDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.library_storage_temporary_title)) },
        text = { Text(text = stringResource(R.string.library_storage_temporary_body)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = TemporaryLibraryTouchTarget)
                    .testTag(LibraryStorageTestTags.TEMPORARY_LIBRARY_DISMISS)
            ) {
                Text(text = stringResource(R.string.library_storage_temporary_dismiss))
            }
        }
    )
}
