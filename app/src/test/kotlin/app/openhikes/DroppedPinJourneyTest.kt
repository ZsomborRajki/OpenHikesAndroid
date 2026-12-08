package app.openhikes

import android.content.Context
import android.content.Intent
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
 * A long press on the home map drops a pin there and opens the same sheet a searched place gets.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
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
        }
    }

    @Test
    fun droppingAPinStopsTheMapFollowingTheHiker() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            positionFeed.emit(HikerPosition(coordinate = HIKER, accuracyMeters = 8.0))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.center == HIKER
            }

            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntil(WAIT_MILLIS) { renderer.lastHikerTrackingMode.value == HikerTrackingMode.FREE }

            positionFeed.emit(HikerPosition(coordinate = HIKER_LATER, accuracyMeters = 8.0))
            composeRule.waitUntil(WAIT_MILLIS) { renderer.lastHikerPosition.value?.coordinate == HIKER_LATER }
            composeRule.waitForIdle()

            assertThat(renderer.lastCameraState.value.center).isEqualTo(HIKER)
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN).assertIsDisplayed()
        }
    }

    private fun viewportTopInset(): Dp = checkNotNull(renderer.lastViewportPadding.value).calculateTopPadding()

    private fun sheetTop(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top.value

    private fun homeIntent(importGpx: Boolean = false): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, importGpx.toString())
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (importGpx) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }

    private companion object {
        const val WAIT_MILLIS = 5_000L
        val PRESSED = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val HIKER = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val HIKER_LATER = GeoCoordinate(latitude = 47.7201, longitude = 12.8362)
    }
}
