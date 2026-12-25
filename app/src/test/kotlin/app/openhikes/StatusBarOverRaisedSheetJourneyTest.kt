package app.openhikes

import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollToKey
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.TestFixtures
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
 * With the sheet raised as far as it goes, the clock and the battery keep the look that reads on what
 * the sheet leaves behind them: the map, where the search or a hike's buttons stay above the sheet,
 * and the sheet itself on a screen with nothing over the map.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class StatusBarOverRaisedSheetJourneyTest {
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
    @Config(qualifiers = "+night")
    fun aLightMapOnADarkPhoneHasDarkIconsUntilTheSheetIsBehindThem() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            scenario.raiseTheSheetOver(MapStyleId.OPENHIKES)

            assertThat(sheetTop()).isGreaterThan(STATUS_BAR_PX)
            assertThat(scenario.hasLightIcons()).isFalse()

            composeRule.runOnIdle { renderer.simulateMapLongPress(PRESSED) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitForIdle()

            assertThat(sheetTop()).isLessThan(STATUS_BAR_PX / 2)
            assertThat(scenario.hasLightIcons()).isTrue()

            sheetHandle().performCustomAccessibilityActionWithLabel("Collapse sheet")
            composeRule.waitForIdle()

            assertThat(sheetTop()).isGreaterThan(STATUS_BAR_PX)
            assertThat(scenario.hasLightIcons()).isFalse()
        }
    }

    @Test
    fun aDarkMapOnALightPhoneHasLightIconsOverHomeAndAHikeWithButtonsOnTheMap() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            scenario.raiseTheSheetOver(MapStyleId.OPENHIKES_DARK)

            assertThat(sheetTop()).isGreaterThan(STATUS_BAR_PX)
            assertThat(scenario.hasLightIcons()).isTrue()

            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_MILLIS)
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_MILLIS)
            composeRule.waitForIdle()

            assertThat(sheetTop()).isGreaterThan(STATUS_BAR_PX)
            assertThat(scenario.hasLightIcons()).isTrue()
        }
    }

    /** The home sheet at its full height over the map of [mapStyleId], under a status bar as tall as a phone's. */
    private fun ActivityScenario<MainActivity>.raiseTheSheetOver(mapStyleId: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON), WAIT_MILLIS)
        onActivity { activity -> activity.showStatusBar() }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(mapStyleId)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(mapStyleId)).performClick()
        composeRule.waitUntilMainLooperShows { renderer.lastOverlayState.value?.mapStyleId == mapStyleId }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)

        sheetHandle().performCustomAccessibilityActionWithLabel("Expand sheet")
        // Record steps aside for a sheet at its full height.
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_MILLIS)
        composeRule.waitForIdle()
    }

    private fun MainActivity.showStatusBar() {
        val statusBars = WindowInsets.Type.statusBars()
        val insets = Insets.of(0, STATUS_BAR_PX.toInt(), 0, 0)
        window.decorView.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsets(statusBars, insets)
                .setInsetsIgnoringVisibility(statusBars, insets)
                .setVisible(statusBars, true)
                .build()
        )
    }

    private fun ActivityScenario<MainActivity>.hasLightIcons(): Boolean {
        var isAppearanceLight = false
        onActivity { activity ->
            val window = activity.window
            isAppearanceLight = WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
        }
        return !isAppearanceLight
    }

    private fun sheetHandle() = composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)

    /** In pixels, which are the same as dp on the screen these tests run on. */
    private fun sheetTop(): Float =
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top.value

    private fun homeIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val STATUS_BAR_PX = 50f
        val PRESSED = GeoCoordinate(latitude = 47.80, longitude = 12.70)
    }
}
