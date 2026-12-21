package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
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
 * Raising or lowering the sheet moves the map chrome that rests on it. The buttons, badges, and
 * credits themselves show nothing new, and neither does a map framed as it was, nor the home sheet
 * when only the map's credits open.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SheetMoveMapChromeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private var shellRuns: ComposableRunWatch? = null

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        shellRuns?.close()
    }

    @Test
    fun raisingAHalfSheetToFullLeavesTheMapAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            val halfTop = awaitSheet()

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
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            val halfTop = awaitSheet()

            val ran = functionsRunWhile {
                composeRule.runOnIdle { (trailMapRenderer as FakeTrailMapRenderer).simulateMapTap(BARE_MAP) }
                composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() > halfTop }
            }

            assertThat(ran).contains("MapFloatingControls")
            assertThat(ran.intersect(MAP_CHROME_LEAVES)).isEmpty()
        }
    }

    @Test
    fun openingTheMapCreditsLeavesTheHomeSheetAlone() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { _ ->
            awaitSheet()

            val ran = functionsRunWhile {
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
                composeRule.waitUntilExactlyOneExists(
                    hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG),
                    WAIT_MILLIS
                )
            }

            assertThat(ran).contains("OpenHikesShellContent")
            assertThat(ran).containsNoneOf("defaultHomeContent.<anonymous>", "HomeSheetHost")
        }
    }

    private fun functionsRunWhile(action: () -> Unit): Set<String> {
        composeRule.waitForIdle()
        val shell = ComposableRunWatch.open(SHELL_PACKAGE).also { watch -> shellRuns = watch }
        action()
        composeRule.waitForIdle()
        shell.close()
        return shell.runs.map { run -> run.removePrefix(SHELL_PACKAGE).substringBefore(" (") }.toSet()
    }

    /** The half-height sheet's top edge, once it and the map chrome are up. */
    private fun awaitSheet(): Float {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
        composeRule.waitForIdle()
        return sheetTop()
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
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val SHELL_PACKAGE = "app.openhikes.shell."
        val BARE_MAP = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val MAP_CHROME_LEAVES = setOf(
            "MapBasemapNoticeSlot",
            "AttributionPill",
            "MapScaleBarSlot",
            "MyLocationButton",
            "RecordFloatingButton",
            "MapSecondaryToolbar"
        )
    }
}
