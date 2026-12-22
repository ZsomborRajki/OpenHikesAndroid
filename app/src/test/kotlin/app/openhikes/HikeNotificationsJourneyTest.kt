package app.openhikes

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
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
import org.robolectric.shadows.ShadowActivity.PermissionsRequest

/** Recording with location allowed on an earlier day, against Android's own permission calls. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HikeNotificationsJourneyTest {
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
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun recordAsksForNotificationsOnceAndARefusalLeavesTheRecordingRunning() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            assertThat(scenario.lastQuestion()).isNull()

            startRecording()
            composeRule.waitUntilMainLooperShows { scenario.lastQuestion() != null }
            val question = checkNotNull(scenario.lastQuestion())
            assertThat(question.requestedPermissions).asList()
                .containsExactly(Manifest.permission.POST_NOTIFICATIONS)
            assertThat(recordingController.state.value.isCapturingFixes).isTrue()

            scenario.refuse(question)
            goOnAfterAPause()

            assertThat(recordingController.state.value.isCapturingFixes).isTrue()
            assertThat(scenario.lastQuestion()).isSameInstanceAs(question)
        }
    }

    @Test
    fun recordWithBothAllowedAsksNothing() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)

            startRecording()
            goOnAfterAPause()

            assertThat(scenario.lastQuestion()).isNull()
        }
    }

    private fun startRecording() {
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }
        composeRule.waitForIdle()
    }

    private fun goOnAfterAPause() {
        runBlocking { recordingController.pause() }
        composeRule.waitUntilMainLooperShows { !recordingController.state.value.isCapturingFixes }
        composeRule.waitForIdle()
        runBlocking { recordingController.resume() }
        composeRule.waitUntilMainLooperShows { recordingController.state.value.isCapturingFixes }
        composeRule.waitForIdle()
    }

    private fun ActivityScenario<MainActivity>.lastQuestion(): PermissionsRequest? {
        var request: PermissionsRequest? = null
        onActivity { activity -> request = shadowOf(activity).lastRequestedPermission }
        return request
    }

    @Suppress("DEPRECATION")
    private fun ActivityScenario<MainActivity>.refuse(question: PermissionsRequest) {
        onActivity { activity ->
            activity.onRequestPermissionsResult(
                question.requestCode,
                question.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED)
            )
        }
        composeRule.waitForIdle()
    }

    /** Without simulated location, so permissions are read and asked for as on a phone. */
    private fun launchIntent(): Intent = Intent(app, MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }
}
