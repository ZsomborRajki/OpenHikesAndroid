package app.openhikes.feature.map

import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where the search results stand while they arrive in steps above a screen full of *Near Here* trails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapSearchResultsListStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var state by mutableStateOf(
        MapSearchUiState(isBrowsingCommunity = true, nearbyCommunityListings = trails("nearby", count = 20))
    )

    @Test
    fun aMatchingHikeComesIntoViewAboveTheTrailsNearHere() {
        showResults()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()

        state = state.copy(query = "Thumsee", matchingHikes = listOf(ThumseeLoop))

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(ThumseeLoop.id.value)).assertIsDisplayed()
    }

    @Test
    fun everyLaterStepOfAnAnswerComesIntoViewToo() {
        showResults()

        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).assertIsDisplayed()

        state = state.copy(placeSuggestions = listOf(Thumsee))
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).assertIsDisplayed()

        state = state.copy(matchingCommunityListings = trails("match", count = 12))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()

        // As a hike does that the watch hands over during the search.
        state = state.copy(matchingHikes = listOf(ThumseeLoop))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()
    }

    @Test
    fun aSearchEditedAndClearedWhileItsAnswerIsComingKeepsItsStart() {
        showResults()

        state = state.copy(query = "Thum", placeSuggestions = listOf(Thumsee))
        state = state.copy(query = "Thumsee", placeSuggestions = emptyList())
        state = state.copy(matchingCommunityListings = trails("match", count = 12))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()

        state = state.copy(query = "", matchingCommunityListings = emptyList())
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()

        state = state.copy(query = "L", matchingHikes = listOf(ThumseeLoop))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()
    }

    @Test
    fun theNoticeOfUnopenedHikesComesIntoViewLikeAnyResult() {
        state = state.copy(isLibraryUnavailable = true)
        showResults()

        state = state.copy(query = "T")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()

        // And again for the next search.
        state = state.copy(query = "")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()
        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
    }

    @Test
    fun aListTheHikerScrolledStaysOnItsRowsWhenMoreLandsAboveThem() {
        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        showResults()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).assertDoesNotExist()
        val row = OpenHikesTestTags.communityHikeRow("nearby-12")
        val before = composeRule.onNodeWithTag(row).assertIsDisplayed().getUnclippedBoundsInRoot()

        state = state.copy(matchingCommunityListings = trails("match", count = 3))
        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)

        state = state.copy(matchingHikes = listOf(ThumseeLoop), isLibraryUnavailable = true)
        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)

        // The search is the same one with a space after it.
        state = state.copy(query = "Thumsee ")
        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    @Test
    fun aListScrolledBackToItsStartShowsWhatLandsThere() {
        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        showResults()
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-nearby-10")
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("place-0-${Thumsee.id}")

        state = state.copy(matchingCommunityListings = trails("match", count = 12))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
    }

    /** A finger resting on the list has scrolled nothing, and what lands then is not to be missed either. */
    @Test
    fun aListHeldAtItsStartShowsWhatLandsThere() {
        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        showResults()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(x = 0f, y = 40f)) }
        }

        state = state.copy(matchingCommunityListings = trails("match", count = 12))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).performTouchInput { up() }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
        state = state.copy(matchingHikes = listOf(ThumseeLoop))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()
    }

    @Test
    fun aNewSearchShowsItsResultsFromTheirStartHoweverFarTheLastOneWasScrolled() {
        showResults()
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-nearby-10")

        state = state.copy(query = "Thum", matchingHikes = listOf(ThumseeLoop))
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()

        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-nearby-10")
        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()

        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-nearby-10")
        state = state.copy(query = "", matchingHikes = emptyList())
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()
    }

    /** Out of the list it would no longer be there for the screen reader to be on. */
    @Test
    fun theRowAScreenReaderIsOnIsNotPushedOutByWhatLandsLater() {
        turnScreenReaderOn()
        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        showResults()
        val place = composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0))
        moveScreenReaderTo(place)
        val before = place.assertIsDisplayed().getUnclippedBoundsInRoot()

        state = state.copy(matchingCommunityListings = trails("match", count = 25))
        assertThat(place.assertIsDisplayed().getUnclippedBoundsInRoot()).isEqualTo(before)

        // The hiker never left the start, and goes back to it with the next search.
        state = state.copy(query = "Thumsee L")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
    }

    @Test
    fun aScreenReaderAtTheSearchFieldMissesNothingThatLands() {
        turnScreenReaderOn()
        showResults()
        moveScreenReaderTo(composeRule.onNodeWithTag(SEARCH_FIELD))

        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).assertIsDisplayed()

        state = state.copy(matchingCommunityListings = trails("match", count = 25))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
    }

    /** Reached with Tab, which scrolls nothing while the row is in sight. */
    @Test
    fun theRowAKeyboardIsOnIsNotPushedOutByWhatLandsLater() {
        state = state.copy(query = "Thumsee", placeSuggestions = listOf(Thumsee))
        showResults()
        val place = composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).onChild()
        place.requestFocus().assertIsFocused()
        val before = place.getUnclippedBoundsInRoot()

        state = state.copy(matchingCommunityListings = trails("match", count = 25))
        place.assertIsDisplayed().assertIsFocused()
        assertThat(place.getUnclippedBoundsInRoot()).isEqualTo(before)

        state = state.copy(query = "Thumsee L")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
    }

    @Test
    fun aRecreatedScreenComesBackWhereTheHikerWas() {
        state = state.copy(query = "Thumsee", matchingHikes = listOf(ThumseeLoop))
        val recreation = StateRestorationTester(composeRule)
        recreation.setContent { SearchWithResults() }
        val row = OpenHikesTestTags.communityHikeRow("nearby-10")
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-nearby-10")
        val before = composeRule.onNodeWithTag(row).assertIsDisplayed().getUnclippedBoundsInRoot()

        recreation.emulateSavedInstanceStateRestore()

        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    private fun showResults() = composeRule.setContent { SearchWithResults() }

    @Composable
    private fun SearchWithResults() {
        OpenHikesTheme(dynamicColor = false) {
            Column {
                Text(text = state.query, modifier = Modifier.fillMaxWidth().height(64.dp).testTag(SEARCH_FIELD))
                MapSearchResultsPane(
                    uiState = state,
                    onSelectHike = {},
                    onSelectCommunityListing = {},
                    onSelectPlace = {},
                    onSubmitQuery = {}
                )
            }
        }
    }

    private fun turnScreenReaderOn() {
        val manager = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
    }

    /** Asks for the focus as TalkBack does. */
    private fun moveScreenReaderTo(interaction: SemanticsNodeInteraction) {
        val node = interaction.fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        composeRule.runOnIdle {
            val action = AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
            assertThat(view.accessibilityNodeProvider.performAction(node.id, action, null)).isTrue()
        }
    }

    private companion object {
        const val SEARCH_FIELD = "search-field"
        val ThumseeLoop = HikeSummary(
            id = HikeId("h-1"),
            title = "Thumsee Loop",
            distanceMeters = 5_200.0,
            dateEpochMillis = 1_767_225_600_000L
        )
        val Thumsee = MapPlaceSuggestion(
            id = "place-1",
            title = "Thumsee",
            subtitle = "Bad Reichenhall, Bavaria, Germany",
            coordinate = GeoCoordinate(47.7215, 12.8250)
        )

        fun trails(prefix: String, count: Int): List<CommunityListing> = List(count) { index ->
            CommunityListing(
                id = "$prefix-$index",
                origin = CommunityOrigin.CURATED,
                title = "Ridge $index",
                distanceMeters = 6_000.0,
                trailhead = GeoCoordinate(47.62, 12.97),
                relationId = index.toLong()
            )
        }
    }
}
