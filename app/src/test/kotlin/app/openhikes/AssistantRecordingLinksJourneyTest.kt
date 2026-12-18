package app.openhikes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWidgetDeepLink
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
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
 * The Assistant's start, pause, resume, and stop exercise capabilities. Any app can send their
 * `openhikes://` links, so each one only shows the recording or puts the question on screen: the
 * recording starts, stops, or is discarded only on the hiker's own tap.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class AssistantRecordingLinksJourneyTest {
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
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var recordingEntryCoordinator: RecordingEntryCoordinator

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var reviewPrompt: FakeAppReviewPrompt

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
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun capabilitiesDeclareTheExerciseIntentsOverReadOnlyLinksTheMainActivityOpens() {
        val capabilities = ShortcutsXml.capabilities(context)

        assertThat(capabilities).containsExactly(
            "actions.intent.START_EXERCISE",
            listOf(TrailWidgetDeepLink.askToStartRecordingUri()),
            "actions.intent.PAUSE_EXERCISE",
            listOf(TrailWidgetDeepLink.recordingUri()),
            "actions.intent.RESUME_EXERCISE",
            listOf(TrailWidgetDeepLink.recordingUri()),
            "actions.intent.STOP_EXERCISE",
            listOf(TrailWidgetDeepLink.askToStopRecordingUri())
        )
        for (url in capabilities.values.flatten()) {
            assertThat(TrailWidgetDeepLink.parse(url)).isNotNull()
            val resolved = context.packageManager.resolveActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(context.packageName),
                0
            )
            assertThat(resolved?.activityInfo?.name).isEqualTo(MainActivity::class.java.name)
        }
    }

    @Test
    fun startLinkFromAColdStartOpensTheRecordingScreenAndWaitsForTheHikersTap() {
        ActivityScenario.launch<MainActivity>(linkIntent(TrailWidgetDeepLink.askToStartRecordingUri())).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_START_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitForIdle()
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_START_BUTTON).performClick()

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.isCapturingFixes
            }
        }
    }

    @Test
    fun startLinkWhileFollowingATrailOnlyAsksWhetherToEndIt() {
        val seededLaunch = homeIntent().putExtra(
            LaunchConfigReader.EXTRA_IMPORT_GPX,
            TestFixtures.THUMSEE_LOOP_FAST_NAME
        )
        ActivityScenario.launch<MainActivity>(seededLaunch).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
            val seededId = runBlocking { hikeRepository.hikes.first { it.isNotEmpty() }.first().id }
            runBlocking { trailWalkController.startByHand(seededId) }
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.isWalkActive
            }

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(TrailWidgetDeepLink.askToStartRecordingUri()))

            composeRule.waitUntilAtLeastOneExists(hasText("End active hike to record?"), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(trailWalkController.sessionState.value.isWalkActive).isTrue()
        }
    }

    @Test
    fun stopLinkPutsStopsQuestionUpAndTheRecordingKeepsGoingUntilTheHikerAnswers() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            recordTwoWalkedFixes()

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(TrailWidgetDeepLink.askToStopRecordingUri()))

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON).performClick()
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        }
    }

    /**
     * As on iOS, where the Live Activity's Stop opens the same name alert: the link only puts the
     * question up and asks for no rating by itself, while the hiker's Save in that question is a
     * save from the name question like any other and asks Google Play once.
     */
    @Test
    fun theHikersSaveInTheStopLinksQuestionAsksForARatingButTheLinkAloneNever() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            recordTwoWalkedFixes()

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(TrailWidgetDeepLink.askToStopRecordingUri()))
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(reviewPrompt.asked).isEmpty()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.isActive).isFalse()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { reviewPrompt.asked.isNotEmpty() }
            assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
        }
    }

    @Test
    fun stopLinkNeverEndsARecordingWithNothingInIt() {
        ActivityScenario.launch<MainActivity>(homeIntent()).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            runBlocking { recordingController.start() }
            val sessionId = checkNotNull(recordingController.state.value.sessionId)

            scenario.deliverNewIntentKeepingLaunchIntent(linkIntent(TrailWidgetDeepLink.askToStopRecordingUri()))

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                !recordingEntryCoordinator.pendingStopQuestion.value
            }
            composeRule.waitForIdle()
            assertThat(
                composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)).fetchSemanticsNodes()
            )
                .isEmpty()
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.isActive).isTrue()
        }
    }

    private fun recordTwoWalkedFixes() {
        runBlocking {
            recordingController.start()
            emitFix(latitude = 47.71842)
            clock.advanceBy(Duration.ofSeconds(10))
            emitFix(latitude = 47.71900)
        }
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { recordingController.stats.value.pointCount >= 2 }
    }

    private suspend fun emitFix(latitude: Double) {
        locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = clock.nowEpochMillis(),
                horizontalAccuracyMeters = 4.0,
                elevationMeters = 540.0,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    /** The intent the Assistant sends for a capability's URL template, with test launch flags. */
    private fun linkIntent(url: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .setClass(context, MainActivity::class.java)
        .withTestLaunchConfig()

    /**
     * The app opened on its home screen. Fixes are fed from there: emitting them from the test
     * thread while the recording screen collects them on the main thread would deadlock.
     */
    private fun homeIntent(): Intent = Intent(context, MainActivity::class.java).withTestLaunchConfig()

    private fun Intent.withTestLaunchConfig(): Intent = apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
