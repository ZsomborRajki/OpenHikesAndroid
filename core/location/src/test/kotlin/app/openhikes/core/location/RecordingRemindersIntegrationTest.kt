package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingRemindersIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pausedRecordingMovesAwayPostsResumeReminderAndResumingWithdraws() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(47.71842, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.71900, harness.clock))

            harness.controller.pause()
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

            // Walk ~700 m north while paused -> RESUME_RECORDING posted.
            harness.clock.advanceBy(Duration.ofMinutes(10))
            harness.locationFeed.emitFix(fixAt(47.72550, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_RECORDING)
            assertThat(harness.reminderNotifier.postedReminders.single().target)
                .isEqualTo(LiveUpdateActionTarget.Recording(checkNotNull(harness.controller.state.value.sessionId)))

            harness.controller.resume()
            harness.reminderController.settle()
            assertThat(harness.reminderNotifier.withdrawn).contains(HikeReminderKind.RESUME_RECORDING)
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun stationaryRunningRecordingPostsPauseSuggestionAndAutoPauseSchedulesLongReminder() = runTest {
        val harness = createHarness(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0)
        )
        try {
            harness.settings.setAutoPauseEnabled(false)
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(47.71842, harness.clock))

            // Stay stationary across the 60 s accumulator window and then 15 min stillness threshold.
            repeat(18) {
                harness.clock.advanceBy(Duration.ofMinutes(1))
                harness.locationFeed.emitFix(fixAt(47.71842, harness.clock))
            }
            harness.reminderController.settle()
            assertThat(harness.reminderNotifier.postedKinds).containsExactly(HikeReminderKind.PAUSE_RECORDING)
            assertThat(harness.reminderNotifier.postedReminders.single().target)
                .isEqualTo(LiveUpdateActionTarget.Recording(checkNotNull(harness.controller.state.value.sessionId)))

            // Enable Auto-Pause and walk then stop -> schedules LONG_AUTO_PAUSE and withdraws when walking away.
            harness.settings.setAutoPauseEnabled(true)
            harness.clock.advanceBy(Duration.ofSeconds(15))
            harness.locationFeed.emitFix(fixAt(47.71920, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.71960, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(6))
            harness.locationFeed.emitFix(fixAt(47.71961, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()
            assertThat(harness.autoPauseAlarm.waiting?.pause?.sessionId)
                .isEqualTo(harness.controller.state.value.sessionId)

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.72040, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.72100, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
            assertThat(harness.autoPauseAlarm.waiting).isNull()
            assertThat(harness.reminderNotifier.withdrawn).contains(HikeReminderKind.LONG_AUTO_PAUSE)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun recoveringPausedRecordingStartsServiceAndPausedWatchAndDisarmsWhenServiceRefused() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = seedPausedJournal(dispatcher)
        val harness = createHarness(dispatcher, journalDir = journalDir)
        try {
            var phaseAtServiceStart: RecordingPhase? = null
            harness.serviceBridge.onEnsureStarted = { phaseAtServiceStart = harness.controller.state.value.phase }

            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.serviceBridge.ensureStartedCount).isEqualTo(1)
            assertThat(phaseAtServiceStart).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

            harness.clock.advanceBy(Duration.ofMinutes(10))
            harness.locationFeed.emitFix(fixAt(47.72550, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_RECORDING)
        } finally {
            harness.scope.cancel()
        }

        val refusedHarness = createHarness(dispatcher, journalDir = seedPausedJournal(dispatcher))
        try {
            refusedHarness.serviceBridge.onEnsureStarted = { throw IllegalStateException("FGS blocked") }
            refusedHarness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(refusedHarness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(refusedHarness.reminderController.isWatchingPausedRecording).isFalse()
            assertThat(refusedHarness.locationFeed.activeProfile.value).isNull()
        } finally {
            refusedHarness.scope.cancel()
        }
    }

    @Test
    fun delayedInitialOffSettingTearsDownPausedWatchArmedDuringRecovery() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gatedFlow = MutableSharedFlow<UserSettings>(replay = 0)
        val harness = createHarness(
            dispatcher = dispatcher,
            journalDir = seedPausedJournal(dispatcher),
            settingsRepository = LocalGatedUserSettingsRepository(gatedFlow)
        )
        try {
            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

            gatedFlow.emit(UserSettings(hikeRemindersEnabled = false))
            harness.reminderController.settle()
            assertThat(harness.reminderController.isWatchingPausedRecording).isFalse()
            assertThat(harness.locationFeed.activeProfile.value).isNull()

            harness.clock.advanceBy(Duration.ofMinutes(10))
            harness.locationFeed.emitFix(fixAt(47.72550, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.reminderNotifier.posted).isEmpty()
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        launchConfig: LaunchConfig = LaunchConfig.Production,
        journalDir: File = tempFolder.newFolder(),
        settingsRepository: UserSettingsRepository? = null
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val localSettings = LocalFakeUserSettingsRepository()
        val resolvedSettings = settingsRepository ?: localSettings
        val serviceBridge = LocalFakeServiceBridge()
        val reminderNotifier = LocalFakeHikeReminderNotifier()
        val autoPauseAlarm = LocalFakeAutoPauseReminderAlarm()
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = resolvedSettings,
            clock = hikeClock,
            applicationScope = scope,
            autoPauseAlarm = autoPauseAlarm
        )
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = resolvedSettings,
            hikeRepository = LocalFakeHikeRepository(),
            journal = journal,
            notificationController = notificationController,
            outings = OutingOwner(serviceBridge),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(
            clock = clock,
            scope = scope,
            locationFeed = locationFeed,
            settings = localSettings,
            serviceBridge = serviceBridge,
            reminderNotifier = reminderNotifier,
            autoPauseAlarm = autoPauseAlarm,
            reminderController = reminderController,
            controller = controller
        )
    }

    private suspend fun seedPausedJournal(dispatcher: CoroutineDispatcher): File {
        val dir = tempFolder.newFolder()
        val seedClock = TestClock()
        val t0 = seedClock.now().toEpochMilli()
        val seedJournal = TrackJournal(dir, seedClock, dispatcher)
        seedJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = "Paused Ridge")
        seedJournal.append(RecordingPoint(47.71842, 12.83177, t0, 4.0, 540.0))
        seedJournal.append(RecordingPoint(47.71900, 12.83177, t0 + 10_000L, 4.0, 542.0))
        seedJournal.pause(t0 + 15_000L)
        seedJournal.close()
        return dir
    }

    private fun fixAt(lat: Double, clock: TestClock): LocationFix = LocationFix(
        latitude = lat,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private data class Harness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val settings: LocalFakeUserSettingsRepository,
        val serviceBridge: LocalFakeServiceBridge,
        val reminderNotifier: LocalFakeHikeReminderNotifier,
        val autoPauseAlarm: LocalFakeAutoPauseReminderAlarm,
        val reminderController: DefaultHikeReminderController,
        val controller: DefaultRecordingController
    )
}
