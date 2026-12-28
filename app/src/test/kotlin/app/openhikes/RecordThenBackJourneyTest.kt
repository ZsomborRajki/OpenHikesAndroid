package app.openhikes

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.shell.MapShellViewModel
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Record, then straight Back to the map: the hiker walks on, and the recording they asked for runs,
 * or the map says that there is none.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordThenBackJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun backWhileTheRecordingScreenIsStillComingInLeavesTheRecordingRunning() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            recordThenBack(scenario)

            composeRule.waitUntilMainLooperShows { recordingController.state.value.isRunning }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                JOURNEY_WAIT_MILLIS
            )
        }
    }

    /** No frame is drawn after the tap: with the sheet at its peek, Back leaves the app before one could be. */
    @Test
    fun backInTheSameFrameAsTheTapLeavesTheRecordingRunning() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            tapRecordAndHoldTheNextFrame()
            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }

            composeRule.waitUntilMainLooperShows { recordingController.state.value.isRunning }
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun aTileStartSurvivesBackBeforeTheNextFrame() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.mainClock.autoAdvance = false
            scenario.onActivity { activity ->
                activity.quickSettingsCommandRelay.post(QuickSettingsCommand.START_RECORDING)
                activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitUntilMainLooperShows { recordingController.state.value.isRunning }
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun backBeforeTheRecordingScreenHasDrawnLeavesTheRecordingRunning() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            recordThenBackBeforeTheScreenIsDrawn(scenario)

            composeRule.waitUntilMainLooperShows { recordingController.state.value.isRunning }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
        }
    }

    @Test
    fun aPhoneTurnedInTheSameFrameAsTheTapStartsOneRecordingAndOpensItsScreen() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            tapRecordAndHoldTheNextFrame()
            scenario.recreate()
            composeRule.mainClock.autoAdvance = true

            composeRule.waitUntilMainLooperShows { recordingController.state.value.isRunning }
            val sessionId = recordingController.state.value.sessionId
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(recordingController.isStartPending).isFalse()
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        }
    }

    @Test
    fun aStartThatFailsAfterBackBeforeTheScreenHasDrawnIsSaidOnTheMap() {
        makeEveryStartFail()
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            recordThenBackBeforeTheScreenIsDrawn(scenario)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
            assertThat(recordingController.state.value.holdsRecording).isFalse()
        }
    }

    @Test
    fun aStartThatFailsAsTheHikerGoesBackIsSaidOnTheMapUntilRead() {
        makeEveryStartFail()
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            recordThenBack(scenario)

            val said = hasTestTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG)
            composeRule.waitUntilExactlyOneExists(said, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText("Couldn’t start hike").assertIsDisplayed()
            assertThat(recordingController.state.value.holdsRecording).isFalse()

            // A turned phone says it again, until the hiker has read it.
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(said, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText("OK").performClick()
            composeRule.waitUntilDoesNotExist(said, JOURNEY_WAIT_MILLIS)
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.onNode(said).assertDoesNotExist()
        }
    }

    /** Its sheet may be lowered to the header, so that it stayed open says nothing of what was read. */
    @Test
    fun aStartThatFailedOnTheOpenRecordingScreenIsStillSaidOnceItIsClosed() {
        makeEveryStartFail()
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            composeRule.waitUntilMainLooperShows { recordingController.state.value.phase == RecordingPhase.FAILED }
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(LONG_ENOUGH_TO_READ_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG).assertDoesNotExist()

            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
        }
    }

    /** No session can be written into a folder that is a file. */
    private fun makeEveryStartFail() {
        journalDir.deleteRecursively()
        journalDir.writeText("")
    }

    private fun tapRecordAndHoldTheNextFrame() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
    }

    /**
     * Record is available while launch still checks the library for an open walk. The tap waits for
     * that read on IO. Hold the first frame until the shell has the request so the transition's
     * frame budget never runs down waiting for the read. The same-frame journeys never wait here.
     */
    private fun tapRecordAndAwaitScreenRequest(scenario: ActivityScenario<MainActivity>) {
        tapRecordAndHoldTheNextFrame()
        val tapTime = composeRule.mainClock.currentTime
        lateinit var shell: MapShellViewModel
        scenario.onActivity { shell = ViewModelProvider(it)[MapShellViewModel::class.java] }
        composeRule.waitUntilMainLooperShows { shell.proceedToRecordingRequest.value != null }
        assertThat(composeRule.mainClock.currentTime).isEqualTo(tapTime)
    }

    /** Back as soon as it leads to the map again, which is before the recording screen is composed. */
    private fun recordThenBackBeforeTheScreenIsDrawn(scenario: ActivityScenario<MainActivity>) {
        tapRecordAndAwaitScreenRequest(scenario)
        composeRule.mainClock.advanceTimeUntil(SCREEN_FIRST_SEEN_MILLIS) { scenario.takesBack() }
        assertThat(composeRule.onAllNodesWithTag(OpenHikesTestTags.RECORDING_SCREEN).fetchSemanticsNodes()).isEmpty()
        scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.mainClock.autoAdvance = true
    }

    /** With the sheet at its peek, only a screen open over the map does. */
    private fun ActivityScenario<MainActivity>.takesBack(): Boolean {
        var takesBack = false
        onActivity { activity -> takesBack = activity.onBackPressedDispatcher.hasEnabledCallbacks() }
        return takesBack
    }

    /** Back while the recording screen is still coming in. */
    private fun recordThenBack(scenario: ActivityScenario<MainActivity>) {
        tapRecordAndAwaitScreenRequest(scenario)
        composeRule.mainClock.advanceTimeUntil(SCREEN_FIRST_SEEN_MILLIS) {
            composeRule.onAllNodesWithTag(OpenHikesTestTags.RECORDING_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        repeat(FRAMES_BEFORE_BACK) { composeRule.mainClock.advanceTimeByFrame() }
        scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
    }

    /** Without simulated location, so permissions are read as on a phone. */
    private fun launchIntent(): Intent = Intent(app, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        /** Well inside the crossfade a new screen comes in with. */
        const val SCREEN_FIRST_SEEN_MILLIS = 300L
        const val FRAMES_BEFORE_BACK = 5
        const val LONG_ENOUGH_TO_READ_MILLIS = 10_000L
    }
}
