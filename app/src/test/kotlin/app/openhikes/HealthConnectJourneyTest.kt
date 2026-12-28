package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHealthConnectGateway
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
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

/**
 * A hiker turns on *Save Hikes to Health Connect*, records a hike that lands in Health Connect as
 * one hiking session, and deletes the hike, which takes the session with it.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HealthConnectJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var healthConnect: FakeHealthConnectGateway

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
    fun aHikeRecordedWithTheSwitchOnReachesHealthConnectAndLeavesWithTheHike() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            turnOnHealthConnectInSettings()
            assertThat(healthConnect.permissionRequestCount).isEqualTo(1)

            recordAndSaveHike()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { healthConnect.sessions.value.size == 1 }
            val stored = healthConnect.sessions.value.values.single()
            // Both fixes are at the same height, so the session has no standalone climb.
            assertThat(stored.types).containsExactly(
                HealthConnectDataType.EXERCISE,
                HealthConnectDataType.EXERCISE_ROUTE,
                HealthConnectDataType.DISTANCE
            )
            assertThat(stored.session.route).hasSize(2)
            assertThat(stored.session.distanceMeters).isGreaterThan(0.0)

            val detailList = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            detailList.performScrollToKey("closing_actions")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_BUTTON).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DELETE_CONFIRM_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { healthConnect.sessions.value.isEmpty() }
            assertThat(healthConnect.deleteCount).isEqualTo(1)
        }
    }

    @Test
    fun returningToHealthKeepsTheDenialOnlyUntilSettingsCloses() {
        healthConnect.grantOnRequest = emptySet()
        val denial = hasText("Health Connect didn’t allow OpenHikes to save exercise.", substring = true)
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            openHealthSettings()
            composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE).performClick()
            composeRule.waitUntilExactlyOneExists(denial, WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
            composeRule.onNode(denial).assertExists()

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
            openHealthSettings()
            composeRule.onNode(denial).assertDoesNotExist()
            assertThat(healthConnect.permissionRequestCount).isEqualTo(1)
        }
    }

    @Test
    fun aHikerWhoSaysNoKeepsTheSwitchOffAndNothingIsWritten() {
        healthConnect.grantOnRequest = emptySet()
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            openHealthSettings()
            composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE).performClick()

            composeRule.waitUntilAtLeastOneExists(
                hasText("Health Connect didn’t allow OpenHikes to save exercise.", substring = true),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE).assertIsOff()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()

            recordAndSaveHike()
            assertThat(healthConnect.writeCount).isEqualTo(0)
            assertThat(healthConnect.sessions.value).isEmpty()
        }
    }

    private fun turnOnHealthConnectInSettings() {
        openHealthSettings()
        val toggle = composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE)
        toggle.assertIsOff()
        toggle.performClick()
        composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
            runCatching {
                composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE).assertIsOn()
            }.isSuccess
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_CLOSE).performClick()
    }

    private fun openHealthSettings() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
        composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE).performScrollTo()
    }

    private fun recordAndSaveHike() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows { recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX }
        emitFix(lat = 47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(lat = 47.71900)
        composeRule.waitUntilAtLeastOneExists(hasText("Recording"), timeoutMillis = WAIT_TIMEOUT_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON))
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
    }

    private fun emitFix(lat: Double) {
        val fix = LocationFix(
            latitude = lat,
            longitude = 12.83177,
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
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
