package app.openhikes.feature.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.LiveRegionReadings
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a hiker sees, and TalkBack is given, when a choice in Map Modes did not save. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h400dp")
class MapModesSaveErrorBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aChoiceThatDidNotSaveIsReadOutHoweverFarTheListIsScrolledAndAgainWhenTheNextFailsToo() {
        var uiState by mutableStateOf(MapModesUiState())
        val readings = LiveRegionReadings(composeRule)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesScreen(
                    uiState = uiState,
                    onClose = {},
                    onSelectStyle = {},
                    onSetShowsHikingRoutes = {},
                    onOpenOfflineMaps = {},
                    onOpenUrl = {}
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("footer")
        readings.next()

        uiState = uiState.copy(saveError = true, saveFailureCount = 1)
        assertThat(readings.next()).containsExactly(SAVE_FAILED)
        composeRule.onNodeWithText(SAVE_FAILED)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        uiState = uiState.copy(showsHikingRoutes = !uiState.showsHikingRoutes)
        assertThat(readings.next()).isEmpty()

        uiState = uiState.copy(saveFailureCount = 2)
        assertThat(readings.next()).containsExactly(SAVE_FAILED)
    }

    private companion object {
        const val SAVE_FAILED = "Couldn’t save your map preference."
    }
}
