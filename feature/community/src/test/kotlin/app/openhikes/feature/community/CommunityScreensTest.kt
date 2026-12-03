package app.openhikes.feature.community

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun browseScreenDisplaysCuratedSubtitleWithoutAuthorAndShowsOsmCreditConditionally() {
        val listing = CommunityTestFixtures.almbachklammTrail().toListing()
        var tappedListingId: String? = null
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommunityBrowseScreen(
                        uiState = CommunityBrowseUiState(
                            phase = CommunityBrowsePhase.LOADED,
                            listings = listOf(listing),
                            areaName = "Berchtesgaden",
                            distanceUnit = DistanceUnit.METRIC
                        ),
                        searchQuery = "",
                        onSelectListing = { tappedListingId = it.id },
                        onOpenActiveHike = {},
                        onRetry = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Near Berchtesgaden").assertIsDisplayed()
        composeRule.onNodeWithText("Almbachklamm Trail").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT).assertIsDisplayed()
        composeRule.onNodeWithText("by ", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(listing.id)).performClick()
        assertThat(tappedListingId).isEqualTo(listing.id)
    }

    @Test
    fun previewScreenDisplaysElevationCreditTrailFactsCommonsAttributionAndDirectImport() {
        val baseTrail = CommunityTestFixtures.almbachklammTrail()
        val elevatedRoute = baseTrail.route.mapIndexed { idx, pt ->
            RouteCoordinate(pt.latitude, pt.longitude, elevationMeters = 560.0 + idx * 45.0)
        }
        val listing = baseTrail.toListing().copy(route = elevatedRoute)
        val profile = RouteProfile.from(elevatedRoute)
        val stats = HikeRouteStatistics.from(listing.distanceMeters, elevatedRoute)
        val photos = CommunityTestFixtures.sampleCommonsPhotos()
        var imported = false

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommunityTrailPreviewScreen(
                        uiState = CommunityTrailPreviewUiState(
                            listingId = listing.id,
                            phase = CommunityPreviewPhase.LOADED,
                            listing = listing,
                            route = elevatedRoute,
                            profile = profile,
                            statistics = stats,
                            hasFilledElevation = true,
                            photos = photos
                        ),
                        scrubDistanceProvider = { 0.0 },
                        onBack = {},
                        onRetry = {},
                        onScrubDistance = {},
                        onImport = { imported = true },
                        onRetryFailedPhotos = {},
                        onOpenPhoto = {},
                        onOpenUrl = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_ELEVATION_ATTRIBUTION)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Elevation from ${ElevationCredit.SOURCE_NAME}.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTOS_HEADING).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_COMMONS_ATTRIBUTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_TRAIL_FACTS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_ATTRIBUTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).performClick()
        assertThat(imported).isTrue()
    }

    @Test
    fun photoViewerAndCommonsPhotoScreensExposeCreditsActionsAndGroupTiles() {
        val photos = CommunityTestFixtures.sampleCommonsPhotos()
        val group = CommonsAreaPhotoGroup(id = "group:9001", coordinate = photos.first().coordinate, photos = photos)
        var openedPhotoId: String? = null

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommonsPhotoGroupScreen(
                        group = group,
                        onBack = {},
                        onOpenPhoto = { openedPhotoId = it.id }
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_SCREEN).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_ATTRIBUTION).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.commonsPhotoGroupTile(0)).performClick()
        assertThat(openedPhotoId).isEqualTo(photos.first().id)
    }
}
