package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.map.MapTrailDraftLeg
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Picking a travel mode in Trail Maker over a real trail graph: a hike follows the shore path, a
 * walk the shorter lane, and those two are all the selector offers. A drawing kept in Cycling,
 * which Trail Maker no longer offers, opens in Walking, chosen on the selector and walked on the map.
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

    @Inject
    lateinit var trailDraftRepository: TrailDraftRepository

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

            // Back to Hiking: the shore path again.
            selectMode(TrailTravelMode.HIKING)
            assertModeSelected(TrailTravelMode.HIKING)
            val hikedAgain = awaitSingleLeg(renderer) {
                it.snap == TrailLegSnap.Snapped && it.coordinates.contains(shorePathBend)
            }
            assertThat(hikedAgain.coordinates).isEqualTo(hiked.coordinates)
        }
    }

    @Test
    fun aDrawingKeptInCyclingOpensInWalkingAlongTheLane() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            runBlocking {
                trailDraftRepository.saveDraft(
                    StoredTrailDraft(
                        waypoints = listOf(TrailWaypoint.at(south, id = "a"), TrailWaypoint.at(north, id = "b")),
                        travelMode = TrailTravelMode.CYCLING
                    )
                ).getOrThrow()
            }
            openTrailMaker()

            // Walking is the mode shown, the line follows its lane, and Follow Paths is offered.
            assertModeSelected(TrailTravelMode.WALKING)
            val walked = awaitSingleLeg(renderer) {
                it.snap == TrailLegSnap.Snapped && it.coordinates.contains(laneMiddle)
            }
            assertThat(walked.coordinates).doesNotContain(shorePathBend)
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("follow_paths")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP).assertIsDisplayed()

            // And the hiker can change it.
            selectMode(TrailTravelMode.HIKING)
            assertModeSelected(TrailTravelMode.HIKING)
            awaitSingleLeg(renderer) { it.snap == TrailLegSnap.Snapped && it.coordinates.contains(shorePathBend) }
        }
    }

    private fun selectMode(mode: TrailTravelMode) {
        scrollToModes()
        composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(mode.id)).performClick()
    }

    private fun scrollToModes() {
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToKey("travel_mode")
    }

    /** [mode] is chosen, the other offered mode is not, and no hidden mode has a button. */
    private fun assertModeSelected(mode: TrailTravelMode) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), JOURNEY_WAIT_MILLIS)
        scrollToModes()
        // The kept drawing is read as the screen opens, and no mode is chosen until it is.
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_MODE) and hasAnyDescendant(isSelected()),
            JOURNEY_WAIT_MILLIS
        )
        for (each in TrailTravelMode.entries) {
            val node = composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftMode(each.id))
            when {
                !each.isOffered -> node.assertDoesNotExist()
                each == mode -> node.assertIsSelected()
                else -> node.assertIsNotSelected()
            }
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
}
