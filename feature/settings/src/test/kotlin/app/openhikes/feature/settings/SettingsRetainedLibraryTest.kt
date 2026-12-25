package app.openhikes.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class SettingsRetainedLibraryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w320dp-h360dp", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun removingOriginalLibraryFilesRequiresConfirmation() {
        var retainedLibrary by mutableStateOf(RetainedLibraryState())
        var removalRequests = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = SettingsCategory.BACKUP,
                    uiState = SettingsUiState(
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        retainedLibrary = retainedLibrary
                    ),
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onDeleteRetainedLibrary = {
                        removalRequests += 1
                        retainedLibrary = RetainedLibraryState()
                    }
                )
            }
        }

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
        retainedLibrary = RetainedLibraryState(hasFiles = true)

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performScrollTo().performClick()
        composeRule.onNodeWithText("Permanently remove the original databases", substring = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertThat(removalRequests).isEqualTo(0)

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performClick()
        composeRule.onNodeWithTag(LibraryStorageTestTags.CONFIRM_REMOVE_RETAINED_LIBRARY).performClick()
        assertThat(removalRequests).isEqualTo(1)
        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
    }
}
