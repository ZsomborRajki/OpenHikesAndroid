package app.openhikes

import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.shell.HomeSearchViewModel
import app.openhikes.shell.MapShellViewModel
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The buttons and credits that rest on the sheet follow its edge wherever it goes, and do so by
 * being placed again only. They show nothing new when the sheet moves or a screen opens, and neither
 * does a map framed as it was, nor the home sheet when only the map's credits open.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "en-rUS-w411dp-h891dp-port")
class SheetMoveMapChromeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private var watches: List<ComposableRunWatch> = emptyList()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        watches.forEach(ComposableRunWatch::close)
    }

    @Test
    fun raisingAHalfSheetToFullLeavesTheMapAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            val halfTop = scenario.awaitSheet()

            val ran = functionsRunWhile {
                composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
                composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() < halfTop }
            }

            // The full sheet leaves the map the room the half sheet did.
            assertThat(ran).contains("MapFloatingControls")
            assertThat(ran).containsNoneOf("ShellTrailMap", "mapCameraAccessibilityActions")
        }
    }

    @Test
    fun loweringTheSheetLeavesTheButtonsAndBadgesOnTheMapAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            val halfTop = scenario.awaitSheet()
            val gaps = gapsAboveTheSheet()

            val ran = functionsRunWhile {
                composeRule.runOnIdle { (trailMapRenderer as FakeTrailMapRenderer).simulateMapTap(BARE_MAP) }
                composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() > halfTop }
            }

            assertThat(ran).contains("MapFloatingControls")
            assertThat(ran.intersect(MAP_CHROME_LEAVES)).isEmpty()
            assertRestOnTheSheet(gaps)
        }
    }

    @Test
    fun theButtonsAndCreditsFollowTheSheetThroughADragItsDetentsAndTheKeyboard() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            val halfTop = scenario.awaitSheet()
            val gaps = gapsAboveTheSheet()
            val handle = composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)

            // Still under the finger, between two detents.
            handle.performTouchInput {
                down(center)
                moveBy(Offset(x = 0f, y = DRAG_STEP.toPx()))
            }
            composeRule.waitForIdle()
            val draggedTop = sheetTop()
            assertThat(draggedTop).isGreaterThan(halfTop)
            assertRestOnTheSheet(gaps)
            handle.performTouchInput { moveBy(Offset(x = 0f, y = DRAG_STEP.toPx())) }
            composeRule.waitForIdle()
            assertThat(sheetTop()).isGreaterThan(draggedTop)
            assertRestOnTheSheet(gaps)
            handle.performTouchInput { up() }

            // The full sheet covers them; they come back on the peeking one.
            handle.performCustomAccessibilityActionWithLabel("Expand sheet")
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            handle.performCustomAccessibilityActionWithLabel("Collapse sheet")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
            composeRule.waitForIdle()
            val peekTop = sheetTop()
            assertThat(peekTop).isGreaterThan(halfTop)
            assertRestOnTheSheet(gaps)

            scenario.onActivity { activity -> activity.showKeyboardInset() }
            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() < peekTop }
            composeRule.waitForIdle()
            assertRestOnTheSheet(gaps)
        }
    }

    @Test
    fun openingAScreenLeavesTheButtonsAndBadgesOnTheMapAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            scenario.awaitSheet()

            val ran = functionsRunWhile {
                composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
                composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), WAIT_MILLIS)
            }

            // The toolbar moves up into the room the search bar leaves.
            assertThat(ran).contains("MapFloatingControls")
            assertThat(ran.intersect(MAP_CHROME_LEAVES - "MapSecondaryToolbar")).isEmpty()
        }
    }

    @Test
    fun openingTheMapCreditsLeavesTheHomeSheetAndTheButtonsAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            scenario.awaitSheet()

            val ran = functionsRunWhile {
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
                composeRule.waitUntilExactlyOneExists(
                    hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG),
                    WAIT_MILLIS
                )
            }

            assertThat(ran).contains("OpenHikesShellContent")
            assertThat(ran).containsNoneOf("defaultHomeContent.<anonymous>", "HomeSheetHost")
            assertThat(ran.intersect(MAP_CHROME_LEAVES)).isEmpty()
        }
    }

    private fun functionsRunWhile(action: () -> Unit): Set<String> {
        composeRule.waitForIdle()
        // The weather badge comes from its own module.
        watches = listOf(SHELL_PACKAGE, WEATHER_PACKAGE).map { prefix -> ComposableRunWatch.open(prefix) }
        action()
        composeRule.waitForIdle()
        watches.forEach(ComposableRunWatch::close)
        return watches.flatMap { watch -> watch.runs }
            .map { run -> run.removePrefix(SHELL_PACKAGE).removePrefix(WEATHER_PACKAGE).substringBefore(" (") }
            .toSet()
    }

    /** How far above the sheet's edge each control that rests on it ends. */
    private fun gapsAboveTheSheet(): Map<String, Float> = DOCKED_TAGS.associateWith { tag ->
        val control = composeRule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        sheetTop() - control.bottom.value
    }

    private fun assertRestOnTheSheet(expected: Map<String, Float>) {
        gapsAboveTheSheet().forEach { (tag, gap) ->
            assertWithMessage(tag).that(gap).isWithin(1f).of(expected.getValue(tag))
        }
    }

    private fun MainActivity.showKeyboardInset() {
        val ime = WindowInsets.Type.ime()
        window.decorView.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsets(ime, Insets.of(0, 0, 0, KEYBOARD_INSET_PX))
                .setVisible(ime, true)
                .build()
        )
    }

    /** The half-height sheet's top edge, once it and the map chrome are up with the settings read. */
    private fun ActivityScenario<MainActivity>.awaitSheet(): Float {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
        awaitRegionalUnits()
        composeRule.waitForIdle()
        return sheetTop()
    }

    /**
     * The settings are read on other threads, which `waitForIdle` does not wait for, and run the shell
     * and the home sheet once they arrive. Both start with metric units, so the American ones this
     * class runs in tell that they have.
     */
    private fun ActivityScenario<MainActivity>.awaitRegionalUnits() {
        lateinit var shell: MapShellViewModel
        lateinit var search: HomeSearchViewModel
        onActivity { activity ->
            val viewModels = ViewModelProvider(activity)
            shell = viewModels[MapShellViewModel::class.java]
            search = viewModels[HomeSearchViewModel::class.java]
        }
        composeRule.waitUntilMainLooperShows {
            shell.chromeUiState.value.overlayState.distanceUnit == DistanceUnit.IMPERIAL &&
                search.uiState.value.distanceUnit == DistanceUnit.IMPERIAL
        }
    }

    private fun sheetTop(): Float = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET, useUnmergedTree = true)
        .getUnclippedBoundsInRoot().top.value

    private fun homeIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            // Looking for a recording to recover shows the shell one under way for a moment.
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val SHELL_PACKAGE = "app.openhikes.shell."
        const val WEATHER_PACKAGE = "app.openhikes.feature.weather."
        const val KEYBOARD_INSET_PX = 200
        val DRAG_STEP = 70.dp
        val DOCKED_TAGS = listOf(
            OpenHikesTestTags.RECORD_BUTTON,
            OpenHikesTestTags.MAP_MY_LOCATION_BUTTON,
            OpenHikesTestTags.MAP_ATTRIBUTION
        )
        val BARE_MAP = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val MAP_CHROME_LEAVES = setOf(
            "WeatherBadgeSlot",
            "MapBasemapNoticeSlot",
            "AttributionPill",
            "MapScaleBarSlot",
            "MyLocationButton",
            "RecordFloatingButton",
            "MapSecondaryToolbar"
        )
    }
}
