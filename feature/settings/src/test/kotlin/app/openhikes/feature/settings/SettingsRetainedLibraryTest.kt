package app.openhikes.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRetainedLibraryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun removingOriginalLibraryFilesRequiresConfirmation() {
        var retainedLibrary by mutableStateOf(RetainedLibraryState())
        var removalRequests = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = SettingsUiState(
                        appVersion = "0.1.0 (1)",
                        isLoaded = true,
                        retainedLibrary = retainedLibrary
                    ),
                    onClose = {},
                    onDistanceUnitChange = {},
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

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("backup")
        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
        retainedLibrary = RetainedLibraryState(hasFiles = true)

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performScrollTo().performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        assertThat(removalRequests).isEqualTo(0)

        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).performClick()
        composeRule.onNodeWithTag(LibraryStorageTestTags.CONFIRM_REMOVE_RETAINED_LIBRARY).performClick()
        assertThat(removalRequests).isEqualTo(1)
        composeRule.onNodeWithTag(LibraryStorageTestTags.REMOVE_RETAINED_LIBRARY).assertDoesNotExist()
    }
}
