package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DriveAccount
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
import app.openhikes.core.model.LibraryBackupState
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Drive and file backups", showBackground = true, widthDp = 411)
@Composable
fun DriveAndFileBackupsPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                SettingsDriveSection(DriveSyncState(), available = true, onConnect = {}, onDisconnect = {})
                SettingsLibraryBackupSection(
                    state = LibraryBackupState.Idle,
                    library = LibraryToBackUp.HAS_HIKES,
                    onBackUpLibrary = {},
                    onRestoreLibrary = {},
                    onDismissOutcome = {}
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "Drive reconnect dark large text", showBackground = true, widthDp = 340, fontScale = 2f)
@Composable
fun DriveReconnectPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            Column(modifier = Modifier.padding(16.dp)) {
                SettingsDriveSection(
                    state = DriveSyncState(DriveAccount("1", "alex.hiker@example.org"), DriveSyncStatus.RECONNECT),
                    available = true,
                    onConnect = {},
                    onDisconnect = {}
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "Drive full", showBackground = true, widthDp = 411)
@Composable
fun DriveStorageFullPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            Column(modifier = Modifier.padding(16.dp)) {
                SettingsDriveSection(
                    state = DriveSyncState(DriveAccount("1", "alex.hiker@example.org"), DriveSyncStatus.STORAGE_FULL),
                    available = true,
                    onConnect = {},
                    onDisconnect = {}
                )
            }
        }
    }
}
