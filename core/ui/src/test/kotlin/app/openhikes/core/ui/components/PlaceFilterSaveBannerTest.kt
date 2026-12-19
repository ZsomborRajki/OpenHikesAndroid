package app.openhikes.core.ui.components

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaceFilterSaveBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun singleFailedSymbolNamesCategoryAnnouncesPolitelyAndDispatchesActions() {
        var retried = 0
        var dismissed = 0

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceFilterSaveBanner(
                    failedSymbols = setOf(TrailPlaceSymbol.SUMMIT),
                    onRetry = { retried++ },
                    onDismiss = { dismissed++ }
                )
            }
        }

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        ).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_FILTER_SAVE_ERROR)
            .assertIsDisplayed()
            .assertTextContains("Summits", substring = true)

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_FILTER_SAVE_RETRY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_FILTER_SAVE_DISMISS).performClick()

        assertThat(retried).isEqualTo(1)
        assertThat(dismissed).isEqualTo(1)
    }

    @Test
    fun multipleFailedSymbolsUsesCombinedMessage() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceFilterSaveBanner(
                    failedSymbols = setOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.WATER),
                    onRetry = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.PLACE_FILTER_SAVE_ERROR)
            .assertIsDisplayed()
            .assertTextContains("Couldn’t save your changes.", substring = true)
    }
}
