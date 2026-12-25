package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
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
class RecordingLocationRegistrationFailureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun startFailureStopsSensorsAndServiceAndRetryEntersWaitingForFix() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            harness.locationFeed.startRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("No usable provider")
            }

            harness.controller.start()
            testScheduler.runCurrent()

            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertThat(failed.isCapturingFixes).isFalse()
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            assertThat(harness.motionFeed.isRunning).isFalse()
            assertThat(harness.barometerFeed.isRunning).isFalse()
            assertThat(harness.serviceBridge.stopServiceCount).isAtLeast(1)

            // Retry once registration becomes available: enters WAITING_FOR_FIX with active profile
            // (distinct from a registration failure).
            harness.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
            harness.controller.dismissFailure()
            harness.controller.resume()
            testScheduler.runCurrent()

            val waiting = harness.controller.state.value
            assertThat(waiting.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(waiting.failure).isNull()
            assertThat(waiting.isCapturingFixes).isTrue()
            assertThat(harness.locationFeed.activeProfile.value).isNotNull()
            assertThat(harness.motionFeed.isRunning).isTrue()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aRecordingRunsOnlyOnceItsLocationRequestIsTaken() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            val runningWhileAsked = mutableListOf<Boolean>()
            var answer: LocationRegistrationResult = LocationRegistrationResult.ProviderUnavailable("Location is off")
            harness.locationFeed.startRegistrationResult = {
                assertThat(harness.controller.state.value.isCapturingFixes).isTrue()
                runningWhileAsked += harness.controller.state.value.isRunning
                answer
            }

            harness.controller.start()
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.isRunning).isFalse()

            answer = LocationRegistrationResult.Registered
            harness.controller.dismissFailure()
            harness.controller.resume()
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.isRunning).isTrue()

            harness.controller.pause()
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.isRunning).isFalse()

            answer = LocationRegistrationResult.ProviderUnavailable("Location is off")
            harness.locationFeed.stopUpdates()
            harness.controller.resume()
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.isRunning).isFalse()
            assertThat(runningWhileAsked).containsExactly(false, false, false)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun startPermissionRevokedAtRegistrationSurfacesLocationDenied() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            harness.locationFeed.startRegistrationResult = {
                LocationRegistrationResult.PermissionDenied(LocationPermissionStatus.DENIED)
            }

            harness.controller.start()
            testScheduler.runCurrent()

            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationDenied)
            assertThat(failed.isCapturingFixes).isFalse()
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            assertThat(harness.motionFeed.isRunning).isFalse()
            assertThat(harness.serviceBridge.stopServiceCount).isAtLeast(1)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun resumeFailurePreservesJournalAndPriorFixesAndRetryDoesNotJoinDistanceAcrossGap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            harness.controller.start()
            testScheduler.runCurrent()

            harness.emitFix(47.71800, 12.83100, stepMillis = 1_000L)
            harness.emitFix(47.71830, 12.83100, stepMillis = 5_000L)
            testScheduler.runCurrent()

            val beforePause = harness.controller.state.value
            assertThat(beforePause.phase).isEqualTo(RecordingPhase.RECORDING)
            val distanceBeforePause = harness.controller.stats.value.distanceMeters
            assertThat(distanceBeforePause).isGreaterThan(20.0)
            val sessionId = beforePause.sessionId!!

            harness.controller.pause()
            testScheduler.runCurrent()
            val stopsBeforeResume = harness.serviceBridge.stopServiceCount

            harness.locationFeed.startRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("GPS unavailable")
            }
            harness.controller.resume()
            testScheduler.runCurrent()

            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertThat(failed.sessionId).isEqualTo(sessionId)
            assertThat(failed.isCapturingFixes).isFalse()
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(0.01).of(distanceBeforePause)
            assertThat(harness.controller.trace.value.points).hasSize(2)
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            assertThat(harness.motionFeed.isRunning).isFalse()
            assertThat(harness.barometerFeed.isRunning).isFalse()
            assertThat(harness.serviceBridge.stopServiceCount).isGreaterThan(stopsBeforeResume)
            val pausedJournal = harness.journal.loadSession()
            assertThat(pausedJournal).isNotNull()
            assertThat(pausedJournal!!.metadata.pausedIntervals).isNotEmpty()
            assertThat(pausedJournal.metadata.pausedIntervals.last().endedAtEpochMillis).isNull()
            assertThat(pausedJournal.points).hasSize(2)

            // Retry: dismissFailure + resume (exact ViewModel Try Again flow).
            harness.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
            harness.controller.dismissFailure()
            harness.controller.resume()
            testScheduler.runCurrent()

            val resumed = harness.controller.state.value
            assertThat(resumed.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(resumed.failure).isNull()
            assertThat(harness.locationFeed.activeProfile.value).isNotNull()

            // First fix after retry (~220 m north) must start a new segment and never join distance across the gap.
            harness.emitFix(47.72030, 12.83100, stepMillis = 10_000L)
            testScheduler.runCurrent()

            assertThat(harness.controller.stats.value.distanceMeters).isWithin(0.01).of(distanceBeforePause)
            assertThat(harness.controller.trace.value.points).hasSize(3)
            val resumedJournal = harness.journal.loadSession()!!
            assertThat(resumedJournal.points).hasSize(3)
            assertThat(resumedJournal.points.last().flags and RecordingPointFlags.RESUMED).isNotEqualTo(0)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun anUnexpectedServiceFailureNeverClaimsTheRecordingResumed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val first = createHarness(dispatcher, journalDir = journalDir)
        try {
            first.controller.start()
            testScheduler.runCurrent()
            first.journal.flush()
        } finally {
            first.scope.cancel()
        }

        val second = createHarness(dispatcher, journalDir = journalDir)
        try {
            second.serviceBridge.onEnsureStarted = {
                assertThat(second.controller.state.value.recoveryState).isNotEqualTo(RecordingRecoveryState.Resumed)
                throw IllegalArgumentException("Unexpected service refusal")
            }
            second.controller.recoverOpenSession()
            val state = second.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(state.recoveryState).isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
            assertThat(second.journal.hasSession()).isTrue()
        } finally {
            second.scope.cancel()
        }
    }

    @Test
    fun recoveryFailurePreservesJournalClearsResumedNoticeAndAllowsRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("recovery-journal")
        val firstHarness = createHarness(dispatcher, journalDir = journalDir)
        val distanceBeforeCrash: Double
        try {
            firstHarness.controller.start()
            testScheduler.runCurrent()
            firstHarness.emitFix(47.71800, 12.83100, stepMillis = 1_000L)
            firstHarness.emitFix(47.71830, 12.83100, stepMillis = 5_000L)
            testScheduler.runCurrent()
            distanceBeforeCrash = firstHarness.controller.stats.value.distanceMeters
            assertThat(distanceBeforeCrash).isGreaterThan(20.0)
            firstHarness.journal.flush()
        } finally {
            firstHarness.scope.cancel()
        }

        val secondHarness = createHarness(dispatcher, journalDir = journalDir)
        try {
            secondHarness.locationFeed.startRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("No provider on recovery")
            }
            secondHarness.controller.recoverOpenSession()
            testScheduler.runCurrent()

            val failed = secondHarness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertThat(failed.recoveryState).isEqualTo(RecordingRecoveryState.Absent)
            assertThat(failed.isCapturingFixes).isFalse()
            assertThat(secondHarness.controller.stats.value.distanceMeters).isWithin(0.01).of(distanceBeforeCrash)
            assertThat(secondHarness.controller.trace.value.points).hasSize(2)
            assertThat(secondHarness.locationFeed.activeProfile.value).isNull()
            assertThat(secondHarness.motionFeed.isRunning).isFalse()
            assertThat(secondHarness.barometerFeed.isRunning).isFalse()
            assertThat(secondHarness.serviceBridge.stopServiceCount).isAtLeast(1)

            // Retry recovers cleanly without joining distance across the gap.
            secondHarness.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
            secondHarness.controller.dismissFailure()
            secondHarness.controller.resume()
            testScheduler.runCurrent()

            assertThat(secondHarness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            secondHarness.emitFix(47.72030, 12.83100, stepMillis = 15_000L)
            testScheduler.runCurrent()

            assertThat(secondHarness.controller.stats.value.distanceMeters)
                .isWithin(0.01)
                .of(distanceBeforeCrash)
            val recoveredJournal = secondHarness.journal.loadSession()!!
            assertThat(recoveredJournal.points.last().flags and RecordingPointFlags.RESUMED)
                .isNotEqualTo(0)
        } finally {
            secondHarness.scope.cancel()
        }
    }

    @Test
    fun profileChangeFailureStopsSensorsAndServicePreservesFixesAndRetryLeavesGapBoundary() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            harness.controller.start()
            testScheduler.runCurrent()

            harness.emitFix(47.71800, 12.83100, stepMillis = 1_000L)
            harness.emitFix(47.71830, 12.83100, stepMillis = 5_000L)
            testScheduler.runCurrent()

            val distanceBeforeDrop = harness.controller.stats.value.distanceMeters
            assertThat(distanceBeforeDrop).isGreaterThan(20.0)

            harness.locationFeed.updateRegistrationResult = {
                LocationRegistrationResult.ProviderUnavailable("Provider disappeared")
            }
            harness.powerMonitor.setPowerState(
                isPowerSaveMode = true,
                thermalSeverity = ThermalSeverity.NOMINAL
            )
            testScheduler.runCurrent()

            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertThat(failed.isCapturingFixes).isFalse()
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(0.01).of(distanceBeforeDrop)
            assertThat(harness.controller.trace.value.points).hasSize(2)
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            assertThat(harness.motionFeed.isRunning).isFalse()
            assertThat(harness.barometerFeed.isRunning).isFalse()
            assertThat(harness.serviceBridge.stopServiceCount).isAtLeast(1)

            // Retry after provider returns does not join distance across the failure gap.
            harness.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
            harness.locationFeed.updateRegistrationResult = { LocationRegistrationResult.Registered }
            harness.controller.dismissFailure()
            harness.controller.resume()
            testScheduler.runCurrent()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            harness.emitFix(47.72030, 12.83100, stepMillis = 10_000L)
            testScheduler.runCurrent()

            assertThat(harness.controller.stats.value.distanceMeters)
                .isWithin(0.01)
                .of(distanceBeforeDrop)
            val retriedJournal = harness.journal.loadSession()!!
            assertThat(retriedJournal.points.last().flags and RecordingPointFlags.RESUMED)
                .isNotEqualTo(0)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoPauseRefusalKeepsAcceptedFixesAndLiveRouteMatchesJournalThroughRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(
            dispatcher,
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0)
        )
        try {
            harness.locationFeed.updateRegistrationResult = { profile ->
                if (profile.reason == RecordingEnergyReason.AUTO_PAUSED) {
                    LocationRegistrationResult.ProviderUnavailable("Provider disappeared")
                } else {
                    LocationRegistrationResult.Registered
                }
            }
            harness.controller.start()
            testScheduler.runCurrent()
            harness.emitFix(47.71842, 12.83100, stepMillis = 1_000L)
            harness.emitFix(47.71880, 12.83100, stepMillis = 10_000L)
            testScheduler.runCurrent()
            // A kept fix inside the stop radius after the hiker came to rest, which a truncating
            // auto-pause would discard.
            harness.emitFix(47.71887, 12.83100, stepMillis = 2_000L)
            testScheduler.runCurrent()
            assertThat(harness.controller.trace.value.points).hasSize(3)
            // Still for longer than the auto-pause threshold.
            harness.emitFix(47.71888, 12.83100, stepMillis = 4_000L)
            testScheduler.runCurrent()

            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isEqualTo(RecordingFailure.LocationUnavailable)
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            val livePoints = harness.controller.trace.value.points
            val pausedJournal = harness.journal.loadSession()!!
            assertThat(livePoints).hasSize(3)
            assertThat(pausedJournal.points.map { it.timestampEpochMillis })
                .containsExactlyElementsIn(livePoints.map { it.timestampEpochMillis })
                .inOrder()
            assertThat(pausedJournal.metadata.pausedIntervals.last().endedAtEpochMillis).isNull()
            val distanceBeforeRetry = harness.controller.stats.value.distanceMeters

            harness.locationFeed.updateRegistrationResult = { LocationRegistrationResult.Registered }
            harness.controller.dismissFailure()
            harness.controller.resume()
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            harness.emitFix(47.72030, 12.83100, stepMillis = 10_000L)
            testScheduler.runCurrent()

            val retriedPoints = harness.controller.trace.value.points
            val retriedJournal = harness.journal.loadSession()!!
            assertThat(retriedPoints).hasSize(4)
            assertThat(retriedJournal.points.map { it.timestampEpochMillis })
                .containsExactlyElementsIn(retriedPoints.map { it.timestampEpochMillis })
                .inOrder()
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(0.01).of(distanceBeforeRetry)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        journalDir: File = tempFolder.newFolder(),
        launchConfig: LaunchConfig = LaunchConfig.Production
    ): TestHarness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val locationFeed = LocalFakeLocationFeed()
        val motionFeed = LocalFakeMotionFeed()
        val barometerFeed = LocalFakeBarometerFeed()
        val powerMonitor = LocalFakeDevicePowerMonitor()
        val serviceBridge = LocalFakeServiceBridge()
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = motionFeed,
            barometerFeed = barometerFeed,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = powerMonitor,
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(serviceBridge),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return TestHarness(
            clock = clock,
            scope = scope,
            locationFeed = locationFeed,
            motionFeed = motionFeed,
            barometerFeed = barometerFeed,
            powerMonitor = powerMonitor,
            serviceBridge = serviceBridge,
            journal = journal,
            controller = controller
        )
    }

    private data class TestHarness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val motionFeed: LocalFakeMotionFeed,
        val barometerFeed: LocalFakeBarometerFeed,
        val powerMonitor: LocalFakeDevicePowerMonitor,
        val serviceBridge: LocalFakeServiceBridge,
        val journal: TrackJournal,
        val controller: DefaultRecordingController
    ) {
        suspend fun emitFix(lat: Double, lon: Double, stepMillis: Long) {
            clock.advanceBy(Duration.ofMillis(stepMillis))
            locationFeed.emitFix(
                LocationFix(
                    latitude = lat,
                    longitude = lon,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    speedMps = 1.4
                )
            )
        }
    }
}
