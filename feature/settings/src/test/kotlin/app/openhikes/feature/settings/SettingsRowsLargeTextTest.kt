package app.openhikes.feature.settings

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.assertWordsAreWhole
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two Settings rows with words at both ends keep both readable at large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the words have to fill the row.
class SettingsRowsLargeTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "fr-w360dp-h800dp-port", fontScale = 2f)
    fun offlineMapsKeepsItsTitleInFrench() = assertOfflineMapsIsWhole()

    @Test
    @Config(qualifiers = "uk-w360dp-h800dp-port", fontScale = 2f)
    fun offlineMapsKeepsItsTitleInUkrainian() = assertOfflineMapsIsWhole()

    @Test
    @Config(qualifiers = "pt-rPT-w360dp-h800dp-port", fontScale = 2f)
    fun offlineMapsKeepsItsTitleInPortuguese() = assertOfflineMapsIsWhole()

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-port", fontScale = 2f)
    fun offlineMapsKeepsItsTitleInGerman() = assertOfflineMapsIsWhole()

    @Test
    @Config(qualifiers = "el-w360dp-h800dp-port", fontScale = 2f)
    fun theMotionSensorsExplanationIsNoRibbonInGreek() {
        show(
            SettingsCategory.HIKING,
            SettingsUiState(
                isLoaded = true,
                motionSensors = MotionSensorsSetting(isSupported = true, isGranted = false)
            )
        )

        val row = OpenHikesTestTags.MOTION_SENSORS_ROW
        composeRule.onNodeWithTag(row).performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        assertWhole(row, R.string.settings_motion_sensors_title)
        composeRule.onNode(textIn(row, R.string.settings_motion_sensors_summary_not_allowed), useUnmergedTree = true)
            .assertWidthIsAtLeast(160.dp)
            .assertWordsAreWhole()
        assertWhole(row, R.string.settings_motion_sensors_allow)
    }

    private fun assertOfflineMapsIsWhole() {
        show(SettingsCategory.STORAGE, SettingsUiState(isLoaded = true, offlineInstalledBytes = 0L))

        val row = OpenHikesTestTags.SETTINGS_STORAGE_OFFLINE_MAPS
        composeRule.onNodeWithTag(row).performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        assertWhole(row, R.string.settings_offline_maps_title)
        assertWhole(row, R.string.settings_offline_maps_empty)
    }

    private fun assertWhole(row: String, text: Int) {
        composeRule.onNode(textIn(row, text), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertWordsAreWhole()
    }

    private fun textIn(row: String, text: Int) =
        hasText(RuntimeEnvironment.getApplication().getString(text)) and hasAnyAncestor(hasTestTag(row))

    private fun show(category: SettingsCategory, uiState: SettingsUiState) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsCategoryScreen(
                    category = category,
                    uiState = uiState,
                    onBack = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {}
                )
            }
        }
    }
}
