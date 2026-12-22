package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeReminderNotifier
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** *Resume* on a hike reminder, from the notification's own intent to the screen the hiker ends on. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HikeReminderResumeJourneyTest {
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
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var hikeReminderNotifier: FakeHikeReminderNotifier

    @Inject
    lateinit var resumeScreen: HikeReminderResumeScreen

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        hikeReminderNotifier.reset()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        hikeReminderNotifier.reset()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aRecordingPausedByAProcessThatIsGoneGoesOnInTheOpenedApp() {
        val sessionId = writePausedJournal()
        val mainIntent = tapResume(LiveUpdateActionTarget.Recording(sessionId))

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { recordingController.state.value.isRunning }
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.RESUME_RECORDING in hikeReminderNotifier.withdrawn
            }
        }
    }

    @Test
    fun aReminderThatNamesNoOutingOnlyOpensTheApp() {
        val sessionId = writePausedJournal()
        val mainIntent = tapResume(target = null)

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.phase == RecordingPhase.PAUSED
            }
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                quickSettingsCommandRelay.pendingCommand.value == null
            }
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        }
    }

    @Test
    fun aPausedWalkGoesOnAndItsTrailIsShown() {
        val launch = Intent(context, MainActivity::class.java).withTestLaunchConfig()
            .putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        ActivityScenario.launch<MainActivity>(launch).use {
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE, substring = true),
                WAIT_TIMEOUT_MILLIS
            )
            val hike = runBlocking {
                checkNotNull(hikeRepository.observeHike(hikeRepository.hikes.first().first().id).first())
            }
            val profile = RouteProfile.from(hike.route)
            runBlocking { trailWalkController.startByHand(hike.id) }
            emitFixOnTrail(profile, distanceMeters = 100.0, after = Duration.ofSeconds(15))
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.progressState.value.lastMatchedDistanceMeters != null
            }
            runBlocking { trailWalkController.pause() }
            emitFixOnTrail(profile, distanceMeters = 750.0, after = Duration.ofMinutes(10))
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.RESUME_WALK in hikeReminderNotifier.postedKinds
            }

            tapResume(hikeReminderNotifier.postedReminders.single().target)

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.FOLLOWING
            }
            assertThat(trailWalkController.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        }
    }

    /** Opens what the notification's button opens, and returns the intent it hands MainActivity. */
    private fun tapResume(target: LiveUpdateActionTarget?): Intent {
        val controller = Robolectric
            .buildActivity(QuickSettingsCommandActivity::class.java, resumeScreen.intentFor(target))
            .create()
        val mainIntent = checkNotNull(Shadows.shadowOf(controller.get()).nextStartedActivity)
        assertThat(mainIntent.component?.className).isEqualTo(MainActivity::class.java.name)
        controller.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return mainIntent
    }

    /** What a recording paused before Android closed the app leaves on the device. */
    private fun writePausedJournal(): String = runBlocking {
        val sessionId = UUID.randomUUID().toString()
        val journal = TrackJournal(journalDir, clock, ioDispatcher)
        journal.start(
            sessionId = sessionId,
            startedAtEpochMillis = clock.now().toEpochMilli(),
            title = "Morning Hike"
        )
        for (latitude in listOf(47.71842, 47.71900, 47.71960)) {
            journal.append(
                RecordingPoint(
                    latitude = latitude,
                    longitude = 12.83177,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    speedMps = 1.4
                )
            )
            clock.advanceBy(Duration.ofSeconds(10))
        }
        journal.pause(atEpochMillis = clock.now().toEpochMilli())
        journal.close()
        clock.advanceBy(Duration.ofMinutes(20))
        sessionId
    }

    private fun emitFixOnTrail(profile: RouteProfile, distanceMeters: Double, after: Duration) {
        clock.advanceBy(after)
        val coordinate = checkNotNull(profile.coordinateAt(distanceMeters))
        runBlocking {
            locationFeed.emitFix(
                LocationFix(
                    latitude = coordinate.latitude,
                    longitude = coordinate.longitude,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 6.0,
                    elevationMeters = 535.0,
                    speedMps = 1.3
                )
            )
        }
    }

    private fun Intent.withTestLaunchConfig(): Intent = apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
