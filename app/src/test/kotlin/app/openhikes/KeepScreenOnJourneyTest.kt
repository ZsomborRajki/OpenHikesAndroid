package app.openhikes

import android.content.Context
import android.content.Intent
import android.view.View
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** *Keep the Screen On* holds the display for the hike, not for the screen that started it. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class KeepScreenOnJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Inject
    lateinit var trailWalkController: TrailWalkController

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
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aFollowedTrailKeepsTheDisplayOnOverTheMapUntilItEnds() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasText(TRAIL_TITLE, substring = true), JOURNEY_WAIT_MILLIS)
            setSwitch(true)
            composeRule.onNode(hasText(TRAIL_TITLE, substring = true)).performClick()
            waitForScreen(OpenHikesTestTags.WALK_TOGGLE)
            assertThat(scenario.keepsDisplayOn()).isFalse()

            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
            scenario.awaitDisplayKeptOn(true)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            waitForScreen(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
            composeRule.waitUntilMainLooperShows {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.PAUSED
            }
            composeRule.waitForIdle()
            assertThat(scenario.keepsDisplayOn()).isTrue()

            scenario.moveToState(Lifecycle.State.CREATED)
            assertThat(scenario.keepsDisplayOn()).isFalse()
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.awaitDisplayKeptOn(true)

            runBlocking { trailWalkController.endWalk() }
            scenario.awaitDisplayKeptOn(false)
        }
    }

    @Test
    fun aRecordingKeepsTheDisplayOnAwayFromItsScreenUntilTheSwitchIsOff() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            waitForScreen(OpenHikesTestTags.RECORD_BUTTON)
            setSwitch(true)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            waitForScreen(OpenHikesTestTags.RECORDING_BACK)
            scenario.awaitDisplayKeptOn(true)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            waitForScreen(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_BACK), JOURNEY_WAIT_MILLIS)
            assertThat(scenario.keepsDisplayOn()).isTrue()

            setSwitch(false)
            scenario.awaitDisplayKeptOn(false)
        }
    }

    private fun setSwitch(enabled: Boolean) = runBlocking { userSettingsRepository.setKeepScreenAwake(enabled) }

    private fun ActivityScenario<MainActivity>.awaitDisplayKeptOn(expected: Boolean) =
        composeRule.waitUntilMainLooperShows { keepsDisplayOn() == expected }

    private fun ActivityScenario<MainActivity>.keepsDisplayOn(): Boolean {
        var isKeptOn = false
        onActivity { activity -> isKeptOn = activity.window.decorView.allViews.any(View::getKeepScreenOn) }
        return isKeptOn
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
