package app.openhikes

import android.content.Context
import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.unit.Dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.lastWindowHaptic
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
 * A long press on the home map drops a pin there and opens the same sheet a searched place gets.
 * TalkBack and Switch Access, which cannot long-press a spot, drop one at the map's center.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class DroppedPinJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var hikerPositionFeed: HikerPositionFeed

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    private val positionFeed: FakeHikerPositionFeed
        get() = hikerPositionFeed as FakeHikerPositionFeed

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aLongPressDropsAPinWithoutRaisingTheSheetAndCloseTakesItAway() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val peekTop = sheetTop()
            val homeTopInset = viewportTopInset()

            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Dropped pin").assertIsDisplayed()
            assertThat(mapNode().lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.LONG_PRESS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_COORDINATES)
                .assertTextEquals("47.80000° N, 12.70000° E")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PLACE_MARKER).assertContentDescriptionEquals("Dropped pin")
            assertThat(renderer.lastPlaceMarker.value?.coordinate).isEqualTo(PRESSED)
            composeRule.waitForIdle()
            assertThat(sheetTop()).isEqualTo(peekTop)
            assertThat(renderer.handledCommands.value).isEmpty()
            // The search bar leaves but the map keeps its inset, so the pin stays under the finger.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertDoesNotExist()
            assertThat(viewportTopInset()).isEqualTo(homeTopInset)

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_CLOSE).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        }
    }

    @Test
    fun aLongPressOverAnOpenHikeLeavesTheHikeOpen() {
        ActivityScenario.launch<MainActivity>(homeIntent(importGpx = true)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_MILLIS)
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_MILLIS)

            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN).assertDoesNotExist()
            assertThat(renderer.lastPlaceMarker.value).isNull()
            assertThat(mapNode().lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.NO_HAPTICS)
            // Nor does the map offer TalkBack a pin there.
            assertThat(mapActionLabels()).doesNotContain(DROP_PIN_ACTION)
        }
    }

    @Test
    fun talkBackDropsAPinAtTheMapCenterWithoutMovingTheMapOrTheSheet() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.runOnIdle { renderer.simulateCameraMove(renderer.lastCameraState.value.copy(center = CENTER)) }
            composeRule.waitForIdle()
            val halfTop = sheetTop()
            val cameraBefore = renderer.lastCameraState.value
            val commandsBefore = renderer.handledCommands.value

            mapNode().performCustomAccessibilityActionWithLabel(DROP_PIN_ACTION)

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Dropped pin").assertIsDisplayed()
            assertThat(mapNode().lastWindowHaptic()).isEqualTo(HapticFeedbackConstants.LONG_PRESS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_COORDINATES)
                .assertTextEquals("47.75000° N, 12.76000° E")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            assertThat(renderer.lastPlaceMarker.value?.coordinate).isEqualTo(CENTER)
            composeRule.waitForIdle()
            assertThat(sheetTop()).isEqualTo(halfTop)
            assertThat(renderer.lastCameraState.value).isEqualTo(cameraBefore)
            assertThat(renderer.handledCommands.value).isEqualTo(commandsBefore)
            // The pin's sheet is not the home screen, so the map offers no second pin until it closes.
            assertThat(mapActionLabels()).doesNotContain(DROP_PIN_ACTION)

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_CLOSE).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            assertThat(mapActionLabels()).contains(DROP_PIN_ACTION)
        }
    }

    @Test
    fun droppingAPinStopsTheMapFollowingTheHiker() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            positionFeed.emit(HikerPosition(coordinate = HIKER, accuracyMeters = 8.0))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.center == HIKER
            }

            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value ==
                    HikerTrackingMode.FREE
            }

            positionFeed.emit(HikerPosition(coordinate = HIKER_LATER, accuracyMeters = 8.0))
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.lastHikerPosition.value?.coordinate ==
                    HIKER_LATER
            }
            composeRule.waitForIdle()

            assertThat(renderer.lastCameraState.value.center).isEqualTo(HIKER)
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN).assertIsDisplayed()
        }
    }

    private fun mapNode() = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP)

    private fun mapActionLabels(): List<String> = mapNode().fetchSemanticsNode().config
        .getOrNull(SemanticsActions.CustomActions).orEmpty().map { action -> action.label }

    private fun viewportTopInset(): Dp = checkNotNull(renderer.lastViewportPadding.value).calculateTopPadding()

    private fun sheetTop(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top.value

    private fun homeIntent(importGpx: Boolean = false, expandedSheet: Boolean = importGpx): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet.toString())
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (importGpx) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val DROP_PIN_ACTION = "Drop pin at map center"
        val PRESSED = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val CENTER = GeoCoordinate(latitude = 47.75, longitude = 12.76)
        val HIKER = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val HIKER_LATER = GeoCoordinate(latitude = 47.7201, longitude = 12.8362)
    }
}
