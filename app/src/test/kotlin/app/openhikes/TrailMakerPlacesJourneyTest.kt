package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.network.TrailPointsScenarios
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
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
 * *Search This Area* in Trail Maker: a three-point loop, places found only when asked, a stop added
 * from a place's pin that keeps the loop closed and takes the pin's place, and leaving the maker
 * taking the places off the map.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailMakerPlacesJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    // Points around Thumsee, away from the seeded places so none hides under a stop.
    private val trailhead = GeoCoordinate(47.71842, 12.831774)
    private val northShore = GeoCoordinate(47.726675, 12.828372)
    private val beyond = GeoCoordinate(47.726661, 12.813945)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun drawThreePointLoopSearchThisAreaAndAddAStopFromAPlacePin() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openTrailMaker()

            addStopViaMapDrop(renderer, trailhead)
            addStopViaMapDrop(renderer, northShore)
            addStopViaMapDrop(renderer, beyond)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(3)))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS))

            // Nothing is on the map until the hiker asks.
            assertThat(renderer.lastTrailPlacesOverlay.value?.candidates.orEmpty()).isEmpty()
            composeRule.runOnIdle {
                renderer.simulateCameraMove(MapCameraState(center = GeoCoordinate(47.7215, 12.8300), zoom = 14.0))
            }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON))
            composeRule.waitForIdle()
            ComposableRunWatch.open("app.openhikes.shell.").use { watch ->
                // The launch keeps the sheet expanded over the map, so the pill is reached as TalkBack would.
                composeRule.onNodeWithTag(
                    OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON
                ).performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntilMainLooperShows {
                    renderer.lastTrailPlacesOverlay.value?.candidates?.any { it.name == "Thumsee Kopf" } == true
                }
                composeRule.waitForIdle()
                assertThat(watch.runs.filter { ".OpenHikesApp (" in it }).isEmpty()
            }
            val kopf = requireNotNull(
                renderer.lastTrailPlacesOverlay.value?.candidates?.single { it.name == "Thumsee Kopf" }
            )
            // Every pin has a row in the sheet that TalkBack can reach.
            composeRule.scrollTrailMakerToFoundRow(OpenHikesTestTags.trailMakerFoundPlace(kopf.id))

            // The pin's card offers the place as a stop, named after it, before the way back.
            composeRule.runOnIdle { renderer.simulateCandidatePinTap(kopf.id) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_TITLE).assertTextEquals("Thumsee Kopf")
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(4)))
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Kopf"))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS).performScrollTo().assertIsDisplayed()
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailDraftOverlay.value?.legs?.size == 4
            }
            assertThat(renderer.lastTrailDraftOverlay.value?.returnsToStart).isTrue()
            assertThat(renderer.lastTrailDraftOverlay.value?.legs?.last()?.ends?.end).isEqualTo(trailhead)
            // The stop takes the pin's place; the other places stay.
            assertThat(renderer.lastTrailPlacesOverlay.value?.candidates?.map { it.name })
                .doesNotContain("Thumsee Kopf")
            assertThat(renderer.lastTrailPlacesOverlay.value?.candidates).isNotEmpty()

            // Leaving the maker takes its places off the map; the drawing stays.
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON))
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPlacesOverlay.value?.candidates.isNullOrEmpty()
            }
        }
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
        composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(coordinate) }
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
            putExtra(LaunchConfigReader.EXTRA_TRAIL_POINTS, TrailPointsScenarios.SEEDED)
        }
    }
}
