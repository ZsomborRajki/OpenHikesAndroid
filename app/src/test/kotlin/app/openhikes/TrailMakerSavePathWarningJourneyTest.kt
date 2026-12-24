package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A trail drawn with no signal has a leg no path was found for. The route card says so, but at the
 * sheet's lowest height only Trail Maker's header is in sight, so the save says it itself.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailMakerSavePathWarningJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aSaveAtTheLowestHeightSaysThatALegWasRefusedAndSavesOnceTheHikerKnows() {
        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            drawTrailWithARefusedLeg(renderer)
            lowerSheet()

            saveAs("No Signal Walk")

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE).performClick()

            awaitSavedHike()
        }
    }

    @Test
    fun showOnMapUncoversTheMapAndFramesTheRefusedLeg() {
        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            drawTrailWithARefusedLeg(renderer)
            saveAs("No Signal Walk")
            val raisedTop = sheetTop()
            val commandsBefore = renderer.handledCommands.value.size

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SHOW).performClick()

            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntil(JOURNEY_WAIT_MILLIS) { sheetTop() > raisedTop }
            composeRule.waitUntilMainLooperShows { renderer.handledCommands.value.size > commandsBefore }
            val framed = renderer.handledCommands.value.last() as MapCameraCommand.FitBounds
            assertThat(framed.bounds).isEqualTo(GeoBoundingBox.from(listOf(SOUTH, NORTH)))
            // Told once: the next save asks for the name and nothing else.
            saveAs("No Signal Walk")
            awaitSavedHike()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aSaveOnTheSidePanelSaysThatALegWasRefused() {
        ActivityScenario.launch<MainActivity>(noSignalIntent()).use { _ ->
            drawTrailWithARefusedLeg(trailMapRenderer as FakeTrailMapRenderer)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertIsDisplayed()
            saveAs("No Signal Walk")

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG).assertIsDisplayed()
        }
    }

    private fun drawTrailWithARefusedLeg(renderer: FakeTrailMapRenderer) {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
            JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), JOURNEY_WAIT_MILLIS)
        for (stop in listOf(SOUTH, NORTH)) {
            composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(stop, legEnds = null) }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), JOURNEY_WAIT_MILLIS)
        }
        composeRule.waitUntilMainLooperShows {
            renderer.lastTrailDraftOverlay.value?.legs?.singleOrNull()?.snap ==
                TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
        }
    }

    /** Names the trail and saves it, up to the warning. */
    private fun saveAs(name: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).assertIsDisplayed().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_NAME), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME).performTextReplacement(name)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_NAME), JOURNEY_WAIT_MILLIS)
    }

    private fun awaitSavedHike() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilAtLeastOneExists(hasText("No Signal Walk"), JOURNEY_WAIT_MILLIS)
    }

    private fun sheetTop(): Float = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET, useUnmergedTree = true)
        .getUnclippedBoundsInRoot().top.value

    /** Lowers the sheet to its lowest height, where the route card and its Try Again are out of sight. */
    private fun lowerSheet() {
        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
            .performCustomAccessibilityActionWithLabel("Collapse sheet")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY).assertIsNotDisplayed()
    }

    private fun noSignalIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE_COUNTRIES, OfflineCountriesLaunchScenarios.NO_SIGNAL)
        }
    }

    private companion object {
        // In Berchtesgaden, where no area was downloaded.
        val SOUTH = GeoCoordinate(47.71842, 12.831774)
        val NORTH = GeoCoordinate(47.724008, 12.829098)
    }
}
