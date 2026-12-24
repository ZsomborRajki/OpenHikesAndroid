package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
class DefaultRecordingControllerJournalFlushTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun oneFailedWriteWhileWalkingLeavesTheRecordingRunningWithEachPointOnDiskOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-one-failed-append")
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            harness.clock.advanceBy(Duration.ofSeconds(6))
            advanceTimeBy(6_000L)
            val firstFix = fixAt(lat = 47.71842, clock = harness.clock)
            harness.locationFeed.emitFix(firstFix)
            runCurrent()

            assertThat(handleFactory.syncAttempts).isEqualTo(1)
            assertThat(harness.journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.locationFeed.activeProfile.value).isNotNull()

            harness.clock.advanceBy(Duration.ofSeconds(6))
            advanceTimeBy(6_000L)
            val secondFix = fixAt(lat = 47.71850, clock = harness.clock)
            harness.locationFeed.emitFix(secondFix)
            runCurrent()
            harness.clock.advanceBy(Duration.ofSeconds(6))
            advanceTimeBy(6_000L)
            runCurrent()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(harness.controller.stats.value.pointCount).isEqualTo(2)
            val loaded = checkNotNull(TrackJournal(journalDir, harness.clock, dispatcher).loadSession())
            assertThat(loaded.points.map { it.timestampEpochMillis })
                .containsExactly(firstFix.timestampEpochMillis, secondFix.timestampEpochMillis)
                .inOrder()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun oneShotLifecycleFlushFailureRetriesAndPersistsQuietSessionExactOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-one-shot-flush")
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            val firstFix = fixAt(lat = 47.71842, clock = harness.clock)
            harness.locationFeed.emitFix(firstFix)
            runCurrent()

            harness.controller.flushJournal()
            runCurrent()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(handleFactory.syncAttempts).isEqualTo(1)
            assertThat(harness.journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

            harness.clock.advanceBy(Duration.ofSeconds(60))
            advanceTimeBy(60_000L)
            runCurrent()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(handleFactory.syncAttempts).isEqualTo(2)

            val freshReader = TrackJournal(journalDir, harness.clock, dispatcher)
            val loaded = checkNotNull(freshReader.loadSession())
            assertThat(loaded.metadata.sessionId).isEqualTo(harness.controller.state.value.sessionId)
            assertThat(loaded.points).hasSize(1)
            assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(firstFix.timestampEpochMillis)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun sustainedLifecycleFlushFailureSurfacesStorageFailureAndRecoversExactOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-sustained-flush")
        val handleFactory = FaultyHandleFactory(failAllSynchronizes = true)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            val firstFix = fixAt(lat = 47.71842, clock = harness.clock)
            harness.locationFeed.emitFix(firstFix)
            runCurrent()

            harness.controller.flushJournal()
            runCurrent()

            harness.clock.advanceBy(Duration.ofSeconds(60))
            advanceTimeBy(60_000L)
            runCurrent()

            val expectedAttempts = 1 + TrackJournal.MAX_FLUSH_RETRY_ATTEMPTS
            assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            assertThat(harness.locationFeed.activeProfile.value).isNull()

            harness.clock.advanceBy(Duration.ofMinutes(5))
            advanceTimeBy(300_000L)
            runCurrent()
            assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)

            handleFactory.failAllSynchronizes = false
            harness.controller.dismissFailure()
            harness.controller.resume()
            runCurrent()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            val freshReader = TrackJournal(journalDir, harness.clock, dispatcher)
            val loaded = checkNotNull(freshReader.loadSession())
            assertThat(loaded.points).hasSize(1)
            assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(firstFix.timestampEpochMillis)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun discardAndSubsequentSessionIgnoreScheduledRetryFromPreviousSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-retry-isolation")
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            val firstSessionId = checkNotNull(harness.controller.state.value.sessionId)
            harness.locationFeed.emitFix(fixAt(lat = 47.71842, clock = harness.clock))
            runCurrent()

            harness.controller.flushJournal()
            runCurrent()
            assertThat(handleFactory.syncAttempts).isEqualTo(1)

            assertThat(harness.controller.discardSession(firstSessionId)).isTrue()
            harness.clock.advanceBy(Duration.ofSeconds(1))
            harness.controller.start()
            val secondSessionId = checkNotNull(harness.controller.state.value.sessionId)
            val secondFix = fixAt(lat = 47.72500, clock = harness.clock)
            harness.locationFeed.emitFix(secondFix)
            runCurrent()

            harness.clock.advanceBy(Duration.ofSeconds(60))
            advanceTimeBy(60_000L)
            runCurrent()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.sessionId).isEqualTo(secondSessionId)
            assertThat(harness.controller.state.value.failure).isNull()

            val freshReader = TrackJournal(journalDir, harness.clock, dispatcher)
            val loaded = checkNotNull(freshReader.loadSession())
            assertThat(loaded.metadata.sessionId).isEqualTo(secondSessionId)
            assertThat(loaded.points).hasSize(1)
            assertThat(loaded.points.single().latitude).isWithin(1e-5).of(secondFix.latitude)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun failedStopDecisionReadAfterLifecycleFlushFailureKeepsRetryAndSavesFixesOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-stop-read-flush")
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 2)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            val firstFix = fixAt(lat = 47.71842, clock = harness.clock)
            harness.locationFeed.emitFix(firstFix)
            runCurrent()

            harness.controller.flushJournal()
            val decision = harness.controller.settledStopDecision(expectedSessionId = null)
            runCurrent()

            assertThat(decision?.step).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(handleFactory.syncAttempts).isEqualTo(2)

            harness.clock.advanceBy(Duration.ofSeconds(60))
            advanceTimeBy(60_000L)
            runCurrent()

            assertThat(handleFactory.syncAttempts).isEqualTo(3)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.failure).isNull()
            val loaded = checkNotNull(TrackJournal(journalDir, harness.clock, dispatcher).loadSession())
            assertThat(loaded.points.map { it.timestampEpochMillis }).containsExactly(firstFix.timestampEpochMillis)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun exhaustedFailureForBatchSavedBeforeDeliveryLeavesRecordingRunning() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("controller-stale-exhausted-failure")
        val handleFactory = FaultyHandleFactory(failAllSynchronizes = true)
        val harness = createHarness(dispatcher, journalDir, handleFactory)
        try {
            harness.controller.start()
            val firstFix = fixAt(lat = 47.71842, clock = harness.clock)
            harness.locationFeed.emitFix(firstFix)
            runCurrent()
            harness.controller.flushJournal()

            val lookupGate = CompletableDeferred<Unit>()
            harness.hikeRepository.hikeLookupGate = lookupGate
            val decision = async { harness.controller.settledStopDecision(expectedSessionId = null) }
            runCurrent()

            harness.clock.advanceBy(Duration.ofSeconds(60))
            advanceTimeBy(60_000L)
            runCurrent()
            assertThat(handleFactory.syncAttempts).isEqualTo(1 + TrackJournal.MAX_FLUSH_RETRY_ATTEMPTS)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            handleFactory.failAllSynchronizes = false
            lookupGate.complete(Unit)
            runCurrent()

            assertThat(decision.await()).isNotNull()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(harness.locationFeed.activeProfile.value).isNotNull()
            val loaded = checkNotNull(TrackJournal(journalDir, harness.clock, dispatcher).loadSession())
            assertThat(loaded.points.map { it.timestampEpochMillis }).containsExactly(firstFix.timestampEpochMillis)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        journalDir: File,
        handleFactory: TrackJournalHandleFactory
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(
            directory = journalDir,
            clock = hikeClock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = scope
        )
        val locationFeed = LocalFakeLocationFeed()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val hikeRepository = LocalFakeHikeRepository()
        val reminderController = DefaultHikeReminderController(
            LocalFakeHikeReminderNotifier(),
            userSettingsRepository,
            hikeClock,
            scope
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
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = notificationController,
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, journal, locationFeed, hikeRepository, scope, controller)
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
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val scope: CoroutineScope,
        val controller: DefaultRecordingController
    )

    private class FaultyHandleFactory(var remainingSyncFailures: Int = 0, var failAllSynchronizes: Boolean = false) :
        TrackJournalHandleFactory {
        var syncAttempts: Int = 0
            private set

        override fun open(file: File): TrackJournalHandle {
            val delegate = FileTrackJournalHandle(file)
            return object : TrackJournalHandle {
                override fun seekToEnd(): Long = delegate.seekToEnd()

                override fun write(bytes: ByteArray) = delegate.write(bytes)

                override fun synchronize() {
                    syncAttempts += 1
                    val failureMessage = when {
                        failAllSynchronizes -> "Injected sustained fsync failure"
                        remainingSyncFailures > 0 -> {
                            remainingSyncFailures -= 1
                            "Injected transient fsync failure"
                        }
                        else -> null
                    }
                    if (failureMessage != null) throw IOException(failureMessage)
                    delegate.synchronize()
                }

                override fun truncate(length: Long) = delegate.truncate(length)

                override fun close() = delegate.close()
            }
        }
    }
}
