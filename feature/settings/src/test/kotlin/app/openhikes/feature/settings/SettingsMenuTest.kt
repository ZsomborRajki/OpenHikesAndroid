package app.openhikes.feature.settings

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h720dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun eachRowIsOneButtonWithItsTitleAndSummary() {
        var closed = false
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(),
                    onClose = { closed = true },
                    onOpenCategory = {},
                    onOpenOfflineMaps = {}
                )
            }
        }

        val rows = listOf(
            Triple(OpenHikesTestTags.SETTINGS_HIKING, "Hiking", "Auto-Pause"),
            Triple(OpenHikesTestTags.SETTINGS_NOTIFICATIONS, "Notifications & Tracking", "Live Updates"),
            Triple(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS, "Health & Photos", "Health Connect"),
            Triple(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS, "Offline Maps", "No downloads"),
            Triple(OpenHikesTestTags.SETTINGS_STORAGE, "Storage", "map cache"),
            Triple(OpenHikesTestTags.SETTINGS_BACKUP, "Backup", "Google Drive"),
            Triple(OpenHikesTestTags.SETTINGS_ABOUT, "About", "Privacy")
        )
        for ((tag, title, summary) in rows) {
            composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(hasText(title) and hasText(summary, substring = true))
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
        assertThat(closed).isTrue()
    }

    @Test
    fun theSmallestSplitPanelKeepsRoomForText() {
        var opened: SettingsCategory? = null
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(),
                    onClose = {},
                    onOpenCategory = { opened = it },
                    onOpenOfflineMaps = {},
                    modifier = Modifier.width(124.dp)
                )
            }
        }
        composeRule.onNodeWithText("Hiking", useUnmergedTree = true)
            .assertIsDisplayed().assertWidthIsAtLeast(40.dp)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HIKING).performClick()
        assertThat(opened).isEqualTo(SettingsCategory.HIKING)
    }

    @Test
    @Config(qualifiers = "w320dp-h336dp-port")
    fun aShortPanelAtDoubleTextSizeScrollsToTheLastPageAndReflectsWorkInProgress() {
        var opened: SettingsCategory? = null
        var openedMaps = false
        var state by mutableStateOf(SettingsUiState())
        var libraryBackup by mutableStateOf<LibraryBackupState>(LibraryBackupState.Idle)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                OpenHikesTheme(dynamicColor = false) {
                    SettingsScreen(
                        uiState = state,
                        onClose = {},
                        onOpenCategory = { opened = it },
                        onOpenOfflineMaps = { openedMaps = true },
                        libraryBackup = { libraryBackup }
                    )
                }
            }
        }
        state = state.copy(offlineInstalledBytes = 500_000_000L)
        libraryBackup = LibraryBackupState.Running(LibraryBackupOperation.BACK_UP, completedHikes = 2, totalHikes = 5)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS)
            .performScrollTo().assertIsDisplayed().assert(hasText("500 MB")).performClick()
        assertThat(openedMaps).isTrue()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACKUP)
            .performScrollTo().assertIsDisplayed().assert(hasText("Backing up 2 of 5 hikes…")).performClick()
        assertThat(opened).isEqualTo(SettingsCategory.BACKUP)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_ABOUT).performScrollTo().assertIsDisplayed().performClick()
        assertThat(opened).isEqualTo(SettingsCategory.ABOUT)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).assertIsDisplayed()
    }
}
