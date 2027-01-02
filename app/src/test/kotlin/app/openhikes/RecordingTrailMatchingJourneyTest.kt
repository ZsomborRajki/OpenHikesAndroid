package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeBarometerFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordingTrailMatchingJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var barometerFeed: FakeBarometerFeed

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun recordSnapsLiveShowsCheckRouteNoticeAndSwitchingToGpsSavesCleanly() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            recordReviewableTraceAndStop()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ROUTE_CHECK), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ROUTE_CHECK).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ROUTE_TRIM_FIGURES), WAIT_TIMEOUT_MILLIS)
            val editList = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN)
            editList.performScrollToKey("checks")
            composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECKS_CARD).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.REVIEW_CHOICE_GPS).performClick()
            composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
                composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.ROUTE_CHECKS_CONFIRM)).fetchSemanticsNodes()
                    .isEmpty()
            }
            // Save stays disabled while the GPS choice is put back together off the main thread.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ROUTE_TRIM_SAVE) and isEnabled(),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_SAVE).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            // The screen shows the hike as it last read it until the saved one arrives from the database.
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_ROUTE_CHECK), WAIT_TIMEOUT_MILLIS)
        }
    }

    @Test
    fun recordAndConfirmLooksGoodDismissesCheckRouteNoticeWithoutRouteChanges() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            recordReviewableTraceAndStop()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_ROUTE_CHECK), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ROUTE_CHECK).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ROUTE_TRIM_FIGURES), WAIT_TIMEOUT_MILLIS)
            val editList = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_EDIT_SCREEN)
            editList.performScrollToKey("looks_good")
            composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_CHECKS_CONFIRM).assertIsDisplayed().performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_ROUTE_CHECK), WAIT_TIMEOUT_MILLIS)
        }
    }

    private fun recordReviewableTraceAndStop() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }

        barometerFeed.emitRelativeAltitude(0.0)
        TestFixtures.REVIEWABLE_TRACE.forEachIndexed { idx, coord ->
            if (idx > 0) {
                clock.advanceBy(Duration.ofSeconds(10))
                barometerFeed.emitRelativeAltitude(idx * 3.0)
            }
            emitFix(coord)
        }

        composeRule.waitUntilAtLeastOneExists(hasText("Recording"), timeoutMillis = WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL),
            WAIT_TIMEOUT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL)
            .assertContentDescriptionContains("Thumsee Ridge Path", substring = true)

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON),
            WAIT_TIMEOUT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()
    }

    private fun emitFix(coord: GeoCoordinate) {
        val fix = LocationFix(
            latitude = coord.latitude,
            longitude = coord.longitude,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        runBlocking { locationFeed.emitFix(fix) }
    }

    private fun buildLaunchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            putExtra(LaunchConfigReader.EXTRA_TRAIL_GRAPH, TestFixtures.THUMSEE_RIDGE_PATH_GRAPH_NAME)
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
