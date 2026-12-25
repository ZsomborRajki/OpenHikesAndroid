package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings is a page of its own, as in Google Maps, and never a sheet over the map. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SettingsPlacementJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun onAPhoneSettingsAndItsPagesFillTheWindowAndTheSheetComesBackAsItWas() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), JOURNEY_WAIT_MILLIS)
            val sheetTop = bounds(OpenHikesTestTags.MAP_SHEET).top

            openSettings()
            assertOnlyThePageShows(OpenHikesTestTags.SETTINGS_SCREEN)

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_BACK), JOURNEY_WAIT_MILLIS)
            assertOnlyThePageShows(OpenHikesTestTags.OFFLINE_MAPS_BACK)

            scenario.pressBack()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), JOURNEY_WAIT_MILLIS)
            assertOnlyThePageShows(OpenHikesTestTags.SETTINGS_SCREEN)

            scenario.pressBack()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SHEET), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).assertIsDisplayed()
            assertThat(bounds(OpenHikesTestTags.MAP_SHEET).top.value).isWithin(1f).of(sheetTop.value)
        }
    }

    @Test
    fun theBackGestureShrinksSettingsAlsoOnceTheActivityWasMadeAnew() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), JOURNEY_WAIT_MILLIS)
            openSettings()
            assertTheBackGestureShrinksSettings(scenario)

            // As turning dark mode on does.
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), JOURNEY_WAIT_MILLIS)
            assertTheBackGestureShrinksSettings(scenario)
        }
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun onATabletSettingsTakesTheSidePanelsFullHeightBesideADimmedMap() {
        assertSettingsFillsTheSidePanelsHeight()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun onAPhoneOnItsSideSettingsTakesTheSidePanelsFullHeightToo() {
        assertSettingsFillsTheSidePanelsHeight()
    }

    private fun assertSettingsFillsTheSidePanelsHeight() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), JOURNEY_WAIT_MILLIS)
            val window = bounds(OpenHikesTestTags.APP_ROOT)
            val floating = bounds(OpenHikesTestTags.MAP_SIDE_PANEL)
            assertThat(floating.top.value).isGreaterThan(0f)

            composeRule.waitForIdle()
            ComposableRunWatch.open("app.openhikes.shell.MapSidePanel (").use { watch ->
                openSettings()
                composeRule.waitForIdle()
                assertThat(watch.runs).hasSize(1)
            }

            val full = bounds(OpenHikesTestTags.MAP_SIDE_PANEL)
            assertThat(full.top.value).isWithin(1f).of(0f)
            assertThat(full.left.value).isWithin(1f).of(0f)
            assertThat(full.height.value).isWithin(1f).of(window.height.value)
            // The map is framed against this edge, so opening Settings must not move it.
            assertThat(full.right.value).isWithin(1f).of(floating.right.value)

            // The dimmed map keeps its credits, and nothing on it can be used.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsDisplayed().assertIsNotEnabled()
            MAP_BUTTONS.forEach { tag -> composeRule.onNodeWithTag(tag).assertDoesNotExist() }
            composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT)
                .performTouchInput { click(Offset(right - 1f, center.y)) }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION)
                .performTouchInput { click() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            MAP_BUTTONS.forEach { tag -> composeRule.onNodeWithTag(tag).assertIsDisplayed() }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsEnabled()
            assertThat(bounds(OpenHikesTestTags.MAP_SIDE_PANEL).top.value).isWithin(1f).of(floating.top.value)
        }
    }

    private fun assertTheBackGestureShrinksSettings(scenario: ActivityScenario<MainActivity>) {
        composeRule.waitForIdle()
        val full = drawnWidth(OpenHikesTestTags.SETTINGS_CLOSE)

        scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(progress = 0f))
            activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(progress = 1f))
        }
        composeRule.waitForIdle()
        assertThat(drawnWidth(OpenHikesTestTags.SETTINGS_CLOSE)).isLessThan(full)

        scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
        assertThat(drawnWidth(OpenHikesTestTags.SETTINGS_CLOSE)).isWithin(0.5f).of(full)
    }

    private fun backEvent(progress: Float) =
        BackEventCompat(touchX = 0f, touchY = 0f, progress = progress, swipeEdge = BackEventCompat.EDGE_LEFT)

    private fun openSettings() {
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitForIdle()
    }

    private fun assertOnlyThePageShows(headerTag: String) {
        composeRule.waitForIdle()
        val window = bounds(OpenHikesTestTags.APP_ROOT)
        composeRule.onNodeWithTag(headerTag).assertIsDisplayed()
        assertThat(bounds(headerTag).top.value).isLessThan(window.height.value * HEADER_FRACTION)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertDoesNotExist()
        MAP_BUTTONS.forEach { composeRule.onNodeWithTag(it).assertDoesNotExist() }
    }

    /** As drawn, so with the scale of the window around it. */
    private fun drawnWidth(tag: String): Float = composeRule.onNodeWithTag(tag).getBoundsInRoot().width.value

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun ActivityScenario<MainActivity>.pressBack() {
        onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun homeIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }

    private companion object {
        const val HEADER_FRACTION = 0.1f
        val MAP_BUTTONS = listOf(
            OpenHikesTestTags.MAP_MODES_BUTTON,
            OpenHikesTestTags.MAP_MY_LOCATION_BUTTON,
            OpenHikesTestTags.RECORD_BUTTON
        )
    }
}
