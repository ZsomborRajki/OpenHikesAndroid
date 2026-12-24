package app.openhikes.feature.walks

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.testing.android.assertLibraryNoticeScrollsToItsEnd
import app.openhikes.core.ui.testing.LibraryStorageTestTags
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class WalkSummaryScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val walk = HikeWalk(
        id = "w1",
        hikeId = HikeId("h1"),
        startedAtEpochMillis = 1_767_268_800_000L,
        endedAtEpochMillis = 1_767_272_400_000L,
        distanceMeters = 2_500.0,
        durationSeconds = 3_600.0,
        coveredIntervals = listOf(0.0, 2_500.0),
        furthestDistanceMeters = 2_500.0,
        routeDistanceMeters = 5_000.0,
        endReason = TrailWalkEndReason.ENDED
    )

    @Test
    fun completionIsSpokenAndShowOnMapAndShareAreInTheHeader() {
        var showedOnMap = false
        var shared = false
        setSummary(
            state = summaryState(),
            onShowOnMap = { showedOnMap = true },
            onShare = { shared = true }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_COMPLETION)
            .assertIsDisplayed()
            .assertContentDescriptionContains("50 percent complete", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHOW_ON_MAP)
            .assertIsEnabled()
            .performClick()
        assertThat(showedOnMap).isTrue()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE)
            .assertIsEnabled()
            .performClick()
        assertThat(shared).isTrue()
    }

    @Test
    fun leadsWithTheTrailsGraphAndATouchOnItMovesTheTracker() {
        val profile = sampleProfile()
        var scrubbed: Double? = null
        setSummary(
            state = summaryState(
                graph = WalkSummaryGraph.Profile(profile, ElevationChartCoverage(listOf(0.0..2_500.0)))
            ),
            onScrubDistance = { scrubbed = it }
        )

        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertIsDisplayed()
        assertThat(chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription]).endsWith(", Hiked")

        chart.performTouchInput { click(Offset(width * 0.9f, centerY)) }
        composeRule.waitForIdle()
        assertThat(scrubbed).isNotNull()
        assertThat(scrubbed!!).isGreaterThan(profile.totalDistanceMeters / 2.0)
    }

    @Test
    fun aTrailWithNoHeightsKeepsTheBar() {
        setSummary(state = summaryState(graph = WalkSummaryGraph.Bar))

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_COMPLETION).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertDoesNotExist()
    }

    @Test
    fun theWalksOwnFiguresAreSpokenByTheirFullNames() {
        setSummary(state = summaryState())

        composeRule.onNode(hasContentDescription("Distance, ", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasContentDescription("Average Speed", substring = true)).assertIsDisplayed()
    }

    @Test
    fun showOnMapIsOffAndTheChangeExplainedWhenTheTrailChanged() {
        setSummary(state = summaryState().copy(isRouteChanged = true, canShowOnMap = false))

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHOW_ON_MAP)
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Show on Map")
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE).assertIsEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TRAIL_CHANGED).assertIsDisplayed()
    }

    @Test
    fun aHikeWithNoPhotosOffersToFindSome() {
        var foundPhotos = false
        setSummary(state = summaryState(), onFindPhotos = { foundPhotos = true })

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).performScrollToKey("photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PHOTO_STRIP).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_BUTTON).assertIsDisplayed().performClick()
        assertThat(foundPhotos).isTrue()
    }

    @Test
    fun theHikesPhotosOpenTheViewer() {
        val photo = HikePhoto(id = "p1", hikeId = walk.hikeId, capturedAtEpochMillis = walk.startedAtEpochMillis)
        var opened: String? = null
        setSummary(state = summaryState().copy(photos = listOf(photo)), onOpenPhoto = { opened = it })

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).performScrollToKey("photos")
        composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile(photo.id)).assertIsDisplayed().performClick()
        assertThat(opened).isEqualTo(photo.id)
    }

    @Test
    fun aWalkWhoseHikeIsGoneHasNoPhotosSection() {
        setSummary(state = summaryState().copy(hasHike = false, canShowOnMap = false))

        composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHOW_ON_MAP).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DISCOVERY_BUTTON).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h240dp", fontScale = 2.0f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Text of its real size.
    fun aWalkThatCouldNotBeOpenedSaysSoToTheEndInALowWindow() {
        setSummary(unopenedWalk)

        composeRule.assertLibraryNoticeScrollsToItsEnd()
    }

    @Test
    fun aWalkThatCouldNotBeOpenedSaysSo() {
        setSummary(unopenedWalk)

        composeRule.onNodeWithTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("This hike summary is no longer available.").assertDoesNotExist()
    }

    private val unopenedWalk =
        WalkSummaryUiState(hikeId = HikeId("h1"), walkId = "walk", isLoaded = true, isLibraryUnavailable = true)

    private fun setSummary(
        state: WalkSummaryUiState,
        onShowOnMap: () -> Unit = {},
        onShare: () -> Unit = {},
        onScrubDistance: (Double) -> Unit = {},
        onOpenPhoto: (String) -> Unit = {},
        onFindPhotos: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkSummaryScreen(
                    uiState = state,
                    onBack = {},
                    onShowOnMap = onShowOnMap,
                    onShare = onShare,
                    scrubDistanceProvider = { 1_000.0 },
                    onScrubDistance = onScrubDistance,
                    onOpenPhoto = onOpenPhoto,
                    onFindPhotos = onFindPhotos,
                    zoneId = ZoneId.of("UTC")
                )
            }
        }
    }

    private fun summaryState(graph: WalkSummaryGraph = WalkSummaryGraph.Bar) = WalkSummaryUiState(
        hikeId = walk.hikeId,
        walkId = walk.id,
        hikeTitle = "Thumsee Loop",
        walk = walk,
        graph = graph,
        figures = WalkShareFigures.from(walk, title = "", profile = null),
        trailAscentMeters = 180.0,
        canShowOnMap = true,
        canShare = true,
        hasHike = true,
        isLoaded = true
    )

    private fun sampleProfile(): RouteProfile = RouteProfile.from(
        (0..40).map { index ->
            RouteCoordinate(
                latitude = 47.70 + index * 0.0011,
                longitude = 12.80,
                elevationMeters = 500.0 + index * 5.0
            )
        }
    )
}
