package app.openhikes

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.width
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class OpenHikesAdaptiveShellTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun resizingBetweenPortraitLandscapeAndTabletPreservesBackStackAndSettingsState() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))

        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE) and isOn())

        // Resize to landscape phone (800x400dp): panel replaces sheet and preserves Settings.
        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE)
            .performScrollTo()
            .assertIsOn()

        val rootBounds = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
        val panelBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).getUnclippedBoundsInRoot()
        val mapBounds = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP).getUnclippedBoundsInRoot()
        val attributionBounds = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).getUnclippedBoundsInRoot()

        assertThat(panelBounds.width).isLessThan(rootBounds.width * 0.5f)
        assertThat(mapBounds.width).isEqualTo(rootBounds.width)
        assertThat(attributionBounds.left).isAtLeast(panelBounds.right)

        // Resize to expanded tablet (1024x768dp): side panel and Settings remain intact.
        RuntimeEnvironment.setQualifiers("w1024dp-h768dp-land")
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).assertIsDisplayed()

        // Resize back to compact portrait phone: Settings is still open, over the whole window again.
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertDoesNotExist()
    }

    @Test
    fun panningAcrossNewGroundLeavesTheHomeSheetAndMapChromeAlone() {
        val map = trailMapRenderer as FakeTrailMapRenderer
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()
        // Search appears before the library has its first rows and pending link removals.
        // Measure the eight pans only once this empty library has finished loading.
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), JOURNEY_WAIT_MILLIS)
        composeRule.waitForIdle()
        val start = map.lastCameraState.value
        ComposableRunWatch.open("app.openhikes.").use { watch ->
            repeat(8) { index ->
                val center = GeoCoordinate(latitude = 47.7 + index * 0.01, longitude = 13.0 + index * 0.5)
                composeRule.runOnIdle { map.simulateCameraMove(start.copy(center = center)) }
            }
            composeRule.waitForIdle()
            assertThat(watch.runs).isEmpty()
        }

        // A gesture that turns the map, on the other hand, must bring up the compass.
        ComposableRunWatch.open("app.openhikes.shell.").use { watch ->
            composeRule.runOnIdle { map.simulateCameraMove(map.lastCameraState.value.copy(bearing = 45.0)) }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON).assertIsDisplayed()
            assertThat(watch.runs).isNotEmpty()
        }
    }

    @Test
    fun floatingMapControlsAndBackNavigationDriveMapStateAndSearchFocus() {
        val fakeRenderer = trailMapRenderer as FakeTrailMapRenderer
        val initialZoom = fakeRenderer.lastCameraState.value.zoom

        // Phones carry no zoom buttons; the map offers zoom as accessibility actions instead.
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_IN_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON).assertDoesNotExist()
        performMapAccessibilityAction("Zoom in")
        composeRule.waitForIdle()
        assertThat(fakeRenderer.lastCameraState.value.zoom).isGreaterThan(initialZoom)

        performMapAccessibilityAction("Zoom out")
        composeRule.waitForIdle()
        assertThat(fakeRenderer.lastCameraState.value.zoom).isWithin(0.01).of(initialZoom)

        // The compass is offered only while the map is turned away from north.
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON).assertDoesNotExist()
        composeRule.runOnIdle {
            fakeRenderer.simulateCameraMove(fakeRenderer.lastCameraState.value.copy(bearing = 45.0))
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON))
        assertThat(fakeRenderer.lastCameraState.value.bearing).isEqualTo(0.0)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("hiking-routes")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_OFF).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKING_ROUTES_OFF) and isSelected(),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.waitForIdle()
        assertThat(fakeRenderer.lastOverlayState.value?.showsHikingRoutes).isFalse()
        composeRule.onNodeWithText("© OpenStreetMap, ESA WorldCover").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH))

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
        composeRule.onNodeWithText("Land cover © ESA WorldCover").assertIsDisplayed()
        composeRule.onNodeWithText("https://esa-worldcover.org").assertIsDisplayed()
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG).assertDoesNotExist()

        // Typing in the top search pill opens the full-screen search with the query focused.
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextInput("Thumsee")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsFocused()
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertIsDisplayed()

        // The shell leaving search closes the full-screen search and discards the query.
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK))
        composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertTextContains("")

        // Tapping the pill opens search again; its own back arrow closes it.
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsFocused()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_BACK).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK))
    }

    @Test
    fun widePanelLayoutKeepsZoomButtonsBesideTheMap() {
        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
        val fakeRenderer = trailMapRenderer as FakeTrailMapRenderer
        val initialZoom = fakeRenderer.lastCameraState.value.zoom

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_IN_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertThat(fakeRenderer.lastCameraState.value.zoom).isGreaterThan(initialZoom)

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertThat(fakeRenderer.lastCameraState.value.zoom).isWithin(0.01).of(initialZoom)
    }

    private fun performMapAccessibilityAction(label: String) {
        val actions = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP)
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        composeRule.runOnIdle {
            assertThat(actions.first { it.label == label }.action()).isTrue()
        }
    }
}
