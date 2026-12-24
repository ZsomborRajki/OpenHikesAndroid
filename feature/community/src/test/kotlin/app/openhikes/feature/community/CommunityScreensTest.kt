package app.openhikes.feature.community

import android.content.Context
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableDoubleState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.android.ElevationCursorPictures
import app.openhikes.core.testing.android.ElevationScrubReadings
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var appRuns: ComposableRunWatch? = null

    @After
    fun tearDown() {
        appRuns?.close()
    }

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
    fun browseScreenDistinguishesListedOnlyRowWithoutInventingDistance() {
        val listedOnly = CommunityTestFixtures.almbachklammTrail()
            .copy(route = emptyList(), distanceMeters = 0.0, trailhead = null)
            .toListing()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommunityBrowseScreen(
                        uiState = CommunityBrowseUiState(
                            phase = CommunityBrowsePhase.LOADED,
                            listings = listOf(listedOnly),
                            distanceUnit = DistanceUnit.METRIC
                        ),
                        searchQuery = "",
                        onSelectListing = {},
                        onOpenActiveHike = {},
                        onRetry = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Almbachklamm Trail").assertIsDisplayed()
        composeRule.onNodeWithText("Route not loaded", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("0 m", substring = true).assertDoesNotExist()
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
        var weatherAbout: WeatherSubject? = null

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
                        onOpenUrl = {},
                        weatherChip = { about ->
                            SideEffect { weatherAbout = about }
                            Text("12°")
                        }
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

        // The header's weather is about the midpoint the shell asks for while this trail is open.
        composeRule.onNodeWithText("12°").assertIsDisplayed()
        assertThat(weatherAbout)
            .isEqualTo(WeatherSubject.Place(elevatedRoute[elevatedRoute.size / 2].coordinate, listing.title))
    }

    @Test
    fun aFailedSaveCountsAsSeenOnlyOnceItsWordsAreOnScreen() {
        val listing = CommunityTestFixtures.almbachklammTrail().toListing()
        var seenCount = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                // The page's other Save button is at its top, and the words are at its end.
                Surface {
                    CommunityTrailPreviewScreen(
                        uiState = CommunityTrailPreviewUiState(
                            listingId = listing.id,
                            phase = CommunityPreviewPhase.LOADED,
                            listing = listing,
                            route = listing.route,
                            photos = CommunityTestFixtures.sampleCommonsPhotos(),
                            importError = true
                        ),
                        scrubDistanceProvider = { 0.0 },
                        onBack = {},
                        onRetry = {},
                        onScrubDistance = {},
                        onImport = {},
                        onRetryFailedPhotos = {},
                        onOpenPhoto = {},
                        onOpenUrl = {},
                        onSaveResultSeen = { seenCount += 1 }
                    )
                }
            }
        }
        val words = composeRule.onNodeWithText("Couldn’t save this hike to your library.")
        words.assertIsNotDisplayed()
        assertThat(seenCount).isEqualTo(0)

        words.performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        assertThat(seenCount).isEqualTo(1)
    }

    @Test
    fun aTrailIsNotOfferedToALibraryThatCouldNotBeOpened() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommunityPreviewImportSection(
                    isSaved = false,
                    isImporting = false,
                    importError = false,
                    failedPhotoCount = 0,
                    isRetryingPhotos = false,
                    onImport = {},
                    onRetryFailedPhotos = {},
                    isLibraryUnavailable = true
                )
            }
        }

        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun aRetryThatLeavesPhotosMissingIsSaidBesideItsButton() {
        var hasFailed by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommunityPreviewImportSection(
                        isSaved = true,
                        isImporting = false,
                        importError = false,
                        failedPhotoCount = 2,
                        isRetryingPhotos = false,
                        onImport = {},
                        onRetryFailedPhotos = {},
                        photoRetryFailed = hasFailed
                    )
                }
            }
        }
        composeRule.onNodeWithText(RETRY_FAILED).assertDoesNotExist()

        hasFailed = true

        composeRule.onNodeWithText(RETRY_FAILED).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_RETRY_PHOTOS).assertIsEnabled()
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
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real pixels, so the drawn cursor can be found.
    fun previewScrubMovesCursorReadoutAndSpokenValueComposingOnlyTheReadoutLabel() {
        val elevatedRoute = (0..100).map { idx ->
            RouteCoordinate(
                latitude = 47.70 + idx * 0.00101,
                longitude = 12.80,
                elevationMeters = 150.0 + idx * 4.0
            )
        }
        val profile = RouteProfile.from(elevatedRoute)
        val scrubDistance = mutableDoubleStateOf(0.0)
        setScrubbablePreview(elevatedRoute, profile, scrubDistance)

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertIsDisplayed()
        val readout = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_READOUT).assertIsDisplayed()
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val chartWidth = chart.fetchSemanticsNode().size.width
        composeRule.waitForIdle()

        // One unbroken drag, read at two points along it.
        val runs = ComposableRunWatch.open(APP_PACKAGE).also { watch -> appRuns = watch }
        chart.performTouchInput { down(Offset(width * 0.15f, centerY)) }
        val readings = listOf(0.3f, 0.8f).map { fraction ->
            chart.performTouchInput { moveTo(Offset(width * fraction, centerY)) }
            composeRule.waitForIdle()
            val distance = ElevationScrubReadings.distanceUnder(profile, fraction)
            assertThat(scrubDistance.doubleValue).isWithin(METERS_TOLERANCE).of(distance)
            assertThat(readout.readoutText())
                .isEqualTo(ElevationScrubReadings.readout(profile, distance, DistanceUnit.METRIC))
            assertThat(chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
                .isEqualTo(ElevationScrubReadings.spokenPosition(resources, profile, distance, DistanceUnit.METRIC))
            readout.getUnclippedBoundsInRoot().left to chart.captureToImage()
        }
        chart.performTouchInput { up() }
        composeRule.waitForIdle()
        runs.close()

        ElevationCursorPictures.assertCursorMoved(
            before = readings[0].second,
            after = readings[1].second,
            fromX = chartWidth * 0.3f,
            toX = chartWidth * 0.8f,
            density = composeRule.density.density
        )
        assertThat(readings[1].first).isGreaterThan(readings[0].first)
        // Only the readout's label composes again; the preview, the chart and its plot are left alone.
        assertThat(runs.runs.filterNot { run -> run.startsWith(READOUT_LABEL) }).isEmpty()
    }

    /** The preview as its route shows it, scrubbed through [scrubDistance] the way the route's view model holds it. */
    private fun setScrubbablePreview(
        route: List<RouteCoordinate>,
        profile: RouteProfile,
        scrubDistance: MutableDoubleState
    ) {
        val listing = CommunityTestFixtures.almbachklammTrail().toListing().copy(
            route = route,
            distanceMeters = profile.totalDistanceMeters
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Surface {
                    CommunityTrailPreviewScreen(
                        uiState = CommunityTrailPreviewUiState(
                            listingId = listing.id,
                            phase = CommunityPreviewPhase.LOADED,
                            listing = listing,
                            route = route,
                            profile = profile,
                            statistics = HikeRouteStatistics.from(listing.distanceMeters, route),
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

    private fun SemanticsNodeInteraction.readoutText(): String = fetchSemanticsNode().children
        .flatMap { child -> child.config[SemanticsProperties.Text] }
        .joinToString("") { text -> text.text }

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val READOUT_LABEL = "app.openhikes.core.ui.components.ElevationReadoutBadge"
        const val METERS_TOLERANCE = 0.5
        const val RETRY_FAILED = "Some photos couldn’t be added. Try adding them again."
    }
}
