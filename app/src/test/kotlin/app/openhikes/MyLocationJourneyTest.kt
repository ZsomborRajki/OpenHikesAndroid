package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.model.MyLocationPolicy
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.TimeUnit
import javax.inject.Inject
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
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class MyLocationJourneyTest {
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
    fun dotAppearsWithoutMovingTheMapUntilTheHikerAsksToBeFollowed() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .assertIsDisplayed()
                .assertContentDescriptionEquals("My location")
                .assert(hasStateDescription("Not following"))
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_HIKER_POSITION).assertDoesNotExist()
            val cameraBefore = renderer.lastCameraState.value

            positionFeed.emit(hikerAt(THUMSEE))

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), 5_000L)
            assertThat(renderer.lastHikerPosition.value?.coordinate).isEqualTo(THUMSEE)
            assertThat(renderer.lastCameraState.value).isEqualTo(cameraBefore)
        }
    }

    @Test
    fun tapsCycleThroughFollowAndHeadingUpAndPanningReleasesTheCamera() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            positionFeed.emit(hikerAt(THUMSEE, headingDegrees = 120.0))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), 5_000L)

            // First tap: centers on the hiker, zooms in to trail level, keeps north up.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.center == THUMSEE
            }
            assertThat(renderer.lastCameraState.value.zoom).isEqualTo(MyLocationPolicy.FOLLOW_MINIMUM_ZOOM)
            assertThat(renderer.lastCameraState.value.bearing).isEqualTo(0.0)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .assert(hasStateDescription("Following your location"))

            // The camera keeps up as the hiker walks.
            positionFeed.emit(hikerAt(SEEBICHL, headingDegrees = 120.0))
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastCameraState.value.center ==
                    SEEBICHL
            }

            // Second tap: the map turns to the way the hiker is facing.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW_HEADING &&
                    renderer.lastCameraState.value.bearing == 120.0
            }

            // Third tap: back to north-up following.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.bearing == 0.0
            }

            // Panning by hand releases the camera; later fixes only move the dot.
            val panned = MapCameraState(center = KOENIGSSEE, zoom = 12.0)
            composeRule.runOnIdle { renderer.simulateCameraMove(panned) }
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FREE
            }
            positionFeed.emit(hikerAt(THUMSEE, headingDegrees = 120.0))
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerPosition.value?.coordinate ==
                    THUMSEE
            }
            assertThat(renderer.lastCameraState.value).isEqualTo(panned)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .assert(hasStateDescription("Not following"))
        }
    }

    @Test
    fun tappingTheCompassWhileHeadingUpKeepsTheMapNorthUpAsTheHikerTurns() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            positionFeed.emit(hikerAt(THUMSEE, headingDegrees = 120.0))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastCameraState.value.bearing == 120.0
            }

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.bearing == 0.0
            }

            positionFeed.emit(hikerAt(SEEBICHL, headingDegrees = 125.0))
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
                renderer.lastCameraState.value.center ==
                    SEEBICHL
            }
            assertThat(renderer.lastCameraState.value.bearing).isEqualTo(0.0)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .assert(hasStateDescription("Following your location"))
        }
    }

    @Test
    fun leavingTheAppStopsListeningForTheHikersPositionUntilItReturns() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { scenario ->
            positionFeed.emit(hikerAt(THUMSEE))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), 5_000L)
            assertThat(positionFeed.activeCollectorCount).isEqualTo(1)

            scenario.moveToState(Lifecycle.State.CREATED)
            composeRule.waitForIdle()
            // Past the coordinator's grace period, which only bridges configuration changes.
            ShadowLooper.idleMainLooper(POSITION_STOP_TIMEOUT_SECONDS + 1L, TimeUnit.SECONDS)
            assertThat(positionFeed.activeCollectorCount).isEqualTo(0)

            scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) { positionFeed.activeCollectorCount == 1 }
        }
    }

    @Test
    fun buttonSitsAtTheTrailingEdgeJustAboveTheSheetAndKeepsAFullTouchTarget() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON), 5_000L)
            val root = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            val button = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .getUnclippedBoundsInRoot()

            assertThat((button.right - button.left).value).isAtLeast(48f)
            assertThat((button.bottom - button.top).value).isAtLeast(48f)
            assertThat(button.bottom.value).isAtMost(sheet.top.value)
            assertThat(button.left.value).isGreaterThan(root.right.value / 2f)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h600dp-port")
    fun onAShortPhoneTheButtonsAboveTheHalfSheetNeverCoverTheToolbar() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), 5_000L)
            val toolbar = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).getUnclippedBoundsInRoot()
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()

            // Both buttons no longer fit between the toolbar and the sheet, so Record stays alone.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).assertIsNotDisplayed()
            val record = composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertThat(record.top.value).isAtLeast(toolbar.bottom.value)
            assertThat(record.bottom.value).isAtMost(sheet.top.value)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN), 5_000L)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h600dp-port")
    fun onAShortPhoneBothButtonsReturnOnceTheSheetIsLowered() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON), 5_000L)
            val toolbarBottom = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON)
                .getUnclippedBoundsInRoot()
                .bottom
            val myLocation = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val record = composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

            assertThat(myLocation.top.value).isAtLeast(toolbarBottom.value)
            assertThat(record.top.value).isAtLeast(myLocation.bottom.value)
        }
    }

    private fun hasStateDescription(value: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun hikerAt(coordinate: GeoCoordinate, headingDegrees: Double? = null): HikerPosition = HikerPosition(
        coordinate = coordinate,
        accuracyMeters = 8.0,
        headingDegrees = headingDegrees
    )

    private fun baseIntent(expandedSheet: Boolean = true): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet.toString())
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }
    }

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val SEEBICHL = GeoCoordinate(latitude = 47.7201, longitude = 12.8362)
        val KOENIGSSEE = GeoCoordinate(latitude = 47.5547, longitude = 12.9772)
        const val POSITION_STOP_TIMEOUT_SECONDS = 5L
    }
}
