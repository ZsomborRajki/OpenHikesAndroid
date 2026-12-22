package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.android.LiveRegionReadings
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What TalkBack is given when a change of route style did not save. */
@RunWith(RobolectricTestRunner::class)
class RouteStyleErrorBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aChangeThatDidNotSaveIsReadOutOnceAndAgainWhenTheNextFailsToo() {
        var uiState by mutableStateOf(RouteStyleUiState(hikeId = HikeId("h1"), isLoaded = true))
        val readings = LiveRegionReadings(composeRule)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RouteStyleScreen(
                    uiState = uiState,
                    onBack = {},
                    onTintSelected = {},
                    onBorderSelected = {},
                    onWidthChanged = {},
                    onPatternSelected = {}
                )
            }
        }
        assertThat(readings.next()).isEmpty()

        uiState = uiState.copy(hasSaveError = true, saveFailureCount = 1)
        composeRule.onNodeWithText(SAVE_FAILED)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertThat(readings.next()).containsExactly(SAVE_FAILED)

        uiState = uiState.copy(tintHex = "#D85A17", widthDp = 7.0)
        assertThat(readings.next()).isEmpty()

        uiState = uiState.copy(saveFailureCount = 2)
        assertThat(readings.next()).containsExactly(SAVE_FAILED)
    }

    private companion object {
        const val SAVE_FAILED = "Couldn’t save your changes. Please try again."
    }
}
