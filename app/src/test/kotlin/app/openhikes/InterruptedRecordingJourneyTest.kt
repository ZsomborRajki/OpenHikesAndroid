package app.openhikes

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.InterruptedHikeNotice
import app.openhikes.core.location.LocationRegistrationResult
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeDevicePowerMonitor
import app.openhikes.core.testing.android.FakeLocationFeed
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A recording that ends by itself while the phone is in a pocket: the notification it leaves opens
 * the recording screen, goes once that was in front long enough to be read, and the hike goes on
 * from there. One that ends with the app on screen leaves none until the app is put away.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class InterruptedRecordingJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var powerMonitor: FakeDevicePowerMonitor

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var interruptedHikeNotice: InterruptedHikeNotice

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        hiltRule.inject()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // As the app's own Application does in every process.
        interruptedHikeNotice.start()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun theNotificationOpensTheRecordingScreenWhereTheHikeGoesOn() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecording()
            // Another screen is open when the phone goes into the pocket.
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
            scenario.moveToState(Lifecycle.State.CREATED)
            assertThat(notices()).isEmpty()

            endByItself()
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) { notices().isNotEmpty() }
            val notice = notices().single()

            // Coming back to the map says so there, and leaves the notification.
            scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitForIdle()
            assertThat(notices()).hasSize(1)

            val opened = shadowOf(notice.contentIntent).savedIntent
            scenario.deliverNewIntentKeepingLaunchIntent(opened)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_FAILURE_DIALOG),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) { notices().isEmpty() }

            locationFeed.nextRegistrationResult = LocationRegistrationResult.Registered
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_TRY_AGAIN_BUTTON).performScrollTo().performClick()
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) {
                recordingController.state.value.isCapturingFixes
            }
            assertThat(recordingController.stats.value.pointCount).isEqualTo(1)
        }
    }

    @Test
    fun aHikerWhoPutsThePhoneAwayAsItEndsIsToldAndOneWhoReadItOnTheScreenIsNot() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecording()
            composeRule.mainClock.autoAdvance = false
            endByItself()
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) { recordingController.hasEndedByItself() }
            assertThat(notices()).isEmpty()

            scenario.moveToState(Lifecycle.State.CREATED)
            assertThat(notices()).hasSize(1)

            composeRule.mainClock.autoAdvance = true
            scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) { notices().isEmpty() }
            scenario.moveToState(Lifecycle.State.CREATED)
            composeRule.waitForIdle()
            assertThat(notices()).isEmpty()
        }
    }

    @Test
    fun aFailureBelowTheLoweredSheetStillNotifiesWhenThePhoneIsPutAway() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecording()
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
                .performCustomAccessibilityActionWithLabel("Collapse sheet")
            composeRule.waitForIdle()
            endByItself()
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) { recordingController.hasEndedByItself() }
            composeRule.mainClock.advanceTimeBy(4_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_FAILURE_DIALOG).assertIsNotDisplayed()
            scenario.moveToState(Lifecycle.State.CREATED)
            assertThat(notices()).hasSize(1)
        }
    }

    private fun startRecording() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
        composeRule.emitFixAndWaitUntilHandled(
            locationFeed,
            LocationFix(
                latitude = 47.71842,
                longitude = 12.83177,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 4.0,
                elevationMeters = 540.0,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    /** Battery Saver comes on, and Android does not take the slower request for fixes that asks for. */
    private fun endByItself() {
        locationFeed.nextRegistrationResult = LocationRegistrationResult.ProviderUnavailable("Provider disappeared")
        powerMonitor.setPowerState(isPowerSaveMode = true, thermalSeverity = ThermalSeverity.NOMINAL)
    }

    private fun RecordingController.hasEndedByItself(): Boolean =
        state.value.failure == RecordingFailure.LocationUnavailable

    private fun notices(): List<Notification> =
        shadowOf(application.getSystemService(NotificationManager::class.java)).allNotifications.filter {
            it.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString() == "Recording stopped"
        }

    private fun launchIntent(): Intent = Intent(application, MainActivity::class.java)
        .putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        .putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        .putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        .putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        .putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        .putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        .putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
}
