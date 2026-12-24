package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Backup Idle Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsLibraryBackupIdlePreview() {
    BackupSectionPreviewSurface(darkTheme = false, state = LibraryBackupState.Idle)
}

@PreviewTest
@Preview(name = "Backup Library Unavailable Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsLibraryBackupUnavailablePreview() {
    BackupSectionPreviewSurface(
        darkTheme = true,
        state = LibraryBackupState.Idle,
        library = LibraryToBackUp.UNAVAILABLE
    )
}

@PreviewTest
@Preview(name = "Backup Restored Dark", showBackground = true, widthDp = 411)
@Composable
fun SettingsLibraryBackupRestoredPreview() {
    BackupSectionPreviewSurface(
        darkTheme = true,
        state = LibraryBackupState.Finished(
            LibraryBackupOutcome.Restored(restoredHikeCount = 12, alreadyPresentCount = 3, unreadableCount = 0)
        )
    )
}

@PreviewTest
@Preview(name = "Backup Failed Large Font 200%", showBackground = true, widthDp = 411, fontScale = 2.0f)
@Composable
fun SettingsLibraryBackupFailedLargeFontPreview() {
    BackupSectionPreviewSurface(
        darkTheme = false,
        state = LibraryBackupState.Finished(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, LibraryBackupFailure.NOT_A_BACKUP)
        )
    )
}

@PreviewTest
@Preview(name = "Backup Interrupted Light", showBackground = true, widthDp = 411)
@Composable
fun SettingsLibraryBackupInterruptedPreview() {
    BackupSectionPreviewSurface(
        darkTheme = false,
        state = LibraryBackupState.Finished(
            LibraryBackupOutcome.Interrupted(InterruptedBackupFile("OpenHikes Library 2026-12-14.zip"))
        )
    )
}

@Composable
private fun BackupSectionPreviewSurface(
    darkTheme: Boolean,
    state: LibraryBackupState,
    library: LibraryToBackUp = LibraryToBackUp.HAS_HIKES
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Box(modifier = Modifier.padding(16.dp)) {
                SettingsLibraryBackupSection(
                    state = state,
                    library = library,
                    onBackUpLibrary = {},
                    onRestoreLibrary = {},
                    onDismissOutcome = {}
                )
            }
        }
    }
}
