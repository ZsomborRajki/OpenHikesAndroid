package app.openhikes.feature.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapSearchResultsPaneTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersAllUnifiedSectionsAndDispatchesSelectionCallbacks() {
        val hike = HikeSummary(
            id = HikeId("h-1"),
            title = "Thumsee Loop",
            distanceMeters = 5_200.0,
            dateEpochMillis = 1_767_225_600_000L
        )
        val communityTrail = CommunityListing(
            id = "osm:r/4811001",
            origin = CommunityOrigin.CURATED,
            title = "Thumsee Ridge Path",
            distanceMeters = 7_400.0,
            trailhead = GeoCoordinate(47.721, 12.825),
            relationId = 4_811_001L
        )
        val place = MapPlaceSuggestion(
            id = "place-1",
            title = "Thumsee",
            subtitle = "Bad Reichenhall, Bavaria, Germany",
            coordinate = GeoCoordinate(47.7215, 12.8250)
        )
        var selectedHike: HikeId? = null
        var selectedListing: CommunityListing? = null
        var selectedPlace: MapPlaceSuggestion? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchResultsPane(
                    uiState = MapSearchUiState(
                        query = "Thumsee",
                        matchingHikes = listOf(hike),
                        matchingCommunityListings = listOf(communityTrail),
                        placeSuggestions = listOf(place),
                        importedHikesByListingId = mapOf(communityTrail.id to hike.id)
                    ),
                    onSelectHike = { selectedHike = it },
                    onSelectCommunityListing = { selectedListing = it },
                    onSelectPlace = { selectedPlace = it },
                    onSubmitQuery = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_PLACES_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).assertDoesNotExist()
        composeRule.onNodeWithText("Saved").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hike.id.value)).performClick()
        assertThat(selectedHike).isEqualTo(hike.id)

        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(communityTrail.id)).performClick()
        assertThat(selectedListing).isEqualTo(communityTrail)

        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("place-0-${place.id}")
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).performClick()
        assertThat(selectedPlace).isEqualTo(place)
    }

    @Test
    fun fallbackRowShowsWhenOnlyNearHereListingsExistAndHidesPlacesHeaderWhenPlacesAlone() {
        val nearby = CommunityListing(
            id = "osm:r/99",
            origin = CommunityOrigin.CURATED,
            title = "Nearby Ridge",
            distanceMeters = 6_000.0,
            trailhead = GeoCoordinate(47.62, 12.97),
            relationId = 99L
        )
        var submitted = false
        var state by mutableStateOf(
            MapSearchUiState(
                query = "Watzmann",
                isBrowsingCommunity = true,
                nearbyCommunityListings = listOf(nearby)
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchResultsPane(
                    uiState = state,
                    onSelectHike = {},
                    onSelectCommunityListing = {},
                    onSelectPlace = {},
                    onSubmitQuery = { submitted = true }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).performClick()
        assertThat(submitted).isTrue()

        state = MapSearchUiState(
            query = "Watzmann",
            placeSuggestions = listOf(
                MapPlaceSuggestion(
                    id = "w1",
                    title = "Watzmann",
                    subtitle = "Berchtesgaden Alps",
                    coordinate = GeoCoordinate(47.5546, 12.9221)
                )
            )
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_PLACES_HEADER).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).assertIsDisplayed()
    }

    @Test
    fun failureDialogRendersSpecificCopyAndDismisses() {
        var failure by mutableStateOf<MapSearchFailure?>(MapSearchFailure(MapSearchFailureReason.OFFLINE))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                failure?.let { current ->
                    MapSearchFailureDialog(failure = current, onDismiss = { failure = null })
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t search for places.").assertIsDisplayed()
        composeRule.onNodeWithText(
            "You appear to be offline. Saved hikes and downloaded maps still work."
        ).assertIsDisplayed()

        failure = MapSearchFailure(MapSearchFailureReason.THROTTLED)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("The map search service is busy. Try again in a moment.").assertIsDisplayed()

        failure = MapSearchFailure(MapSearchFailureReason.NO_RESULTS)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No places matched that search.").assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DISMISS).performClick()
        assertThat(failure).isNull()
    }
}
