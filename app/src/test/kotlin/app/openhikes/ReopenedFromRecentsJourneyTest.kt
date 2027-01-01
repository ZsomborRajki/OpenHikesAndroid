package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.widget.EXTRA_WIDGET_DEEP_LINK
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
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

/**
 * OpenHikes reopened from its card in Recents once its screen was closed for good. Android sends the
 * intent that opened it first again, and what that one asked for was answered then: the home map
 * shows. A tap that happens now is still followed.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class ReopenedFromRecentsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var recordingEntryCoordinator: RecordingEntryCoordinator

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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
    fun theAssistantsLinksAreNotFollowedAgain() {
        runBlocking { recordingController.start() }

        for (uri in listOf(TrailWidgetDeepLink.askToStopRecordingUri(), TrailWidgetDeepLink.askToStartRecordingUri())) {
            reopenFromRecents(mainIntent().setAction(Intent.ACTION_VIEW).setData(Uri.parse(uri))) {
                composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()
                composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DIALOG).assertDoesNotExist()
                assertThat(recordingEntryCoordinator.pendingStopQuestion.value).isFalse()
            }
        }
        assertThat(recordingController.state.value.isActive).isTrue()
    }

    @Test
    fun theHikeOfAWidgetOrAWalksNotificationIsNotOpenedAgain() {
        val hikeId = seedHike()

        for (tap in listOf(widgetTap(hikeId), walkNotificationTap(hikeId))) {
            reopenFromRecents(tap) {
                composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertDoesNotExist()
            }
        }
    }

    @Test
    fun theRecordingsNotificationOpensItsScreenOnlyWhenTappedNow() {
        reopenFromRecents(recordingNotificationTap()) { scenario ->
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertDoesNotExist()

            scenario.deliverNewIntentKeepingLaunchIntent(recordingNotificationTap())

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        }
    }

    private fun reopenFromRecents(first: Intent, check: (ActivityScenario<MainActivity>) -> Unit) {
        val reopened = first.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).withTestLaunchConfig()
        ActivityScenario.launch<MainActivity>(reopened).use { scenario ->
            // Only the home screen shows the chip that opens Trail Maker.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            check(scenario)
        }
    }

    private fun seedHike(): HikeId {
        val seeding = mainIntent().withTestLaunchConfig()
            .putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        return ActivityScenario.launch<MainActivity>(seeding).use {
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), JOURNEY_WAIT_MILLIS)
            runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
        }
    }

    private fun widgetTap(hikeId: HikeId): Intent =
        mainIntent().putExtra(EXTRA_WIDGET_DEEP_LINK, TrailWidgetDeepLink.hikeUri(hikeId))

    private fun walkNotificationTap(hikeId: HikeId): Intent =
        mainIntent().putExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID, hikeId.value)

    private fun recordingNotificationTap(): Intent =
        mainIntent().putExtra(RecordingForegroundService.EXTRA_OPEN_RECORDING, true)

    private fun mainIntent(): Intent = Intent(context, MainActivity::class.java)

    private fun Intent.withTestLaunchConfig(): Intent = this
        .putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        .putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        .putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        .putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        .putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        .putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        .putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
}
