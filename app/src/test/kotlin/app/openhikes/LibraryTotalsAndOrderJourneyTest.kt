package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeListSort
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

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class LibraryTotalsAndOrderJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun sortingCustomReorderingTotalsRecordOpenAndMapLibraryLineTapWorkEndToEnd() {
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
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            verifySortingAndReordering()
            verifyTotalsAndRecordNavigation()
            verifyMapLibraryLineTap(renderer, scenario)
        }
    }

    private fun verifySortingAndReordering() {
        composeRule.waitUntilAtLeastOneExists(hasText("Malerwinkel Loop"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()
        composeRule.waitUntilAtLeastOneExists(hasText("Rinnkendlsteig"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilAtLeastOneExists(hasText("Gotzenalm"), timeoutMillis = JOURNEY_WAIT_MILLIS)

        // Sort alphabetically: Gotzenalm appears above Rinnkendlsteig.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSortOption(HikeListSort.ALPHABETICAL.rawValue)).performClick()
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            rowTopY("Gotzenalm") < rowTopY("Rinnkendlsteig")
        }

        // Sort by Hilliest: Rinnkendlsteig (630 m) sorts above Gotzenalm (585 m) and Malerwinkel Loop (230 m).
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSortOption(HikeListSort.HILLIEST.rawValue)).performClick()
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            rowTopY("Rinnkendlsteig") < rowTopY("Gotzenalm") &&
                rowTopY("Gotzenalm") < rowTopY("Malerwinkel Loop")
        }

        // Enter reorder mode, move Gotzenalm up above Rinnkendlsteig, then exit with Done.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_REORDER_ACTION).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Move Gotzenalm up").performClick()
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            rowTopY("Gotzenalm") < rowTopY("Rinnkendlsteig")
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_DONE_BUTTON).performClick()
        composeRule.onNodeWithText("Your Order").assertIsDisplayed()
    }

    private fun verifyTotalsAndRecordNavigation() {
        // Totals stands where the order does while the History is on.
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        val totalsList = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN)
        totalsList.performScrollToKey("month_chart")
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART).assertIsDisplayed()

        totalsList.performScrollToKey("records")
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_RECORD_LONGEST).assertIsDisplayed().performClick()

        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )

        // Pop detail then totals back to library.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.LIBRARY_TOTALS_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BACK).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.LIBRARY_HISTORY_LIST),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun verifyMapLibraryLineTap(renderer: FakeTrailMapRenderer, scenario: ActivityScenario<MainActivity>) {
        composeRule.waitUntilMainLooperShows {
            (renderer.lastOverlayState.value?.libraryLines?.size ?: 0) >= 4
        }
        assertThat(renderer.lastOverlayState.value?.routes).isEmpty()

        // Move map over Gotzenalm's midpoint (47.581, 13.001) and tap the faint library line.
        val gotzenalmMid = GeoCoordinate(47.581, 13.001)
        composeRule.runOnIdle {
            renderer.simulateCameraMove(MapCameraState(center = gotzenalmMid, zoom = 14.0))
            renderer.simulateMapTap(gotzenalmMid)
        }

        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText("Gotzenalm"),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.waitUntilMainLooperShows {
            renderer.lastOverlayState.value?.routes?.size == 1 &&
                renderer.lastOverlayState.value?.libraryLines?.size == 3
        }

        // Navigate back to the library and recreate the activity (rotation): consumed tap must not re-open detail.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        scenario.recreate()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertDoesNotExist()
    }

    private fun rowTopY(title: String): Float =
        composeRule.onNodeWithText(title, substring = true).fetchSemanticsNode().positionInRoot.y
}
