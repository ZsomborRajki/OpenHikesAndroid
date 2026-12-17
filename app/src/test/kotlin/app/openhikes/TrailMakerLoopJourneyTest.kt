package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Drawing a trail that goes back to where it began: *Back to Start* under three points, *Close
 * Loop* on a pin dropped beside the start, a stop added later going in before the way back, and a
 * saved hike whose line ends where it started.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class TrailMakerLoopJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    // Points on the Thumsee trails fixture: the trailhead, partway along, and beyond the lake.
    private val trailhead = GeoCoordinate(47.71842, 12.831774)
    private val partway = GeoCoordinate(47.724008, 12.829098)
    private val beyond = GeoCoordinate(47.726661, 12.813945)
    private val laterStop = GeoCoordinate(47.726675, 12.828372)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun drawThreePointLoopOverTrailsAddAStopBeforeTheWayBackAndSave() {
        ActivityScenario.launch<MainActivity>(baseIntent(trailGraph = TestFixtures.THUMSEE_LOOP_TRAILS_GRAPH_NAME))
            .use { _ ->
                val renderer = trailMapRenderer as FakeTrailMapRenderer
                openTrailMaker()

                addStopViaMapDrop(renderer, trailhead)
                addStopViaMapDrop(renderer, partway)
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).assertDoesNotExist()
                addStopViaMapDrop(renderer, beyond)
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(3)))

                // Three points: the route can go back to its start.
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).performScrollTo().performClick()
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS))
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).assertDoesNotExist()

                // The way back is one more leg, routed over the trail graph like the others.
                composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                    val legs = renderer.lastTrailDraftOverlay.value?.legs.orEmpty()
                    legs.size == 3 && legs.all { it.snap == TrailLegSnap.Snapped }
                }
                val closed = requireNotNull(renderer.lastTrailDraftOverlay.value)
                assertThat(closed.returnsToStart).isTrue()
                assertThat(closed.pins).hasSize(3)
                assertThat(closed.legs.last().ends.end).isEqualTo(trailhead)
                assertThat(closed.legs.last().coordinates.size).isGreaterThan(2)

                // A stop dropped on the way back previews the split, says where it goes, and keeps the loop closed.
                assertStopPreviewAndAdd(
                    renderer = renderer,
                    coordinate = laterStop,
                    legEnds = closed.legs.last().ends,
                    expectedPlacement = "Between Stop 2 and Start",
                    expectedPreview = listOf(beyond, laterStop, trailhead)
                )
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(4)))
                composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                    val legs = renderer.lastTrailDraftOverlay.value?.legs.orEmpty()
                    legs.size == 4 && legs.all { it.snap == TrailLegSnap.Snapped }
                }
                val extended = requireNotNull(renderer.lastTrailDraftOverlay.value)
                assertThat(extended.legs.last().ends).isEqualTo(TrailLegEnds(laterStop, trailhead))
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS).performScrollTo().assertIsDisplayed()

                // Saved, the hike's line ends where it began.
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE).performClick()
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_NAME))
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME).performTextReplacement("Thumsee Round")
                composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_NAME_SAVE).performClick()
                composeRule.waitUntilExactlyOneExists(
                    hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                    timeoutMillis = JOURNEY_WAIT_MILLIS
                )
                composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Round"), timeoutMillis = JOURNEY_WAIT_MILLIS)
                composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                    renderer.lastOverlayState.value?.routes?.any { it.isSelected } == true
                }
                val saved = renderer.lastOverlayState.value?.routes?.single { it.isSelected }?.walkedSegments
                    .orEmpty()
                    .flatten()
                assertThat(saved.first()).isEqualTo(trailhead)
                assertThat(saved.last()).isEqualTo(trailhead)
            }
    }

    @Test
    fun closeLoopFromAPinBesideTheStartSurvivesReopeningAndOpensAgain() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openTrailMaker()

            addStopViaMapDrop(renderer, trailhead)
            addStopViaMapDrop(renderer, beyond)
            addStopViaMapDrop(renderer, partway)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(3)))

            // A pin far from the start on an open route shows New end of the route; one beside it previews the loop.
            composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(GeoCoordinate(47.7300, 12.8400)) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
                .assertTextEquals("New end of the route")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_REMOVE).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))

            composeRule.runOnIdle {
                renderer.simulateTrailDraftLongPress(GeoCoordinate(trailhead.latitude + 0.0004, trailhead.longitude))
            }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
                .assertTextEquals("Add Stop: New end of the route")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
                .assertIsDisplayed()
                .assert(hasStateDescription("New end of the route"))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PREVIEW).assertIsDisplayed()
            assertThat(renderer.lastTrailDraftOverlay.value?.previewCoordinates)
                .containsExactly(partway, trailhead)
                .inOrder()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PREVIEW).assertDoesNotExist()

            // The pin has become the way back: no new stop and nothing left on the map.
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS))
            composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPoint(4)).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_DROPPED_PIN).assertDoesNotExist()
            assertThat(renderer.lastTrailDraftOverlay.value?.legs).hasSize(3)

            // Back keeps the draft; reopening brings the loop back closed.
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON))
            openTrailMaker()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS))

            // The start's own card has nothing left to close.
            composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_REMOVE_STOP))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))

            // Removing the way back opens the route again, and the start's card offers the loop and previews it.
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN_REMOVE).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN))
            assertThat(renderer.lastTrailDraftOverlay.value?.legs).hasSize(2)
            composeRule.onNodeWithTag(OpenHikesTestTags.trailDraftPin(1)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE_LOOP))
            assertThat(renderer.lastTrailDraftOverlay.value?.previewCoordinates)
                .containsExactly(partway, trailhead)
                .inOrder()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_CLOSE).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))
            assertThat(renderer.lastTrailDraftOverlay.value?.previewCoordinates).isEmpty()
        }
    }

    private fun assertStopPreviewAndAdd(
        renderer: FakeTrailMapRenderer,
        coordinate: GeoCoordinate,
        legEnds: TrailLegEnds?,
        expectedPlacement: String,
        expectedPreview: List<GeoCoordinate>
    ) {
        composeRule.runOnIdle {
            renderer.simulateTrailDraftLongPress(coordinate, legEnds = legEnds)
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_PLACEMENT)
            .assertTextEquals(expectedPlacement)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            .assert(hasStateDescription(expectedPlacement))
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_PREVIEW).assertIsDisplayed()
        assertThat(renderer.lastTrailDraftOverlay.value?.previewCoordinates)
            .containsExactlyElementsIn(expectedPreview)
            .inOrder()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))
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

    private fun addStopViaMapDrop(
        renderer: FakeTrailMapRenderer,
        coordinate: GeoCoordinate,
        legEnds: TrailLegEnds? = null
    ) {
        composeRule.runOnIdle {
            renderer.simulateTrailDraftLongPress(coordinate, legEnds = legEnds)
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), JOURNEY_WAIT_MILLIS)
    }

    private fun baseIntent(trailGraph: String? = null): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (trailGraph != null) putExtra(LaunchConfigReader.EXTRA_TRAIL_GRAPH, trailGraph)
        }
    }
}
