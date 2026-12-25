package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The one *Search This Area* pill, as community trails and a places search each put it over the map. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-port")
class SearchThisAreaPillTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var searches = 0

    @Test
    fun aTapSearchesForTheOneThatPutThePillUp() {
        var placesSearches = 0
        var isPlacesSearch by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme {
                if (isPlacesSearch) {
                    SearchAreaPillOverlay(
                        pill = MapSearchAreaPillState(isVisible = true, onSearchArea = { placesSearches += 1 }),
                        topStartPadding = 0.dp,
                        topPadding = 0.dp
                    )
                } else {
                    CommunityPill(MapCommunitySearchPillState(isVisible = true))
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA).performClick()
        assertThat(searches).isEqualTo(1)
        assertThat(placesSearches).isEqualTo(0)

        isPlacesSearch = true
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA).assertDoesNotExist()
        assertThat(searches).isEqualTo(1)
        assertThat(placesSearches).isEqualTo(1)
    }

    @Test
    fun aSearchUnderWayIsSaidAndTakesNoTap() {
        // Told that it is enabled all the same: a search that is out is reason enough to take no tap.
        var pill by mutableStateOf(MapCommunitySearchPillState(isVisible = true, isEnabled = true, isSearching = true))
        composeRule.setContent { OpenHikesTheme { CommunityPill(pill) } }
        val node = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA)

        node.assertIsNotEnabled().assertTextEquals("Searching…").performTouchInput { click(center) }
        assertThat(searches).isEqualTo(0)

        pill = pill.copy(isSearching = false, isEnabled = false)
        node.assertIsNotEnabled().assertTextEquals("Search This Area").performTouchInput { click(center) }
        assertThat(searches).isEqualTo(0)

        pill = pill.copy(isEnabled = true)
        node.assertIsEnabled().performTouchInput { click(center) }
        assertThat(searches).isEqualTo(1)
    }

    @Test
    fun theNoticeStandsUnderThePillAndLeavesItInItsPlace() {
        var dismissals = 0
        var pill by mutableStateOf(MapCommunitySearchPillState(isVisible = true))
        composeRule.setContent { OpenHikesTheme { CommunityPill(pill, onDismissNotice = { dismissals += 1 }) } }
        val button = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA)
        val notice = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE)
        val alone = button.getUnclippedBoundsInRoot()
        notice.assertDoesNotExist()

        pill = pill.copy(notice = CuratedTrailNotice.NoTrails)

        assertThat(button.getUnclippedBoundsInRoot().top).isEqualTo(alone.top)
        assertThat(notice.getUnclippedBoundsInRoot().top).isAtLeast(alone.bottom)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE_DISMISS).performClick()
        assertThat(dismissals).isEqualTo(1)
        assertThat(searches).isEqualTo(0)
    }

    @Test
    fun whatIsMovedDownForThePillStartsBelowIt() {
        composeRule.setContent { OpenHikesTheme { CommunityPill(MapCommunitySearchPillState(isVisible = true)) } }

        val bounds = composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA).getUnclippedBoundsInRoot()

        assertThat(TOP_PADDING + SearchThisAreaPillClearance).isAtLeast(bounds.bottom)
    }

    @Composable
    private fun CommunityPill(pill: MapCommunitySearchPillState, onDismissNotice: () -> Unit = {}) {
        CommunitySearchPillOverlay(
            chrome = MapCommunityChromeState(
                searchPill = { pill },
                onSearchThisArea = { searches += 1 },
                onDismissNotice = onDismissNotice
            ),
            topStartPadding = 16.dp,
            topPadding = TOP_PADDING
        )
    }

    private companion object {
        val TOP_PADDING = 24.dp
    }
}
