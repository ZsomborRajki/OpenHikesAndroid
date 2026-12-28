package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.FakeTrailMapRenderer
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
 * A tap on bare map on the home screen clears the way to it, as in Google Maps: a raised sheet
 * drops first, then the chrome hides until the next tap or Back, leaving the map credits.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class BareMapTapJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aTapHidesTheChromeAndTheSheetAndTheNextTapBringsThemBack() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = false)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val cameraBefore = renderer.lastCameraState.value

            tapBareMap()

            CHROME_TAGS.forEach { tag -> composeRule.waitUntilDoesNotExist(hasTestTag(tag), WAIT_MILLIS) }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() >= rootBottom() }
            assertThat(renderer.lastCameraState.value).isEqualTo(cameraBefore)

            tapBareMap()

            CHROME_TAGS.forEach { tag -> composeRule.waitUntilExactlyOneExists(hasTestTag(tag), WAIT_MILLIS) }
            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() < rootBottom() }
        }
    }

    @Test
    fun hidingTheSheetMovesFocusFromWeatherToCreditsUntilTheSheetReturns() {
        val intent = homeIntent(expandedSheet = false)
            .putExtra(LaunchConfigReader.EXTRA_WEATHER, WeatherLaunchScenarios.SEEDED)
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            val weather = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
            val credits = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_CHIP), WAIT_MILLIS)
            weather.requestFocus().assertIsFocused()

            tapBareMap()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            credits.assertIsFocused()
            composeRule.onRoot().performKeyInput {
                pressKey(Key.Tab)
                pressKey(Key.Tab)
            }
            credits.assertIsFocused()
            composeRule.onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            credits.assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG), WAIT_MILLIS)

            tapBareMap()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_CHIP), WAIT_MILLIS)
            weather.requestFocus().assertIsFocused()
            composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN), WAIT_MILLIS)
        }
    }

    @Test
    fun aTapWithTheSheetRaisedLowersItBeforeHidingAnything() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val halfTop = sheetTop()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertIsDisplayed()

            tapBareMap()

            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() > halfTop }
            composeRule.waitForIdle()
            assertThat(sheetTop()).isLessThan(rootBottom())
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).assertIsNotDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).assertIsDisplayed()
        }
    }

    @Test
    fun backBringsTheChromeBackInsteadOfLeavingTheApp() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = false)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            tapBareMap()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)

            Espresso.pressBack()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            scenario.onActivity { activity -> assertThat(activity.isFinishing).isFalse() }
        }
    }

    @Test
    fun talkBackGetsTheSameStepsAsAnActionOnTheMap() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            val halfTop = sheetTop()

            mapNode().performCustomAccessibilityActionWithLabel("Collapse sheet")
            composeRule.waitUntil(timeoutMillis = WAIT_MILLIS) { sheetTop() > halfTop }

            mapNode().performCustomAccessibilityActionWithLabel("Hide map controls")
            CHROME_TAGS.forEach { tag -> composeRule.waitUntilDoesNotExist(hasTestTag(tag), WAIT_MILLIS) }

            mapNode().performCustomAccessibilityActionWithLabel("Show map controls")
            CHROME_TAGS.forEach { tag -> composeRule.waitUntilExactlyOneExists(hasTestTag(tag), WAIT_MILLIS) }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun theSidePanelStaysPutWhenTheMapIsTapped() {
        ActivityScenario.launch<MainActivity>(homeIntent(expandedSheet = true)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)

            tapBareMap()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).assertIsDisplayed()
        }
    }

    private fun mapNode() = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP)

    private fun tapBareMap() {
        composeRule.runOnIdle { renderer.simulateMapTap(BARE_MAP) }
    }

    private fun sheetTop(): Float = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET, useUnmergedTree = true)
        .getUnclippedBoundsInRoot().top.value

    private fun rootBottom(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot().bottom.value

    private fun homeIntent(expandedSheet: Boolean): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, expandedSheet.toString())
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        val BARE_MAP = GeoCoordinate(latitude = 47.80, longitude = 12.70)
        val CHROME_TAGS = listOf(
            OpenHikesTestTags.MAP_SEARCH,
            OpenHikesTestTags.MAP_MODES_BUTTON,
            OpenHikesTestTags.MAP_MY_LOCATION_BUTTON,
            OpenHikesTestTags.RECORD_BUTTON
        )
    }
}
