package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.ElevationScenarios
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.android.ElevationCursorPictures
import app.openhikes.core.testing.android.ElevationScrubReadings
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class CommunityJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var hikeRepository: HikeRepository

    private var appRuns: ComposableRunWatch? = null

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        appRuns?.close()
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun hidesCommunityChipInUnrelatedUiTests() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = null)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertDoesNotExist()
        }
    }

    @Test
    fun curatedBrowsePreviewImportSavedBadgeAndPinSwitchWorkEndToEnd() {
        ActivityScenario.launch<MainActivity>(
            baseIntent(
                communityScenario = CommunityScenarios.CURATED,
                elevationScenario = ElevationScenarios.SEEDED
            )
        ).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val loopId = CommunityIdentity.curated(4_811_001L)
            val ridgeId = CommunityIdentity.curated(4_811_002L)
            openCommunityTab()
            verifyCuratedBrowseLoaded(renderer, loopId)

            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), 5_000L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_ELEVATION_ATTRIBUTION), 5_000L)
            composeRule.onNodeWithText("Elevation from ${ElevationCredit.SOURCE_NAME}.").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_TRAIL_FACTS).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_ATTRIBUTION).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).assertIsDisplayed()

            renderer.simulateCommunityPinTap(ridgeId)
            composeRule.waitUntilAtLeastOneExists(hasText("Schwarzbach Steig"), timeoutMillis = JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), 5_000L)

            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), 5_000L)

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasText("Saved"), timeoutMillis = JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), 5_000L)
        }
    }

    private fun verifyCuratedBrowseLoaded(renderer: FakeTrailMapRenderer, loopId: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), 5_000L)
        composeRule.onNodeWithText("Lattenberg Rundweg").assertIsDisplayed()
        composeRule.onNodeWithText("by ", substring = true).assertDoesNotExist()
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey("community-osm-credit")
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT).assertIsDisplayed()
        composeRule.onNode(hasScrollToKeyAction()).performScrollToKey(loopId)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA).assertIsDisplayed()
        composeRule.waitUntilMainLooperShows { renderer.lastCommunityOverlay.value?.pins?.size == 2 }
    }

    @Test
    fun partialScenarioShowsAndDismissesNotice() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.PARTIAL)).use { _ ->
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            ComposableRunWatch.open("app.openhikes.shell.").use { watch ->
                composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE_DISMISS).performClick()
                composeRule.waitUntilDoesNotExist(
                    hasTestTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE),
                    timeoutMillis = JOURNEY_WAIT_MILLIS
                )
                composeRule.waitForIdle()
                assertThat(watch.runs.filter { ".OpenHikesApp (" in it }).isEmpty()
            }
        }
    }

    @Test
    fun offlineScenarioShowsFailureStateAndRetryWithoutOsmCredit() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.OFFLINE)).use { _ ->
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_NEARBY_EMPTY),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // The empty state can exist a frame before the sheet has laid it out on screen.
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN).isDisplayed()
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT).assertDoesNotExist()
        }
    }

    @Test
    fun commonsScenarioShowsTrailPhotoViewerAreaPhotoPlanTrailAndClusterGrid() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.COMMONS)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val loopId = CommunityIdentity.curated(4_811_001L)
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)), 5_000L)
            composeRule.waitUntilMainLooperShows { renderer.lastCommunityOverlay.value?.areaPhotoGroups?.size == 2 }

            verifyTrailPhotoViewerFlow(renderer, loopId)
            verifyClusterAndSingleAreaPhotoFlows(renderer)
        }
    }

    @Test
    fun photosAnEarlierProcessLeftGoAtLaunchAndAPreviewsOwnGoOnceItCloses() {
        val staging = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "community_staging")
        val leftBehind = listOf("area", "preview", "maker").map { prefix ->
            File(staging, "${prefix}_${UUID.randomUUID()}").apply {
                mkdirs()
                File(this, "commons_9001.jpg").writeText("x")
            }
        }
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.COMMONS)).use { _ ->
            composeRule.waitUntilMainLooperShows { leftBehind.none(File::exists) }

            val loopId = CommunityIdentity.curated(4_811_001L)
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityPhotoTile(0)),
                JOURNEY_WAIT_MILLIS
            )
            val shown = communitySessionStore.photosForOwner(loopId).map { File(checkNotNull(it.localFilePath)) }
            assertThat(shown).hasSize(3)
            assertThat(shown.all(File::isFile)).isTrue()

            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
            composeRule.waitUntilMainLooperShows { shown.none(File::exists) }
        }
    }

    private fun verifyTrailPhotoViewerFlow(renderer: FakeTrailMapRenderer, loopId: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityPhotoTile(0)), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_COMMONS_ATTRIBUTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), 5_000L)
        composeRule.onNodeWithText("1 of 3").assertIsDisplayed()
        // The credit bar names the author and links the photo's Commons page and its license.
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT)
            .assert(hasText("Photo by Clara Berg", substring = true))
            .assertHasClickAction()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).assertIsDisplayed().assertHasClickAction()
        turnToNextPhoto()
        composeRule.waitUntilExactlyOneExists(hasText("2 of 3"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(
            OpenHikesTestTags.PHOTO_CREDIT
        ).assert(hasText("Photo by Lukas Weber", substring = true))
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
        composeRule.waitUntilMainLooperShows { renderer.lastCommunityOverlay.value?.areaPhotoGroups?.size == 2 }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-port")
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real pixels, so the drawn cursor can be found.
    fun scrubbingTheElevationChartMovesCursorReadoutSpokenValueAndPinOnCommunityTrailAndSavedHike() {
        ActivityScenario.launch<MainActivity>(
            baseIntent(
                communityScenario = CommunityScenarios.CURATED,
                elevationScenario = ElevationScenarios.SEEDED,
                expandedSheet = false
            )
        ).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val loopId = CommunityIdentity.curated(4_811_001L)
            openCommunityTab()
            composeRule.waitUntil(JOURNEY_WAIT_MILLIS) {
                runCatching {
                    composeRule.onNode(hasScrollToKeyAction()).performScrollToKey(loopId)
                }.isSuccess
            }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)),
                JOURNEY_WAIT_MILLIS
            )

            // The community trail's preview, in the half-open compact sheet.
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), 5_000L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_READOUT), 5_000L)
            val onPreview = scrubOnceAcrossTheChart(renderer)

            // The same trail saved to My Hikes, on the hike's own screen.
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), 5_000L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_READOUT), 5_000L)
            // The seeded country coverage can arrive after the colors. Let it redraw the
            // detail once before measuring the work caused by a finger on the chart.
            val detail = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            detail.performScrollToKey("actions")
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON),
                JOURNEY_WAIT_MILLIS
            )
            detail.performScrollToKey("elevation")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_READOUT), 5_000L)
            // Its graph takes the map's colors once the map has measured the line.
            composeRule.waitUntil(JOURNEY_WAIT_MILLIS) { GRADE_WORDS.containsMatchIn(spokenChartPosition()) }
            val onSavedHike = scrubOnceAcrossTheChart(renderer)

            val profile = runBlocking {
                val saved = hikeRepository.hikes.first { it.isNotEmpty() }.single()
                RouteProfile.from(checkNotNull(hikeRepository.observeHike(saved.id).first()).route)
            }
            val resources = ApplicationProvider.getApplicationContext<Context>().resources
            val unit = DistanceUnit.IMPERIAL
            for (reading in onPreview + onSavedHike) {
                val distance = ElevationScrubReadings.distanceUnder(profile, reading.fraction)
                assertThat(reading.readout).isEqualTo(ElevationScrubReadings.readout(profile, distance, unit))
                // Only the saved hike's graph is in the map's colors, and says what they stand for.
                val spokenPosition = ElevationScrubReadings.spokenPosition(resources, profile, distance, unit)
                assertThat(reading.spoken.replace(GRADE_WORDS, "")).isEqualTo(spokenPosition)
                assertThat(GRADE_WORDS.containsMatchIn(reading.spoken)).isEqualTo(reading in onSavedHike)
                val expectedPin = checkNotNull(profile.coordinateAt(distance))
                assertThat(reading.pin.latitude).isWithin(DEGREES_TOLERANCE).of(expectedPin.latitude)
                assertThat(reading.pin.longitude).isWithin(DEGREES_TOLERANCE).of(expectedPin.longitude)
            }
        }
    }

    private fun spokenChartPosition(): String = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART)
        .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /**
     * Drags one finger across the chart on screen, reading it at two points along the way, and
     * checks the cursor was drawn under the finger each time while nothing but the readout's label
     * composed again: not the sheet's screen, the chart, its plot, or the map.
     */
    private fun scrubOnceAcrossTheChart(renderer: FakeTrailMapRenderer): List<ScrubReading> {
        val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).performScrollTo().assertIsDisplayed()
        val readout = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_READOUT).assertIsDisplayed()
        val chartWidth = chart.fetchSemanticsNode().size.width
        composeRule.waitForIdle()
        val rendersBefore = renderer.renderCount.value
        val runs = ComposableRunWatch.open(APP_PACKAGE).also { watch -> appRuns = watch }

        chart.performTouchInput { down(Offset(width * 0.15f, centerY)) }
        val pictures = ArrayList<ImageBitmap>()
        val readings = SCRUB_FRACTIONS.map { fraction ->
            chart.performTouchInput { moveTo(Offset(width * fraction, centerY)) }
            composeRule.waitForIdle()
            pictures += chart.captureToImage()
            ScrubReading(
                fraction = fraction,
                readout = readout.fetchSemanticsNode().children
                    .flatMap { child -> child.config[SemanticsProperties.Text] }
                    .joinToString("") { text -> text.text },
                readoutLeft = readout.getUnclippedBoundsInRoot().left,
                spoken = chart.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
                pin = checkNotNull(renderer.lastHighlight.value).coordinate
            )
        }
        chart.performTouchInput { up() }
        composeRule.waitForIdle()
        runs.close()

        ElevationCursorPictures.assertCursorMoved(
            before = pictures[0],
            after = pictures[1],
            fromX = chartWidth * SCRUB_FRACTIONS[0],
            toX = chartWidth * SCRUB_FRACTIONS[1],
            density = composeRule.density.density
        )
        assertThat(readings[1].readoutLeft).isGreaterThan(readings[0].readoutLeft)
        assertThat(runs.runs.filterNot { run -> run.startsWith(READOUT_LABEL) }).isEmpty()
        assertThat(renderer.renderCount.value).isEqualTo(rendersBefore)
        return readings
    }

    private class ScrubReading(
        val fraction: Float,
        val readout: String,
        val readoutLeft: Dp,
        val spoken: String,
        val pin: GeoCoordinate
    )

    @Test
    fun trailPhotoShownOnTheMapClosesOntoThePreviewWithItsPinOpenAboveTheHalfSheet() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.COMMONS)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            verifyGalleryPinLoop(renderer)
            // Framed above the half sheet the gallery lowers to, not under it.
            assertThat(focusBottomOfLastFramingCommand(renderer)).isGreaterThan(0.dp)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun trailPhotoShownOnTheMapClosesOntoThePreviewWithItsPinOpenBesideTheSidePanel() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.COMMONS)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), JOURNEY_WAIT_MILLIS)
            verifyGalleryPinLoop(renderer)
            // The docked panel already sits outside the map's viewport, so framing needs no extra room.
            assertThat(focusBottomOfLastFramingCommand(renderer)).isEqualTo(0.dp)
            assertThat(renderer.lastViewportPadding.value?.calculateLeftPadding(LayoutDirection.Ltr))
                .isGreaterThan(0.dp)
        }
    }

    /**
     * Preview → gallery → second photo → Show on Map closes onto the preview with that photo's pin
     * open → its pin's picture → the gallery again at that photo, then Back to the preview.
     */
    private fun verifyGalleryPinLoop(renderer: FakeTrailMapRenderer) {
        val loopId = CommunityIdentity.curated(4_811_001L)
        openCommunityTab()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.communityHikeRow(loopId)),
            JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityPhotoTile(0)), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows {
            val pins = renderer.lastTrailPhotosOverlay.value?.pins.orEmpty()
            val gallery = communitySessionStore.photosForOwner(loopId)
            gallery.size == 3 && gallery.all { photo -> pins.any { it.contains(photo.id) } }
        }
        val photos = communitySessionStore.photosForOwner(loopId)
        val pinCount = requireNotNull(renderer.lastTrailPhotosOverlay.value).pins.size
        val secondPhoto = photos[1]

        composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithText("1 of 3").assertIsDisplayed()
        turnToNextPhoto()
        composeRule.waitUntilExactlyOneExists(hasText("2 of 3"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        assertThat(renderer.lastTrailPhotosOverlay.value?.selectedPinId).isNull()

        // Show on Map closes onto the preview, framing the photo's spot with its pin open.
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_SHOW_ON_MAP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN).assertExists()
        composeRule.waitUntilMainLooperShows {
            renderer.lastTrailPhotosOverlay.value?.selectedPin?.contains(secondPhoto.id) == true &&
                renderer.handledCommands.value.lastOrNull() is MapCameraCommand.FitBounds
        }
        val openPin = requireNotNull(renderer.lastTrailPhotosOverlay.value?.selectedPin)
        composeRule.onAllNodesWithTag(OpenHikesTestTags.PHOTO_PIN).assertCountEquals(pinCount)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW)
            .assert(hasContentDescription(openPin.previewAccessibilityLabel))
        composeRule.onAllNodesWithTag(OpenHikesTestTags.PHOTO_PIN)
            .filter(isSelected())
            .assertCountEquals(1)
            .onFirst()
            .assert(hasContentDescription(openPin.spokenLabel))

        // The pin's picture opens the gallery again at that photo, with the callout closed.
        renderer.simulatePhotoCalloutTap(openPin.pin.photo.id)
        composeRule.waitUntilExactlyOneExists(hasText("2 of 3"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows { renderer.lastTrailPhotosOverlay.value?.selectedPinId == null }
        composeRule.onAllNodesWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER).assertCountEquals(1)

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows {
            val overlay = renderer.lastTrailPhotosOverlay.value
            overlay?.pins?.size == pinCount && overlay.selectedPinId == null
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN).assertExists()
    }

    /** Swipes the open photo viewer on to its next photo, as the hiker does. */
    private fun turnToNextPhoto() {
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER).performTouchInput { swipeLeft() }
    }

    private fun focusBottomOfLastFramingCommand(renderer: FakeTrailMapRenderer): Dp {
        val fit = renderer.handledCommands.value.last { it is MapCameraCommand.FitBounds }
        return renderer.commandFocusPaddings.value.getValue(fit.id).calculateBottomPadding()
    }

    private fun verifyClusterAndSingleAreaPhotoFlows(renderer: FakeTrailMapRenderer) {
        val groups = requireNotNull(renderer.lastCommunityOverlay.value).areaPhotoGroups
        val clusterGroup = groups.first { it.count > 1 }
        val singleGroup = groups.first { it.count == 1 }
        renderer.simulateAreaPhotoPinTap(clusterGroup.groupId)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_SCREEN), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_ATTRIBUTION).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.commonsPhotoGroupTile(0)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMONS_PHOTO_SCREEN), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_BACK).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_SCREEN), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_BACK).performClick()

        renderer.simulateAreaPhotoPinTap(singleGroup.groupId)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMONS_PHOTO_SCREEN), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMONS_PHOTO_PLAN_TRAIL).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), 5_000L)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_OPEN_START), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(1)).assertIsDisplayed()
        assertThat(renderer.lastTrailDraftOverlay.value?.pins).hasSize(1)
    }

    private fun openCommunityTab() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
    }

    private fun baseIntent(
        communityScenario: String?,
        elevationScenario: String? = null,
        expandedSheet: Boolean = true
    ): Intent = Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet)
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
        putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
        if (communityScenario != null) {
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, communityScenario)
        }
        if (elevationScenario != null) {
            putExtra(LaunchConfigReader.EXTRA_ELEVATION, elevationScenario)
        }
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes."
        const val READOUT_LABEL = "app.openhikes.core.ui.components.ElevationReadoutBadge"
        const val DEGREES_TOLERANCE = 1e-6
        val SCRUB_FRACTIONS = listOf(0.3f, 0.8f)

        /** How the position a graph in the map's colors speaks ends. */
        val GRADE_WORDS = Regex(", Grade (from \\d+ to \\d+%|of \\d+% or more)$")
    }
}
