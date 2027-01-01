package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryDistanceHighlight
import app.openhikes.core.model.LibraryDistanceHighlight.Standing
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryDistanceHighlightCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun twoYearsMoreThanFivePercentApartThatRoundToOneFigureAreCalledLevel() {
        // 1.14 km and 1.06 km: 7 % apart, so the model says ahead, but both are written "1.1 km".
        var unit by mutableStateOf(DistanceUnit.METRIC)
        val highlight = LibraryDistanceHighlight(
            standing = Standing.AHEAD,
            thisYearMeters = 1_140.0,
            lastYearMeters = 1_060.0
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryDistanceHighlightCard(
                    highlight = highlight,
                    thisYear = HighlightYear(name = "2026", meters = 1_140.0, share = highlight.thisYearShare),
                    lastYear = HighlightYear(name = "2025", meters = 1_060.0, share = highlight.lastYearShare),
                    distanceUnit = unit
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_HIGHLIGHT).assertContentDescriptionEquals(
            "So far this year, you’ve hiked 1.1 kilometers, about as far as by this day last year (1.1 kilometers)."
        )
        composeRule.onNodeWithText("about as far as", substring = true, useUnmergedTree = true).assertExists()

        // In miles, 0.71 and 0.66 are both written "0.7 mi".
        unit = DistanceUnit.IMPERIAL
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_HIGHLIGHT).assertContentDescriptionEquals(
            "So far this year, you’ve hiked 0.7 miles, about as far as by this day last year (0.7 miles)."
        )
    }

    @Test
    fun figuresThatDifferWhenWrittenKeepTheModelsStanding() {
        val highlight = LibraryDistanceHighlight(
            standing = Standing.BEHIND,
            thisYearMeters = 1_000.0,
            lastYearMeters = 1_200.0
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryDistanceHighlightCard(
                    highlight = highlight,
                    thisYear = HighlightYear(name = "2026", meters = 1_000.0, share = highlight.thisYearShare),
                    lastYear = HighlightYear(name = "2025", meters = 1_200.0, share = highlight.lastYearShare),
                    distanceUnit = DistanceUnit.METRIC
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_HIGHLIGHT).assertContentDescriptionEquals(
            "So far this year, you’ve hiked 1.0 kilometers, not as far as by this day last year (1.2 kilometers)."
        )
    }
}
