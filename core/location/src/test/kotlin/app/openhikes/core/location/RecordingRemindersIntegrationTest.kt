package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
            assertThat(harness.reminderNotifier.postedKinds).contains(HikeReminderKind.LONG_AUTO_PAUSE)

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.72040, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(47.72100, harness.clock))
            harness.reminderController.settle()
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
            assertThat(harness.reminderNotifier.withdrawn).contains(HikeReminderKind.LONG_AUTO_PAUSE)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        launchConfig: LaunchConfig = LaunchConfig.Production
    ): Harness {
        val clock = TestClock()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(tempFolder.newFolder(), clock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val settings = LocalFakeUserSettingsRepository()
        val reminderNotifier = LocalFakeHikeReminderNotifier()
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = scope
        )
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val controller = DefaultRecordingController(
            clock = clock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = settings,
            hikeRepository = LocalFakeHikeRepository(),
            journal = journal,
            notificationController = notificationController,
            serviceBridge = LocalFakeServiceBridge(),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, scope, locationFeed, settings, reminderNotifier, reminderController, controller)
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
        val reminderNotifier: LocalFakeHikeReminderNotifier,
        val reminderController: DefaultHikeReminderController,
        val controller: DefaultRecordingController
    )
}
