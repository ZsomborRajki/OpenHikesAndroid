package app.openhikes.feature.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.testing.LibraryStorageTestTags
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
    fun aSearchOfHikesThatCouldNotBeOpenedSaysSoOnceSomethingIsTyped() {
        var state by mutableStateOf(MapSearchUiState(isLibraryUnavailable = true))
        showResults { state }
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()

        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).assertIsDisplayed()
    }

    /** The rows on screen before the hiker types would otherwise keep their place, with the notice above them. */
    @Test
    fun theNoticeComesIntoViewAboveTheTrailsNearHere() {
        var state by mutableStateOf(nearHereOfAnUnopenedLibrary())
        showResults { state }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()

        state = state.copy(query = "T")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()

        // And again for the next search.
        state = state.copy(query = "")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()
        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
    }

    @Test
    fun aListScrolledOnStaysWhereTheHikerLeftIt() {
        var state by mutableStateOf(nearHereOfAnUnopenedLibrary())
        showResults { state }
        val row = OpenHikesTestTags.communityHikeRow(state.nearbyCommunityListings[10].id)
        composeRule.onNode(hasScrollToKeyAction())
            .performScrollToKey("community-nearby-${state.nearbyCommunityListings[10].id}")
        val before = composeRule.onNodeWithTag(row).assertIsDisplayed().getUnclippedBoundsInRoot()

        state = state.copy(query = "Thumsee")
        composeRule.onNodeWithTag(row).assertIsDisplayed()
        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)

        // Once the notice is there, the hiker who scrolls past it is not brought back by the next letter.
        state = state.copy(query = "Thumsee L")
        assertThat(composeRule.onNodeWithTag(row).getUnclippedBoundsInRoot()).isEqualTo(before)
    }

    private fun nearHereOfAnUnopenedLibrary() = MapSearchUiState(
        isLibraryUnavailable = true,
        isBrowsingCommunity = true,
        nearbyCommunityListings = List(20) { index ->
            CommunityListing(
                id = "osm:r/$index",
                origin = CommunityOrigin.CURATED,
                title = "Nearby Ridge $index",
                distanceMeters = 6_000.0,
                trailhead = GeoCoordinate(47.62, 12.97),
                relationId = index.toLong()
            )
        }
    )

    private fun showResults(state: () -> MapSearchUiState) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchResultsPane(
                    uiState = state(),
                    onSelectHike = {},
                    onSelectCommunityListing = {},
                    onSelectPlace = {},
                    onSubmitQuery = {}
                )
            }
        }
    }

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
    fun communityRowsLeadWithTheirOwnLineAndATrailFoundByNameOnlyKeepsItsSymbol() {
        val route = listOf(
            RouteCoordinate(47.7215, 12.8250),
            RouteCoordinate(47.7160, 12.8330),
            RouteCoordinate(47.7090, 12.8360)
        )
        val matched = CommunityListing(
            id = "osm:r/1",
            origin = CommunityOrigin.CURATED,
            title = "Lattenberg Rundweg",
            distanceMeters = 8_600.0,
            trailhead = route.first().coordinate,
            route = route
        )
        val nameOnly = matched.copy(id = "osm:r/2", title = "Thumsee Uferweg", route = emptyList())
        val nearby = matched.copy(id = "osm:r/3", title = "Nesselgraben")
        val sketch = requireNotNull(HikeLineSketch.fitRoute(route))
        val lines = HikeLineLookup<String> { id -> sketch.takeIf { id != nameOnly.id } }

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchResultsPane(
                    uiState = MapSearchUiState(
                        query = "Rundweg",
                        matchingCommunityListings = listOf(matched, nameOnly),
                        isBrowsingCommunity = true,
                        nearbyCommunityListings = listOf(nearby)
                    ),
                    onSelectHike = {},
                    onSelectCommunityListing = {},
                    onSelectPlace = {},
                    onSubmitQuery = {},
                    communityLines = lines
                )
            }
        }

        lineAt(matched.id).assertExists()
        lineAt(nameOnly.id).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(nameOnly.id)).assertExists()
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-nearby-${nearby.id}")
        lineAt(nearby.id).assertExists()
    }

    @Test
    fun listedOnlyCommunitySearchRowShowsRouteNotLoadedInsteadOfZeroDistance() {
        val listedOnly = CommunityListing(
            id = "osm:r/10411",
            origin = CommunityOrigin.CURATED,
            title = "Almbachklamm Trail",
            distanceMeters = 0.0,
            trailhead = null,
            relationId = 10_411L
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchResultsPane(
                    uiState = MapSearchUiState(
                        query = "Almbachklamm",
                        matchingCommunityListings = listOf(listedOnly)
                    ),
                    onSelectHike = {},
                    onSelectCommunityListing = {},
                    onSelectPlace = {},
                    onSubmitQuery = {}
                )
            }
        }

        composeRule.onNodeWithText("Almbachklamm Trail").assertIsDisplayed()
        composeRule.onNodeWithText("Route not loaded", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("0 m", substring = true).assertDoesNotExist()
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

    private fun lineAt(listingId: String) =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowLine(listingId), useUnmergedTree = true)
}
