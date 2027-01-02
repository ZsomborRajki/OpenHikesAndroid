package app.openhikes.feature.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DriveAccount
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
import app.openhikes.core.testing.android.FakeDriveSync
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsDriveSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val drive = FakeDriveSync()
    private val account = DriveAccount("1", "alex@example.org")

    @Test
    fun anEmptyLibraryCanConnectAndRestoreFromTheFirstButtonWithoutChoosingAFile() {
        show(LibraryToBackUp.EMPTY)
        assertThat(drive.connects).isEqualTo(0)
        connect().assertTextEquals("Connect Google Drive").assertIsEnabled().performClick()
        assertThat(drive.connects).isEqualTo(1)
        disconnect().assertDoesNotExist()
        compose.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK_UP_LIBRARY).assertIsNotEnabled()
        compose.onNodeWithTag(OpenHikesTestTags.SETTINGS_RESTORE_LIBRARY).assertIsEnabled()
        drive.state.value = DriveSyncState(account, DriveSyncStatus.SYNCING)
        connect().assertIsNotEnabled()
        status().assertTextEquals("Syncing…").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        )
        disconnect().assertIsEnabled()
        drive.state.value = DriveSyncState(account, DriveSyncStatus.SYNCED, 1_798_500_000_000L)
        compose.onNodeWithText(account.email).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Last synced", substring = true).assertExists()
        connect().assertTextEquals("Sync Now").performScrollTo().performClick()
        assertThat(drive.connects).isEqualTo(2)
        disconnect().performScrollTo().performClick()
        assertThat(drive.disconnects).isEqualTo(1)
    }

    @Test
    fun aReconnectMessageWaitsForATapAndADisconnectingAccountCannotBeStartedAgain() {
        drive.state.value = DriveSyncState(account, DriveSyncStatus.RECONNECT)
        show(LibraryToBackUp.HAS_HIKES)
        assertThat(drive.connects).isEqualTo(0)
        status().assertTextEquals("Allow access to Google Drive to resume syncing.")
        connect().assertTextEquals("Connect Google Drive").performClick()
        assertThat(drive.connects).isEqualTo(1)
        drive.state.value = DriveSyncState(account, DriveSyncStatus.DISCONNECTING)
        connect().assertIsNotEnabled()
        disconnect().assertIsNotEnabled()
    }

    @Test
    fun aFullDriveSaysWhatToDoAndLeavesSyncNowToTryAgain() {
        drive.state.value = DriveSyncState(account, DriveSyncStatus.STORAGE_FULL)
        show(LibraryToBackUp.HAS_HIKES)
        status().assertTextEquals("Your Google Drive storage is full. Free up space to keep syncing your hikes.")
        connect().assertTextEquals("Sync Now").assertIsEnabled()
        disconnect().assertIsEnabled()
    }

    @Test
    fun anUnavailableLibraryStillLetsTheHikerDisconnect() {
        drive.state.value = DriveSyncState(account, DriveSyncStatus.LIBRARY_UNAVAILABLE)
        show(LibraryToBackUp.UNAVAILABLE)
        connect().assertIsNotEnabled()
        disconnect().performScrollTo().assertIsEnabled().performClick()
        assertThat(drive.disconnects).isEqualTo(1)
    }

    private fun connect() = compose.onNodeWithTag(LibraryStorageTestTags.CONNECT_DRIVE)

    private fun disconnect() = compose.onNodeWithTag(LibraryStorageTestTags.DISCONNECT_DRIVE)

    private fun status() = compose.onNodeWithTag(LibraryStorageTestTags.DRIVE_STATUS)

    private fun show(library: LibraryToBackUp) {
        compose.setContent {
            val state = drive.state.collectAsState()
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.BACKUP,
                    uiState = SettingsUiState(libraryToBackUp = library),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    drive = { state.value },
                    onConnectDrive = drive::connect,
                    onDisconnectDrive = drive::disconnect
                )
            }
        }
    }
}
