package app.openhikes.feature.community

import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.ui.components.HikeLineLookup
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
    fun aLandingLineRedrawsItsListingsTileAloneAndTheRowStillSaysOnlyItsText() {
        val gorge = CommunityTestFixtures.almbachklammTrail().toListing()
        val ridge = CommunityTestFixtures.gruensteinTrail().toListing()
        val lineState = mutableStateOf(emptyMap<String, HikeLineSketch>())
        val lines = HikeLineLookup<String> { lineState.value[it] }
        var listCompositions = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SideEffect { listCompositions += 1 }
                Surface {
                    CommunityBrowseScreen(
                        uiState = CommunityBrowseUiState(
                            phase = CommunityBrowsePhase.LOADED,
                            listings = listOf(gorge, ridge),
                            distanceUnit = DistanceUnit.METRIC
                        ),
                        searchQuery = "",
                        onSelectListing = {},
                        onOpenActiveHike = {},
                        onRetry = {},
                        lines = lines
                    )
                }
            }
        }
        lineAt(gorge.id).assertDoesNotExist()
        val spokenBefore = spokenRow(gorge.id)

        lineState.value = mapOf(gorge.id to requireNotNull(HikeLineSketch.fitRoute(gorge.route)))
        composeRule.waitForIdle()

        lineAt(gorge.id).assertExists()
        lineAt(ridge.id).assertDoesNotExist()
        assertThat(listCompositions).isEqualTo(1)
        assertThat(spokenRow(gorge.id)).isEqualTo(spokenBefore)
        assertThat(spokenBefore.first()).isEqualTo("Almbachklamm Trail")
        val row = composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(gorge.id))
        assertThat(row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)).isNull()
        row.assertHeightIsAtLeast(48.dp)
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

    @Test
    fun previewScreenScrubUpdatesReadoutAndAccessibleValueWithoutRecomposingDetail() {
        val baseTrail = CommunityTestFixtures.almbachklammTrail()
        val elevatedRoute = (0..100).map { idx ->
            RouteCoordinate(
                latitude = 47.70 + idx * 0.00101,
                longitude = 12.80,
                elevationMeters = 150.0 + idx * 4.0
            )
        }
        val profile = RouteProfile.from(elevatedRoute)
        val listing = baseTrail.toListing().copy(
            route = elevatedRoute,
            distanceMeters = profile.totalDistanceMeters
        )
        val stats = HikeRouteStatistics.from(listing.distanceMeters, elevatedRoute)
        val scrubDistance = mutableDoubleStateOf(0.0)
        var screenCompositions = 0

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SideEffect { screenCompositions += 1 }
                Surface {
                    CommunityTrailPreviewScreen(
                        uiState = CommunityTrailPreviewUiState(
                            listingId = listing.id,
                            phase = CommunityPreviewPhase.LOADED,
                            listing = listing,
                            route = elevatedRoute,
                            profile = profile,
                            statistics = stats,
                            hasFilledElevation = true
                        ),
                        scrubDistanceProvider = { scrubDistance.doubleValue },
                        onBack = {},
                        onRetry = {},
                        onScrubDistance = { scrubDistance.doubleValue = it },
                        onImport = {},
                        onRetryFailedPhotos = {},
                        onOpenPhoto = {},
                        onOpenUrl = {}
                    )
                }
            }
        }

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
        val readout = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_READOUT)
        chart.assertIsDisplayed()
        readout.assertIsDisplayed()
        val initialCompositions = screenCompositions

        fun readoutText(): String = readout.fetchSemanticsNode().children
            .flatMap { it.config[SemanticsProperties.Text] }
            .joinToString("") { it.text }

        chart.performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.8f, centerY))
            up()
        }
        composeRule.waitForIdle()
        val textAt80 = readoutText()
        val leftAt80 = readout.getUnclippedBoundsInRoot().left
        val spokenAt80 = chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        chart.performTouchInput {
            down(Offset(width * 0.75f, centerY))
            moveTo(Offset(width * 0.25f, centerY))
            up()
        }
        composeRule.waitForIdle()
        val textAt25 = readoutText()
        val leftAt25 = readout.getUnclippedBoundsInRoot().left
        val spokenAt25 = chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        assertThat(textAt25).isNotEqualTo(textAt80)
        assertThat(leftAt25).isLessThan(leftAt80)
        assertThat(spokenAt25).isNotEqualTo(spokenAt80)
        assertThat(screenCompositions).isEqualTo(initialCompositions)
    }

    private fun lineAt(listingId: String) =
        composeRule.onNodeWithTag(OpenHikesTestTags.communityRowLine(listingId), useUnmergedTree = true)

    private fun spokenRow(listingId: String): List<String> = composeRule
        .onNodeWithTag(OpenHikesTestTags.communityHikeRow(listingId))
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .map { it.text }
}
