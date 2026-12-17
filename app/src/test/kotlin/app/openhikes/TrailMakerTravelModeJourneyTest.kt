package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.MapTrailDraftLeg
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import app.openhikes.testing.JourneyApplication_Application
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Picking a travel mode in Trail Maker over a real trail graph: a hike follows the shore path, a
 * walk the shorter lane, and Cycling draws a straight line and says it cannot be routed.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailMakerTravelModeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    // Ends of the shore-or-lane fixture, the bend of its shore path, and the middle of its lane.
    private val south = GeoCoordinate(47.7184, 12.83)
    private val north = GeoCoordinate(47.722, 12.83)
    private val shorePathBend = GeoCoordinate(47.7202, 12.8322)
    private val laneMiddle = GeoCoordinate(47.7202, 12.83)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun switchingModesRedrawsTheLineAlongEachModesOwnWay() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openTrailMaker()
            addStopViaMapDrop(renderer, south)
            addStopViaMapDrop(renderer, north)

            // Hiking: along the shore path.
            assertModeSelected(TrailTravelMode.HIKING)
            val hiked = awaitSingleLeg(renderer) { it.snap == TrailLegSnap.Snapped }
            assertThat(hiked.coordinates).contains(shorePathBend)
            assertThat(hiked.coordinates).doesNotContain(laneMiddle)

            // Walking: the same two stops, now along the shorter lane.
            selectMode(TrailTravelMode.WALKING)
            assertModeSelected(TrailTravelMode.WALKING)
            val walked = awaitSingleLeg(renderer) {
                it.snap == TrailLegSnap.Snapped && it.coordinates.contains(laneMiddle)
            }
            assertThat(walked.coordinates).doesNotContain(shorePathBend)
            assertThat(walked.ends).isEqualTo(hiked.ends)

            // Cycling: the graph cannot carry it, so a straight line and a notice saying so.
            selectMode(TrailTravelMode.CYCLING)
            assertModeSelected(TrailTravelMode.CYCLING)
            val cycled = awaitSingleLeg(renderer) {
                it.snap == TrailLegSnap.Unmapped(TrailLegGap.UNSUPPORTED_MODE)
            }
            assertThat(cycled.coordinates).containsExactly(south, north).inOrder()
            composeRule.waitUntilExactlyOneExists(hasText(UNSUPPORTED_NOTICE), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText(UNSUPPORTED_NOTICE).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP).assertDoesNotExist()

            // Back to Hiking: the shore path again.
            selectMode(TrailTravelMode.HIKING)
            val hikedAgain = awaitSingleLeg(renderer) {
                it.snap == TrailLegSnap.Snapped && it.coordinates.contains(shorePathBend)
            }
            assertThat(hikedAgain.coordinates).isEqualTo(hiked.coordinates)
        }
    }

    private fun selectMode(mode: TrailTravelMode) {
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(mode.id)).performScrollTo().performClick()
    }

    private fun assertModeSelected(mode: TrailTravelMode) {
        for (each in TrailTravelMode.ordered) {
            val node = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(each.id))
            if (each == mode) node.assertIsSelected() else node.assertIsNotSelected()
        }
    }

    /**
     * Waits for the map's one leg to meet [condition]. Each check first syncs with the UI, which
     * runs the coroutines that carry a routed leg onto the map.
     */
    private fun awaitSingleLeg(
        renderer: FakeTrailMapRenderer,
        condition: (MapTrailDraftLeg) -> Boolean
    ): MapTrailDraftLeg {
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            composeRule.onAllNodesWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).fetchSemanticsNodes()
            renderer.lastTrailDraftOverlay.value?.legs?.singleOrNull()?.let(condition) == true
        }
        return requireNotNull(renderer.lastTrailDraftOverlay.value).legs.single()
    }

    private fun openTrailMaker() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun addStopViaMapDrop(renderer: FakeTrailMapRenderer, coordinate: GeoCoordinate) {
        composeRule.runOnIdle {
            renderer.simulateTrailDraftLongPress(coordinate, legEnds = null)
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), JOURNEY_WAIT_MILLIS)
    }

    private fun baseIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_TRAIL_GRAPH, TestFixtures.THUMSEE_SHORE_OR_LANE_GRAPH_NAME)
        }
    }

    private companion object {
        const val UNSUPPORTED_NOTICE =
            "Routes aren’t available for this travel mode, so stops are joined by straight lines"
    }
}
