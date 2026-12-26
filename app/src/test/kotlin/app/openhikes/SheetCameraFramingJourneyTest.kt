package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.shell.SHEET_HALF_SCREEN_TOP_FRACTION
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
import org.robolectric.annotation.GraphicsMode

/**
 * Camera moves that frame something keep a raised sheet clear, while dragging the sheet never
 * moves a map the hiker is browsing.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SheetCameraFramingJourneyTest {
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
    fun followingTheHikerAboveTheHalfSheetKeepsTheSheetClear() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilMainLooperShows { focusBottom() > 0.dp }
            assertThat(focusBottom().value).isWithin(1f).of(HALF_SHEET_BOTTOM.value - PEEK_SHEET_BOTTOM.value)
            assertThat(viewportBottom()).isEqualTo(PEEK_SHEET_BOTTOM)

            positionFeed.emit(HikerPosition(coordinate = THUMSEE, accuracyMeters = 8.0))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()

            composeRule.waitUntilMainLooperShows {
                renderer.lastHikerTrackingMode.value == HikerTrackingMode.FOLLOW &&
                    renderer.lastCameraState.value.center == THUMSEE
            }
            assertThat(focusBottom()).isGreaterThan(0.dp)
        }
    }

    @Test
    fun loweringTheSheetWhileBrowsingLeavesTheViewportAndCameraWhereTheyWere() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilMainLooperShows { focusBottom() > 0.dp }
            val viewportBefore = viewportBottom()
            val cameraBefore = renderer.lastCameraState.value

            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
                .performCustomAccessibilityActionWithLabel("Collapse sheet")

            composeRule.waitUntilMainLooperShows { focusBottom() == 0.dp }
            assertThat(viewportBottom()).isEqualTo(viewportBefore)
            assertThat(renderer.lastCameraState.value).isEqualTo(cameraBefore)
            assertThat(renderer.handledCommands.value).isEmpty()
        }
    }

    @Test
    fun aHikeOpenedFromThePeekingSheetIsFramedAboveTheHalfSheetItRaises() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false, importGpx = true)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), 5_000L)
            assertThat(focusBottom()).isEqualTo(0.dp)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER))
            composeRule.onNode(
                hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE) and
                    hasAnyAncestor(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS))
            ).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), 5_000L)
            composeRule.waitUntilMainLooperShows {
                renderer.handledCommands.value.any { it is MapCameraCommand.FitBounds }
            }
            val fit = renderer.handledCommands.value.last { it is MapCameraCommand.FitBounds }
            val fitFocus = checkNotNull(renderer.commandFocusPaddings.value[fit.id])
            assertThat(fitFocus.calculateBottomPadding().value)
                .isWithin(1f)
                .of(HALF_SHEET_BOTTOM.value - PEEK_SHEET_BOTTOM.value)
            assertThat(viewportBottom()).isEqualTo(PEEK_SHEET_BOTTOM)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongHikeNameLeavesTheChartInReachAndTheMapInViewWhileScrubbing() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false, importGpx = true)).use {
            openThumseeFromSearch()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_CHART), JOURNEY_WAIT_MILLIS)
            val chart = composeRule.onNodeWithTag(OpenHikesTestTags.ELEVATION_CHART).assertIsDisplayed()
            val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).getUnclippedBoundsInRoot()
            assertThat(chart.getUnclippedBoundsInRoot().bottom).isAtMost(list.bottom)
            val halfSheetTop = 640f * SHEET_HALF_SCREEN_TOP_FRACTION * density()
            assertThat(renderer.sheetTop()).isWithin(1f).of(halfSheetTop)

            chart.performTouchInput {
                down(Offset(width * 0.1f, centerY))
                moveTo(Offset(width * 0.3f, centerY))
            }
            composeRule.waitUntilMainLooperShows { renderer.lastHighlight.value != null }
            val first = checkNotNull(renderer.lastHighlight.value).coordinate
            chart.performTouchInput { moveTo(Offset(width * 0.8f, centerY)) }
            composeRule.waitUntilMainLooperShows {
                val current = renderer.lastHighlight.value
                current != null && current.coordinate != first
            }
            assertThat(renderer.sheetTop()).isWithin(1f).of(halfSheetTop)
            chart.performTouchInput { up() }
        }
    }

    @Test
    fun turningIntoTheSidePanelDropsThePaddingAFitForTheHalfSheetLeftOnTheCamera() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = false, importGpx = true)).use { scenario ->
            openThumseeFromSearch()
            composeRule.waitUntilMainLooperShows { appliedBottom() > 0.dp }

            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), 5_000L)
            composeRule.waitUntilMainLooperShows { appliedBottom() == 0.dp }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun theSidePanelAlreadyLeavesTheMapOutOfTheViewportSoMovesNeedNoExtraRoom() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilMainLooperShows { renderer.lastCameraFocusPadding.value != null }
            assertThat(focusBottom()).isEqualTo(0.dp)
        }
    }

    @Test
    fun anExpandedSheetTellsTheMapItsOwnEdgeAboveTheHalfHeightTheCameraFramesFor() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilMainLooperShows { focusBottom() > 0.dp }
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
                .performCustomAccessibilityActionWithLabel("Expand sheet")

            // Place pins use this edge to stay out of accessibility under the sheet, where the half
            // height camera inset would still count them as clear.
            val halfSheetTopPx = (WINDOW_HEIGHT - HALF_SHEET_BOTTOM).value * density()
            composeRule.waitUntilMainLooperShows { renderer.sheetTop() < halfSheetTopPx - 1f }
            assertThat(focusBottom().value).isWithin(1f).of(HALF_SHEET_BOTTOM.value - PEEK_SHEET_BOTTOM.value)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun theSidePanelTellsTheMapNoSheetCoversItFromBelow() {
        ActivityScenario.launch<MainActivity>(baseIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(renderer.sheetTop()).isPositiveInfinity()
        }
    }

    private fun density(): Float = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density

    private fun focusBottom(): Dp = renderer.lastCameraFocusPadding.value?.calculateBottomPadding() ?: 0.dp

    private fun appliedBottom(): Dp = renderer.appliedCameraPadding.value?.calculateBottomPadding() ?: 0.dp

    private fun openThumseeFromSearch() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), 5_000L)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
        composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER))
        composeRule.onNode(
            hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE) and
                hasAnyAncestor(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS))
        ).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), 5_000L)
        composeRule.waitUntilMainLooperShows {
            renderer.handledCommands.value.any { it is MapCameraCommand.FitBounds }
        }
    }

    private fun viewportBottom(): Dp? = renderer.lastViewportPadding.value?.calculateBottomPadding()

    private fun baseIntent(expandedSheet: Boolean, importGpx: Boolean = false): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet.toString())
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            if (importGpx) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
    }

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)

        // The 891dp window has no system bars under Robolectric: the sheet peeks 112dp, and at
        // half height its top rests 48% of the way down.
        val PEEK_SHEET_BOTTOM = 112.dp
        val WINDOW_HEIGHT = 891.dp
        val HALF_SHEET_BOTTOM = WINDOW_HEIGHT * 0.52f
    }
}
