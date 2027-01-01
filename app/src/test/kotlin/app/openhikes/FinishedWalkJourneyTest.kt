package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A walk that reaches its trail's end by itself, with the trail's own screen closed. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class FinishedWalkJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var reviewPrompt: FakeAppReviewPrompt

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        quickSettingsCommandRelay.clear()
        runBlocking { trailWalkController.endWalk() }
    }

    @Test
    fun aTrailFinishedOverTheHomeMapOpensItsSummaryOnce() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            val route = startWalkAndCloseItsTrail()

            walk(route)

            waitForScreen(OpenHikesTestTags.WALK_SUMMARY_SCREEN)
            assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
            scenario.recreate()
            waitForScreen(OpenHikesTestTags.WALK_SUMMARY_SCREEN)
            Espresso.pressBack()
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            scenario.recreate()
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).assertDoesNotExist()
            assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
        }
    }

    @Test
    fun aTrailFinishedWithTheAppInTheBackgroundOpensItsSummaryOnTheReturn() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            val route = startWalkAndCloseItsTrail()
            scenario.moveToState(Lifecycle.State.CREATED)

            walk(route)
            scenario.moveToState(Lifecycle.State.RESUMED)

            waitForScreen(OpenHikesTestTags.WALK_SUMMARY_SCREEN)
            composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.lastEndedWalk == null }
        }
    }

    @Test
    fun aTrailFinishedUnderTheTrailMakerLeavesItOpenAndTheHikeOpensOnItsDetailsLater() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            val route = startWalkAndCloseItsTrail()
            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)
            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)

            walk(route)

            composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.lastEndedWalk == null }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
            waitForScreen(OpenHikesTestTags.HIKE_LIST)
            composeRule.onNode(hasText(TRAIL_TITLE, substring = true)).performClick()
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).assertDoesNotExist()
        }
    }

    /** Confirming it deletes the trail, and its walks with it. */
    @Test
    fun aTrailFinishedUnderItsDeleteQuestionLeavesTheQuestionOpen() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            val route = startWalkAndCloseItsTrail()
            val hikeId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id.value }
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hikeId)).performTouchInput { longClick() }
            waitForScreen(OpenHikesTestTags.hikeRowDelete(hikeId))
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRowDelete(hikeId)).performClick()
            waitForScreen(OpenHikesTestTags.HIKE_DELETE_DIALOG)

            walk(route)

            composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.lastEndedWalk == null }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_DIALOG).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_CANCEL_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_DELETE_DIALOG), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).assertDoesNotExist()
        }
    }

    private fun startWalkAndCloseItsTrail(): List<RouteCoordinate> {
        composeRule.waitUntilAtLeastOneExists(hasText(TRAIL_TITLE, substring = true), JOURNEY_WAIT_MILLIS)
        composeRule.onNode(hasText(TRAIL_TITLE, substring = true)).performClick()
        waitForScreen(OpenHikesTestTags.WALK_TOGGLE)
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
        composeRule.waitUntilMainLooperShows { trailWalkController.sessionState.value.isWalkActive }
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
        waitForScreen(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS)
        return runBlocking {
            val hikeId = hikeRepository.hikes.first { it.isNotEmpty() }.first().id
            checkNotNull(hikeRepository.observeHike(hikeId).first()).route
        }
    }

    private fun walk(route: List<RouteCoordinate>) {
        for (point in route) {
            clock.advanceBy(Duration.ofSeconds(15))
            val fix = LocationFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0
            )
            composeRule.emitFixAndWaitUntilHandled(locationFeed, fix)
        }
        composeRule.waitUntilMainLooperShows { !trailWalkController.sessionState.value.isWalkActive }
    }

    private fun waitForScreen(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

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
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
    }

    private companion object {
        const val TRAIL_TITLE = "Thumsee Loop"
    }
}
