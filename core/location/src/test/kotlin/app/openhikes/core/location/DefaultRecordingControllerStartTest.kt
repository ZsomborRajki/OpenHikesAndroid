package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
class DefaultRecordingControllerStartTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun startAndPermissionResultPublishCapturingFixesAndActiveTogetherOnceSessionDraftIsClaimed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        val observed = mutableListOf<RecordingSessionState>()
        val collector = harness.scope.launch(UnconfinedTestDispatcher(testScheduler)) {
            harness.controller.state.collect { observed.add(it) }
        }
        try {
            val startGate = CompletableDeferred<Unit>()
            harness.hikeRepository.createDraftGate = startGate
            val startJob = launch(dispatcher) { harness.controller.start() }
            testScheduler.runCurrent()

            val midStart = harness.controller.state.value
            assertThat(midStart.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(midStart.isCapturingFixes).isFalse()
            assertThat(midStart.isActive).isFalse()
            assertThat(midStart.isStoppable).isFalse()

            startGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            startJob.join()

            val started = harness.controller.state.value
            assertThat(started.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(started.isCapturingFixes).isTrue()
            assertThat(started.isActive).isTrue()
            assertThat(started.isStoppable).isTrue()
            assertThat(started.sessionId).isNotNull()

            harness.controller.discard()
            testScheduler.advanceUntilIdle()

            val permissionGate = CompletableDeferred<Unit>()
            harness.hikeRepository.createDraftGate = permissionGate
            val permissionJob = launch(dispatcher) { harness.controller.onPermissionResult(grantedFine = true) }
            testScheduler.runCurrent()

            val midPermissionStart = harness.controller.state.value
            assertThat(midPermissionStart.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(midPermissionStart.isCapturingFixes).isFalse()
            assertThat(midPermissionStart.isActive).isFalse()

            permissionGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            permissionJob.join()

            assertThat(observed).isNotEmpty()
            observed.forEach { state ->
                assertThat(state.phase == RecordingPhase.WAITING_FOR_FIX && state.sessionId == null).isFalse()
                if (state.isCapturingFixes) {
                    assertThat(state.isActive).isTrue()
                    assertThat(state.sessionId).isNotNull()
                }
            }
        } finally {
            collector.cancel()
            harness.scope.cancel()
        }
    }

    private fun createHarness(dispatcher: CoroutineDispatcher): StartHarness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(tempFolder.newFolder(), hikeClock, dispatcher, flushScope = scope)
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = LocalFakeLocationFeed(),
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
        return StartHarness(scope = scope, hikeRepository = hikeRepository, controller = controller)
    }

    private data class StartHarness(
        val scope: CoroutineScope,
        val hikeRepository: LocalFakeHikeRepository,
        val controller: DefaultRecordingController
    )
}
