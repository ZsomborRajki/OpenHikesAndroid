package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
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

/**
 * Stop decisions for short recordings whose draft cannot be read: a failed keepsake lookup must
 * never pass for an empty draft, on Stop or in the guarded automatic discard.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerStopDecisionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stopAsksBeforeDiscardingShortRecordingWhoseKeepsakesCouldNotBeChecked() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            val hikeId = HikeId(sessionId)
            harness.locationFeed.emitFix(fixAt(harness.clock))
            harness.hikeRepository.addCameraPhoto(
                hikeId = hikeId,
                rawBytes = byteArrayOf(1),
                capturedAtEpochMillis = harness.clock.now().toEpochMilli(),
                coordinate = null,
                placeId = null,
                saveToSystemLibrary = false
            )

            harness.hikeRepository.failingHikeLookups = 1
            assertThat(harness.controller.settledStopDecision(sessionId)?.step)
                .isEqualTo(RecordingStopStep.CONFIRM_DISCARD)

            // The guarded discard repeats the lookup; failing again must not discard unasked.
            harness.hikeRepository.failingHikeLookups = 1
            assertThat(harness.controller.discardSessionIfEmpty(sessionId))
                .isEqualTo(EmptySessionDiscardResult.NotEmpty(RecordingStopStep.CONFIRM_DISCARD))
            assertThat(harness.controller.state.value.isActive).isTrue()
            assertThat(harness.controller.state.value.sessionId).isEqualTo(sessionId)
            assertThat(harness.hikeRepository.getHike(hikeId)?.photos).hasSize(1)
            val journaled = checkNotNull(harness.journal.loadSession())
            assertThat(journaled.metadata.sessionId).isEqualTo(sessionId)
            assertThat(journaled.points).hasSize(1)

            // Once storage reads again, Stop still asks because the draft holds a photo.
            assertThat(harness.controller.settledStopDecision(sessionId)?.step)
                .isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun stopRetriesUncheckedKeepsakesBeforeEndingEmptyRecording() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)

            harness.hikeRepository.failingHikeLookups = 1
            assertThat(harness.controller.settledStopDecision(sessionId)?.step)
                .isEqualTo(RecordingStopStep.CONFIRM_DISCARD)

            // The next Stop reads the draft, finds nothing attached, and ends the recording.
            assertThat(harness.controller.settledStopDecision(sessionId)?.step)
                .isEqualTo(RecordingStopStep.END_EMPTY)
            assertThat(harness.controller.discardSessionIfEmpty(sessionId))
                .isEqualTo(EmptySessionDiscardResult.Discarded)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.hikeRepository.getHike(HikeId(sessionId))).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(dispatcher: CoroutineDispatcher): StopDecisionHarness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(tempFolder.newFolder(), hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return StopDecisionHarness(
            clock = clock,
            scope = scope,
            journal = journal,
            locationFeed = locationFeed,
            hikeRepository = hikeRepository,
            controller = controller
        )
    }

    private fun fixAt(clock: TestClock): LocationFix = LocationFix(
        latitude = 47.71842,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private data class StopDecisionHarness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val controller: DefaultRecordingController
    )
}
