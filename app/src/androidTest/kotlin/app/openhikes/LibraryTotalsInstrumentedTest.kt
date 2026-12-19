package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.shell.ShellLayout
import app.openhikes.shell.resolveShellLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
class LibraryTotalsInstrumentedTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        hiltRule.inject()
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun librarySortReorderAndTotalsFlowAreAccessible() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_NEARBY_TRAILS, "true")
        }

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            composeRule.awaitAtLeastOne(hasText("Malerwinkel Loop"))
            showFullLibrary(scenario.shellLayout())
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_REORDER_ACTION).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).performClick()
            // Totals stands where the order does while the History is on.
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).performClick()
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST))
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).performClick()
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN))
            val totalsList = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN)
            totalsList.performScrollToKey("month_chart")
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()

            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_PLOT).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_SHOW_YEAR).assertIsDisplayed()
            composeRule.onRoot().tryPerformAccessibilityChecks()
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_SHOW_YEAR).performClick()

            totalsList.performScrollToKey("records")
            composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_RECORD_LONGEST).assertIsDisplayed().performClick()
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.onRoot().tryPerformAccessibilityChecks()
        }
    }

    /**
     * The phone's bottom sheet opens at half height, so the journey raises it with the drag handle.
     * The docked side panel is already full height and has no handle.
     */
    private fun showFullLibrary(shellLayout: ShellLayout) {
        when (shellLayout) {
            ShellLayout.BOTTOM_SHEET -> {
                composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
                composeRule.waitForIdle()
            }
            ShellLayout.SIDE_PANEL -> {
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertIsDisplayed()
                composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).assertDoesNotExist()
            }
        }
    }
}

/** The chrome the shell picks for this device's window, from the same size class the app reads. */
private fun ActivityScenario<MainActivity>.shellLayout(): ShellLayout {
    var windowSizeClass: WindowSizeClass? = null
    onActivity { activity ->
        val bounds = activity.windowManager.currentWindowMetrics.bounds
        val density = activity.resources.displayMetrics.density
        windowSizeClass = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(
            bounds.width() / density,
            bounds.height() / density
        )
    }
    return resolveShellLayout(checkNotNull(windowSizeClass))
}
