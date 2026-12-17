package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.TestClock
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
 * The name a recording is offered names the town it started in, and never waits for it: with no
 * signal at the trailhead the stop sheet opens at once with the time-of-day name, and a town that
 * answers after the save does not rename the hike.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordingStartTownJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var townSource: FakeRecordingStartTownSource

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        townSource.release()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun stopSheetOffersTheStartingTownAndSavesIt() {
        townSource.town = TOWN
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingAndWalk()
            composeRule.waitUntilMainLooperShows {
                runBlocking { recordingController.suggestedTitle() }.startsWith("$TOWN – ")
            }
            // Asked once, about where the walk began.
            assertThat(townSource.askedStarts).containsExactly(GeoCoordinate(FIRST_LATITUDE, LONGITUDE))
            val offered = runBlocking { recordingController.suggestedTitle() }

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD) and hasText(offered),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(offered))
                .assertIsDisplayed()
        }
    }

    @Test
    fun withNoSignalTheNameIsOfferedAtOnceAndALateTownNeverRenamesTheHike() {
        townSource.holdAnswers = true
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingAndWalk()
            composeRule.waitUntilMainLooperShows { townSource.askedStarts.isNotEmpty() }
            val offered = runBlocking { recordingController.suggestedTitle() }
            assertThat(offered).doesNotContain(TOWN)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD) and hasText(offered),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)

            // The trailhead's answer finally arrives, after the hike was saved.
            townSource.release(TOWN)
            composeRule.waitForIdle()
            composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText(offered))
                .assertIsDisplayed()
            val saved = runBlocking { hikeRepository.hikes.first() }
            assertThat(saved.map { hike -> hike.title to hike.customName }).containsExactly(offered to null)
        }
    }

    private fun startRecordingAndWalk() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilMainLooperShows {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
        emitFix(FIRST_LATITUDE)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(SECOND_LATITUDE)
        composeRule.waitUntilMainLooperShows {
            recordingController.state.value.phase == RecordingPhase.RECORDING &&
                recordingController.stats.value.pointCount >= 2
        }
    }

    private fun emitFix(latitude: Double) {
        val fix = LocationFix(
            latitude = latitude,
            longitude = LONGITUDE,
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
        const val TOWN = "Bad Reichenhall"
        const val FIRST_LATITUDE = 47.71842
        const val SECOND_LATITUDE = 47.71900
        const val LONGITUDE = 12.83177
    }
}
