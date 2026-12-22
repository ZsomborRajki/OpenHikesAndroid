package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.HikeReminderActionReceiver
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingForegroundService
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeReminderNotifier
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import app.openhikes.core.ui.R as CoreUiR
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/**
 * The buttons on a hike reminder in an app Android has closed: *Resume* from the notification's own
 * intent to the screen the hiker ends on, *Pause* from its broadcast to the disk.
 */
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
    lateinit var serviceBridge: FakeRecordingServiceBridge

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
        serviceBridge.onEnsureStarted = null
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        hikeReminderNotifier.reset()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aRecordingPausedByAProcessThatIsGoneGoesOnInTheOpenedApp() {
        val sessionId = writeJournal(isPaused = true)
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

    /** The activity that asked is gone before the recording goes on; the one after it shows it. */
    @Test
    fun aRotationWhileTheRecordingComesBackStillEndsOnItsScreen() {
        val sessionId = writeJournal(isPaused = true)
        val isResuming = CountDownLatch(1)
        val isRotated = CountDownLatch(1)
        serviceBridge.onEnsureStarted = {
            isResuming.countDown()
            isRotated.await(WAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }
        val mainIntent = tapResume(LiveUpdateActionTarget.Recording(sessionId))

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use { scenario ->
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { isResuming.count == 0L }
            scenario.recreate()
            isRotated.countDown()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.isRunning).isTrue()
        }
    }

    @Test
    fun aWalkPausedByAProcessThatIsGoneGoesOnAndItsTrailIsShown() {
        val walk = saveWalkInProgress()
        val mainIntent = tapResume(
            LiveUpdateActionTarget.Walk(HikeId(walk.hikeId), walk.startedAtEpochMillis, walk.durableWalkId)
        )

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.FOLLOWING
            }
            assertThat(trailWalkController.sessionState.value.walkedHikeId).isEqualTo(HikeId(walk.hikeId))
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.RESUME_WALK in hikeReminderNotifier.withdrawn
            }
            assertThat(serviceBridge.isServiceRunning).isTrue()
        }
    }

    @Test
    fun aRecordingAndroidRefusesTheServiceSaysSoOnItsScreenAndKeepsItsReminder() {
        val sessionId = writeJournal(isPaused = true)
        serviceBridge.onEnsureStarted = { throw REFUSAL }
        val mainIntent = tapResume(LiveUpdateActionTarget.Recording(sessionId))

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(
                hasText(context.getString(CoreUiR.string.activity_walk_resume_refused_body)),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_SCREEN).assertExists()
            assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(hikeReminderNotifier.withdrawn).doesNotContain(HikeReminderKind.RESUME_RECORDING)
        }
    }

    @Test
    fun aWalkAndroidRefusesTheServiceSaysSoOnItsTrailsPageAndKeepsItsReminder() {
        val walk = saveWalkInProgress()
        serviceBridge.onEnsureStarted = { throw REFUSAL }
        val mainIntent = tapResume(
            LiveUpdateActionTarget.Walk(HikeId(walk.hikeId), walk.startedAtEpochMillis, walk.durableWalkId)
        )

        ActivityScenario.launch<MainActivity>(mainIntent.withTestLaunchConfig()).use {
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_PHASE_REFUSED_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(trailWalkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
            assertThat(hikeReminderNotifier.withdrawn).doesNotContain(HikeReminderKind.RESUME_WALK)
        }
    }

    @Test
    fun pauseBringsBackTheRecordingAndLeavesItPausedOnDisk() {
        val sessionId = writeJournal(isPaused = false)

        context.sendBroadcast(
            Intent(context, HikeReminderActionReceiver::class.java)
                .setAction(HikeReminderActionReceiver.ACTION_REMINDER_BUTTON)
                .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_KIND, HikeReminderKind.PAUSE_RECORDING.storageKey)
                .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_ACTION, HikeReminderAction.PAUSE.wireValue)
                .putExtra(RecordingForegroundService.EXTRA_TARGET_KIND, "recording")
                .putExtra(RecordingForegroundService.EXTRA_RECORDING_SESSION_ID, sessionId)
        )

        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            val onDisk = runBlocking { TrackJournal(journalDir, clock, ioDispatcher).loadSession() }
            onDisk?.metadata?.pausedIntervals?.lastOrNull()?.let { it.endedAtEpochMillis == null } ?: false
        }
        assertThat(recordingController.state.value.sessionId).isEqualTo(sessionId)
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun aReminderThatNamesNoOutingOnlyOpensTheApp() {
        val sessionId = writeJournal(isPaused = true)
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
            startFollowing(hike.id)
            emitFirstFixOnTrail(profile, distanceMeters = 100.0, after = Duration.ofSeconds(15))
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

    /** What a walk paused before Android closed the app leaves in the library. */
    private fun saveWalkInProgress(): TrailWalkRecord = runBlocking {
        val imported = hikeRepository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes())
        val hikeId = (imported as GpxImportResult.Success).importedHikes.single().id
        val hike = checkNotNull(hikeRepository.observeHike(hikeId).first())
        val startedAt = clock.now().toEpochMilli()
        clock.advanceBy(Duration.ofMinutes(10))
        val pausedAt = clock.now().toEpochMilli()
        val record = TrailWalkRecord(
            hikeId = hikeId.value,
            startedAtEpochMillis = startedAt,
            lastMatchedAtEpochMillis = pausedAt,
            lastFollowedDistanceMeters = 100.0,
            routeDistanceMeters = hike.distanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(hike.route)
        ).pausedAt(pausedAt)
        hikeRepository.saveWalkInProgress(hikeId, record).getOrThrow()
        clock.advanceBy(Duration.ofMinutes(20))
        record
    }

    /** What a recording leaves on the device when Android closes the app. */
    private fun writeJournal(isPaused: Boolean): String = runBlocking {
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
        if (isPaused) journal.pause(atEpochMillis = clock.now().toEpochMilli())
        journal.close()
        clock.advanceBy(Duration.ofMinutes(20))
        sessionId
    }

    /**
     * Follows the trail as its page does, once the launch has settled what an earlier process left
     * open. The page of an imported hike can be there before that, and a start is refused until then.
     */
    private fun startFollowing(hikeId: HikeId) = runBlocking {
        recordingController.recoverOpenSession()
        trailWalkController.restoreAtLaunch()
        assertThat(trailWalkController.startByHand(hikeId)).isTrue()
    }

    /**
     * Gives the walk its first position, again until it has it, as a phone does: one that comes
     * before the walk listens is heard by nobody.
     */
    private fun emitFirstFixOnTrail(profile: RouteProfile, distanceMeters: Double, after: Duration) {
        clock.advanceBy(after)
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            val isMatched = trailWalkController.progressState.value.lastMatchedDistanceMeters != null
            if (!isMatched && locationFeed.hasHandledEveryFix()) {
                emitFixOnTrail(profile, distanceMeters, after = Duration.ZERO)
            }
            isMatched
        }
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
        val REFUSAL = SecurityException("Starting FGS with type location requires permissions")
    }
}
