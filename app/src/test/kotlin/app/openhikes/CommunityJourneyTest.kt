package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.ElevationScenarios
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class CommunityJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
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
        waitUntilCondition { renderer.lastCommunityOverlay.value?.pins?.size == 2 }
    }

    @Test
    fun partialScenarioShowsAndDismissesNotice() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.PARTIAL)).use { _ ->
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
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
            waitUntilCondition { renderer.lastCommunityOverlay.value?.areaPhotoGroups?.size == 2 }

            verifyTrailPhotoViewerFlow(renderer, loopId)
            verifyClusterAndSingleAreaPhotoFlows(renderer)
        }
    }

    private fun verifyTrailPhotoViewerFlow(renderer: FakeTrailMapRenderer, loopId: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityPhotoTile(0)), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_COMMONS_ATTRIBUTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), 5_000L)
        composeRule.onNodeWithText("1 of 3 · by Clara Berg").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.NEXT_PHOTO_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasText("2 of 3 · by Lukas Weber"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
        waitUntilCondition { renderer.lastCommunityOverlay.value?.areaPhotoGroups?.size == 2 }
    }

    @Test
    fun trailPhotoShownOnTheMapOpensItsPinAndThePinReopensTheGalleryAboveTheHalfSheet() {
        ActivityScenario.launch<MainActivity>(baseIntent(communityScenario = CommunityScenarios.COMMONS)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            verifyGalleryPinLoop(renderer)
            // Framed above the half sheet the gallery lowers to, not under it.
            assertThat(focusBottomOfLastFramingCommand(renderer)).isGreaterThan(0.dp)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun trailPhotoShownOnTheMapOpensItsPinAndThePinReopensTheGalleryBesideTheSidePanel() {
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
     * Preview → gallery → Show on Map → second photo → its pin's picture → the same gallery at that
     * photo, then Back to the preview with no callout left open.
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
        waitUntilCondition {
            val pins = renderer.lastTrailPhotosOverlay.value?.pins.orEmpty()
            val gallery = communitySessionStore.photosForOwner(loopId)
            gallery.size == 3 && gallery.all { photo -> pins.any { it.contains(photo.id) } }
        }
        val photos = communitySessionStore.photosForOwner(loopId)
        val pinCount = requireNotNull(renderer.lastTrailPhotosOverlay.value).pins.size
        val firstPhoto = photos[0]
        val secondPhoto = photos[1]

        composeRule.onNodeWithTag(OpenHikesTestTags.communityPhotoTile(0)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithText("1 of 3 · by Clara Berg").assertIsDisplayed()
        assertThat(renderer.lastTrailPhotosOverlay.value?.selectedPinId).isNull()

        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_SHOW_ON_MAP).performClick()
        waitUntilCondition {
            renderer.lastTrailPhotosOverlay.value?.selectedPin?.contains(firstPhoto.id) == true &&
                renderer.handledCommands.value.lastOrNull() is MapCameraCommand.FitBounds
        }

        // Paging with the map revealed moves the open pin and the camera, keeping the hiker's zoom.
        composeRule.onNodeWithTag(OpenHikesTestTags.NEXT_PHOTO_BUTTON).performSemanticsAction(SemanticsActions.OnClick)
        waitUntilCondition {
            val move = renderer.handledCommands.value.lastOrNull() as? MapCameraCommand.MoveTo
            renderer.lastTrailPhotosOverlay.value?.selectedPin?.contains(secondPhoto.id) == true &&
                move?.center == secondPhoto.coordinate &&
                move.zoom == null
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

        // The pin's picture brings back the same gallery at that photo, with the callout closed.
        renderer.simulatePhotoCalloutTap(openPin.pin.photo.id)
        composeRule.waitUntilExactlyOneExists(hasText("2 of 3 · by Lukas Weber"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.selectedPinId == null }
        composeRule.onAllNodesWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER).assertCountEquals(1)

        // Leaving the gallery while its pin is open hands the map back to the preview, callout closed.
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_SHOW_ON_MAP).performClick()
        waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.selectedPin?.contains(secondPhoto.id) == true }
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
        waitUntilCondition {
            val overlay = renderer.lastTrailPhotosOverlay.value
            overlay?.pins?.size == pinCount && overlay.selectedPinId == null
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN).assertExists()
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

    private fun waitUntilCondition(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private fun openCommunityTab() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
    }

    private fun baseIntent(communityScenario: String?, elevationScenario: String? = null): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, true)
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
}
