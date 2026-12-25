package app.openhikes.core.location

import android.app.ForegroundServiceStartNotAllowedException
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLocalState
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.ThermalSeverity
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
@Suppress("TooManyFunctions")
class DefaultRecordingControllerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun startRejectsPreStartFixAndCapturesValidFixesIntoDraft() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(harness.serviceBridge.ensureStartedCount).isEqualTo(1)
            assertThat(harness.hikeRepository.hikes.first()).isEmpty()

            val preStartFix = fixAt(offsetSeconds = -5L, lat = 47.71800)
            harness.locationFeed.emitFix(preStartFix)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(harness.controller.stats.value.pointCount).isEqualTo(0)

            harness.locationFeed.emitFix(fixAt(offsetSeconds = 0L, lat = 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(offsetSeconds = 0L, lat = 47.71900, clock = harness.clock))

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.stats.value.pointCount).isEqualTo(2)
            assertThat(harness.controller.stats.value.distanceMeters).isGreaterThan(50.0)
            assertThat(harness.controller.trace.value.points).hasSize(2)
            assertThat(harness.hikeRepository.hikes.first()).isEmpty()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun permissionTransitionsAndPermissionResultRecoveryWorkCleanly() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.locationFeed.setPermission(LocationPermissionStatus.DENIED)
            harness.controller.start()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.LocationDenied)

            harness.locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
            harness.controller.onPermissionResult(grantedFine = false)
            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.PreciseLocationRequired)

            harness.locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
            harness.controller.onPermissionResult(grantedFine = true)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(harness.controller.state.value.sessionId).isNotNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun pauseStopsSensorsAndResumeMarksSegmentBoundary() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = harness.clock))

            harness.controller.pause()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

            // Turning Hike Reminders off mid-pause stops paused GPS updates completely.
            harness.userSettingsRepository.setHikeRemindersEnabled(false)
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            assertThat(harness.locationFeed.stopCount).isAtLeast(1)

            harness.clock.advanceBy(Duration.ofMinutes(2))
            harness.controller.resume()
            harness.locationFeed.emitFix(fixAt(0L, 47.72100, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.72160, clock = harness.clock))

            assertThat(harness.controller.stats.value.segments).hasSize(2)
            assertThat(harness.controller.trace.value.points[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoPauseBackdatesCutoffTakesOverManualPauseAndSplitsDepartureSegment() = runTest {
        val harness = createHarness(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0)
        )
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71880, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(6))
            harness.locationFeed.emitFix(fixAt(0L, 47.71881, clock = harness.clock))

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71940, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.72000, clock = harness.clock))
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
            assertThat(harness.controller.stats.value.segments).hasSize(2)

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.72001, clock = harness.clock))
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()

            harness.controller.pause()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
            assertThat(harness.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)
            assertThat(harness.reminderNotifier.withdrawn).contains(HikeReminderKind.LONG_AUTO_PAUSE)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun batterySaverAndThermalSeverityUpdateEnergyProfile() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            assertThat(harness.controller.state.value.energyProfile.reason).isNull()

            harness.powerMonitor.setPowerState(isPowerSaveMode = true, thermalSeverity = ThermalSeverity.SEVERE)
            assertThat(harness.controller.state.value.energyProfile.reason)
                .isEqualTo(RecordingEnergyReason.LOW_POWER_AND_HOT)
            assertThat(harness.locationFeed.activeProfile.value?.reason)
                .isEqualTo(RecordingEnergyReason.LOW_POWER_AND_HOT)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun stopFailureKeepsDraftAndJournalForRetrySave() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock).copy(elevationMeters = 0.0))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = harness.clock).copy(elevationMeters = 0.0))

            assertThat(harness.controller.settledStopDecision()?.step).isEqualTo(RecordingStopStep.ASK_NAME)
            harness.hikeRepository.nextFinalizeFailure = IOException("Disk full")

            val failed = harness.controller.stop(customName = "Ridge Attempt", offeredTitle = "Morning Hike")
            assertThat(failed.isFailure).isTrue()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.canRetrySave).isTrue()
            assertThat(harness.journal.metadataFile.exists()).isTrue()
            assertThat(harness.journal.loadSession()?.points?.map { it.elevationMeters }).containsExactly(0.0, 0.0)

            val retried = harness.controller.retrySave()
            assertThat(retried.isSuccess).isTrue()
            assertThat(retried.getOrThrow().displayTitle).isEqualTo("Ridge Attempt")
            assertThat(retried.getOrThrow().route.map { it.elevationMeters }).containsExactly(null, null)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(harness.hikeRepository.hikes.first()).hasSize(1)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun recoverOpenSessionAutoResumesRecentAndPromptsOrFinalizesOlderDrafts() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        try {
            val recentId = UUID.randomUUID().toString()
            val t0 = harness.clock.now().toEpochMilli()
            harness.journal.start(sessionId = recentId, startedAtEpochMillis = t0, title = "Recent Hike")
            harness.journal.append(pointAt(t0, 47.71842))
            harness.journal.append(pointAt(t0 + 10_000L, 47.71900))
            harness.journal.close()
            harness.clock.advanceBy(Duration.ofMinutes(2))

            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            harness.controller.discard()

            val staleId = UUID.randomUUID().toString()
            val ownedStale = HikeId("owned-orphan")
            val foreignDraft = HikeId("foreign-draft")
            harness.hikeRepository.createOrClaimRecordingDraft(ownedStale, t0, "Owned Orphan")
            harness.hikeRepository.createOrClaimRecordingDraft(foreignDraft, t0, "Foreign Draft")
            harness.hikeRepository.setLocalStateForTest(
                HikeLocalState(hikeId = foreignDraft, ownsRecordingDraft = false)
            )

            val t1 = harness.clock.now().toEpochMilli()
            harness.journal.start(sessionId = staleId, startedAtEpochMillis = t1, title = "Stale Hike")
            harness.journal.append(pointAt(t1, 47.71842))
            harness.journal.append(pointAt(t1 + 10_000L, 47.71900))
            harness.journal.close()
            harness.clock.advanceBy(Duration.ofMinutes(10))

            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.recoveryState)
                .isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
            assertThat(harness.hikeRepository.getHike(ownedStale)).isNull()
            assertThat(harness.hikeRepository.getHike(foreignDraft)).isNotNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun recoverFinishedJournalFinalizesIntoLibraryAutomatically() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            val finishedId = UUID.randomUUID().toString()
            val t0 = harness.clock.now().toEpochMilli()
            harness.journal.start(sessionId = finishedId, startedAtEpochMillis = t0, title = "Completed Before Crash")
            harness.journal.append(pointAt(t0, 47.71842))
            harness.journal.append(pointAt(t0 + 10_000L, 47.71900))
            harness.journal.finish(t0 + 20_000L)

            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(harness.hikeRepository.hikes.first().map { it.title }).containsExactly("Completed Before Crash")
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun recoverPausedJournalAndStopDirectlyFinalizesHike() = runTest {
        val journalDir = tempFolder.newFolder("recover-paused-stop")
        val t0 = clockNowMillis()
        val seedJournal = TrackJournal(journalDir, TestClock(), UnconfinedTestDispatcher(testScheduler))
        seedJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = "Morning Trail")
        seedJournal.append(pointAt(t0, 47.71842))
        seedJournal.append(pointAt(t0 + 10_000L, 47.71900))
        seedJournal.pause(t0 + 15_000L)
        seedJournal.close()

        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), journalDir = journalDir)
        try {
            harness.controller.recoverOpenSession(automaticallyResume = false)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

            val saved = harness.controller.stop(customName = "Recovered Ridge", offeredTitle = "Morning Trail")
            assertThat(saved.isSuccess).isTrue()
            assertThat(saved.getOrThrow().customName).isEqualTo("Recovered Ridge")
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun serialTaskQueueExecutesInFifoOrderEvenWithOutOfOrderDispatch() = runTest {
        val pendingRunnables = ArrayDeque<Runnable>()
        val reorderedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                pendingRunnables.addLast(block)
            }
        }
        val queueScope = CoroutineScope(SupervisorJob() + reorderedDispatcher)
        val queue = SerialTaskQueue(queueScope)
        val events = mutableListOf<String>()

        try {
            queue.enqueue { events.add("first-append") }
            queue.enqueue { events.add("second-pause") }

            val drainDeferred = async { queue.drain() }
            while (pendingRunnables.isNotEmpty()) {
                val secondOrNext = if (pendingRunnables.size >= 2) {
                    pendingRunnables.removeLast()
                } else {
                    pendingRunnables.removeFirst()
                }
                secondOrNext.run()
            }
            drainDeferred.await()

            assertThat(events).containsExactly("first-append", "second-pause").inOrder()
        } finally {
            queueScope.cancel()
        }
    }

    @Test
    fun stopContinuesToCompletionOnApplicationScopeWhenCallerCancelled() = runTest {
        val harness = createHarness(StandardTestDispatcher(testScheduler))
        val gate = CompletableDeferred<Unit>()
        harness.hikeRepository.finalizeGate = gate
        val callerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = harness.clock))
            testScheduler.runCurrent()

            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            val callerJob = callerScope.launch {
                harness.controller.stop(customName = "Back Navigation Hike", offeredTitle = "Hike")
            }
            testScheduler.runCurrent()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.SAVING)

            callerJob.cancel()
            callerScope.cancel()
            gate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.controller.completedSave.value?.hikeId).isEqualTo(HikeId(sessionId))
            assertThat(harness.hikeRepository.hikes.first().map { it.displayTitle })
                .containsExactly("Back Navigation Hike")
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun foregroundServiceStartRejectionStopsFeedsAndLeavesNoRecording() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.serviceBridge.nextEnsureStartedError =
                ForegroundServiceStartNotAllowedException("App is backgrounded")

            harness.controller.start()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
            assertThat(harness.controller.state.value.sessionId).isNull()
            assertThat(harness.locationFeed.activeProfile.value).isNull()
            // Never asked for, so whoever else has it keeps it.
            assertThat(harness.locationFeed.stopCount).isEqualTo(0)
            assertThat(harness.journal.loadSession()).isNull()

            harness.controller.dismissFailure()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)

            harness.controller.start()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(harness.locationFeed.activeProfile.value).isNotNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoPauseJournalFailureReportsStorageErrorWithoutUncaughtCrash() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var uncaughtError: Throwable? = null
        val handler = CoroutineExceptionHandler { _, throwable -> uncaughtError = throwable }
        val autoPauseDir = tempFolder.newFolder("autopause-fail")
        val harness = createHarness(
            dispatcher = dispatcher,
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0),
            journalDir = autoPauseDir,
            exceptionHandler = handler
        )
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71880, clock = harness.clock))
            val blockingTmp = File(autoPauseDir, "${TrackJournal.METADATA_FILE_NAME}.tmp")
            blockingTmp.mkdirs()

            harness.clock.advanceBy(Duration.ofSeconds(6))
            harness.locationFeed.emitFix(fixAt(0L, 47.71881, clock = harness.clock))
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()

            // The retries that follow find the metadata blocked too.
            testScheduler.advanceTimeBy(60_000L)
            assertThat(uncaughtError).isNull()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            blockingTmp.deleteRecursively()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoResumeJournalFailureReportsStorageErrorWithoutUncaughtCrash() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var uncaughtError: Throwable? = null
        val handler = CoroutineExceptionHandler { _, throwable -> uncaughtError = throwable }
        val autoResumeDir = tempFolder.newFolder("autoresume-fail")
        val harness = createHarness(
            dispatcher = dispatcher,
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 5.0),
            journalDir = autoResumeDir,
            exceptionHandler = handler
        )
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71880, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(6))
            harness.locationFeed.emitFix(fixAt(0L, 47.71881, clock = harness.clock))
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()

            val blockingTmp = File(autoResumeDir, "${TrackJournal.METADATA_FILE_NAME}.tmp")
            blockingTmp.mkdirs()
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71950, clock = harness.clock))
            assertThat(harness.controller.state.value.failure).isNull()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            // The retries that follow find the metadata blocked too.
            testScheduler.advanceTimeBy(60_000L)
            assertThat(uncaughtError).isNull()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isInstanceOf(RecordingFailure.Storage::class.java)
            blockingTmp.deleteRecursively()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoRecoveryStartsPausedSegmentExcludesGapDistanceAndRejectsStaleFixes() = runTest {
        val journalDir = tempFolder.newFolder("recover-segment-gap")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val t0 = clockNowMillis()
        val seedJournal = TrackJournal(journalDir, TestClock(), dispatcher)
        seedJournal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = "Split Trail")
        seedJournal.append(pointAt(t0, 47.71842))
        seedJournal.append(pointAt(t0 + 10_000L, 47.71900))
        seedJournal.close()

        val harness = createHarness(dispatcher, journalDir = journalDir)
        try {
            harness.clock.advanceBy(Duration.ofMinutes(2))
            harness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(harness.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            val preGapDistance = harness.controller.stats.value.distanceMeters

            // Cached fix older than recovery timestamp must be ignored by reopened fix window.
            harness.locationFeed.emitFix(fixAt(offsetSeconds = -30L, lat = 47.72000, clock = harness.clock))
            assertThat(harness.controller.stats.value.pointCount).isEqualTo(2)

            // Fix 220 m away starts Segment 2 with PAUSED boundary and excluded gap distance/time.
            harness.locationFeed.emitFix(fixAt(0L, 47.72100, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.72160, clock = harness.clock))

            assertThat(harness.controller.trace.value.points[2].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(harness.controller.stats.value.segments).hasSize(2)
            assertThat(harness.controller.stats.value.recordedDurationSeconds).isWithin(0.01).of(20.0)
            assertThat(harness.controller.stats.value.distanceMeters - preGapDistance).isLessThan(100.0)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun stoppedJournalPersistsOfferedTitleAndCustomNameAcrossFailedSaveAndRecovery() = runTest {
        val journalDir = tempFolder.newFolder("recover-custom-name")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val firstHarness = createHarness(dispatcher, journalDir = journalDir)
        try {
            firstHarness.controller.start()
            firstHarness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = firstHarness.clock))
            firstHarness.clock.advanceBy(Duration.ofSeconds(10))
            firstHarness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = firstHarness.clock))

            firstHarness.hikeRepository.nextFinalizeFailure = IOException("Room write failed")
            val stopResult = firstHarness.controller.stop(
                customName = "Ridge Attempt",
                offeredTitle = "Afternoon Hike"
            )
            assertThat(stopResult.isFailure).isTrue()
            assertThat(firstHarness.controller.state.value.canRetrySave).isTrue()
            assertThat(firstHarness.journal.loadSession()?.metadata?.customName).isEqualTo("Ridge Attempt")
        } finally {
            firstHarness.scope.cancel()
        }

        val recoveryHarness = createHarness(dispatcher, journalDir = journalDir)
        try {
            recoveryHarness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(recoveryHarness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            val saved = recoveryHarness.hikeRepository.hikes.first().single()
            assertThat(saved.title).isEqualTo("Afternoon Hike")
            assertThat(saved.customName).isEqualTo("Ridge Attempt")
            assertThat(saved.displayTitle).isEqualTo("Ridge Attempt")
        } finally {
            recoveryHarness.scope.cancel()
        }
    }

    @Test
    fun pausedRecordingWithSinglePointPerSegmentStopsEmptyAndRejectsSave() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.controller.pause()
            harness.clock.advanceBy(Duration.ofSeconds(30))
            harness.controller.resume()
            harness.locationFeed.emitFix(fixAt(0L, 47.72100, clock = harness.clock))

            assertThat(harness.controller.stats.value.pointCount).isEqualTo(2)
            assertThat(harness.controller.stats.value.distanceMeters).isEqualTo(0.0)
            assertThat(harness.controller.settledStopDecision()?.step).isEqualTo(RecordingStopStep.END_EMPTY)

            val stopResult = harness.controller.stop(customName = "No Leg", offeredTitle = "Hike")
            assertThat(stopResult.isFailure).isTrue()
            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.TooShort)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun sessionGuardedControlsRejectStaleSessionIdsUnderEngineMutex() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            val firstSessionId = checkNotNull(harness.controller.state.value.sessionId)
            harness.controller.discard()

            harness.controller.start()
            val secondSessionId = checkNotNull(harness.controller.state.value.sessionId)
            assertThat(secondSessionId).isNotEqualTo(firstSessionId)
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = harness.clock))
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            assertThat(harness.controller.settledStopDecision(expectedSessionId = firstSessionId)).isNull()
            assertThat(harness.controller.suggestedTitleForSession(firstSessionId)).isNull()
            harness.controller.pause(expectedSessionId = firstSessionId)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(
                harness.controller.stop(
                    customName = "Stale",
                    offeredTitle = "Stale",
                    expectedSessionId = firstSessionId
                ).isFailure
            ).isTrue()
            assertThat(harness.controller.discardSession(firstSessionId)).isFalse()
            assertThat(harness.controller.state.value.sessionId).isEqualTo(secondSessionId)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            harness.controller.pause(expectedSessionId = secondSessionId)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            harness.controller.resume(expectedSessionId = firstSessionId)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            harness.controller.resume(expectedSessionId = secondSessionId)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            val decision = harness.controller.settledStopDecision(expectedSessionId = secondSessionId)
            assertThat(decision?.sessionId).isEqualTo(secondSessionId)
            assertThat(decision?.step).isEqualTo(RecordingStopStep.ASK_NAME)
            assertThat(harness.controller.suggestedTitleForSession(secondSessionId)).isNotNull()
            assertThat(harness.controller.discardSession(secondSessionId)).isTrue()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun discardSessionIfEmptyRefusesDiscardWhenSecondFixMakesRouteSaveable() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            harness.locationFeed.emitFix(fixAt(0L, 47.71842, clock = harness.clock))
            assertThat(harness.controller.settledStopDecision(sessionId)?.step).isEqualTo(RecordingStopStep.END_EMPTY)

            // A second GPS fix arrives before the empty-discard call acquires the engine lock.
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(0L, 47.71900, clock = harness.clock))

            val result = harness.controller.discardSessionIfEmpty(sessionId)
            assertThat(result).isEqualTo(EmptySessionDiscardResult.NotEmpty(RecordingStopStep.ASK_NAME))
            assertThat(harness.controller.state.value.isActive).isTrue()
            assertThat(harness.controller.state.value.sessionId).isEqualTo(sessionId)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun clockNowMillis(): Long = TestClock().now().toEpochMilli()

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        launchConfig: LaunchConfig = LaunchConfig.Production,
        journalDir: File = tempFolder.newFolder(),
        exceptionHandler: CoroutineExceptionHandler? = null,
        trailGraphProvider: TrailGraphProvider = FakeTrailGraphProvider(isAvailable = false)
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val baseContext: CoroutineContext = exceptionHandler?.let { SupervisorJob() + dispatcher + it }
            ?: (SupervisorJob() + dispatcher)
        val scope = CoroutineScope(baseContext)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val barometerFeed = LocalFakeBarometerFeed()
        val powerMonitor = LocalFakeDevicePowerMonitor()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val hikeRepository = LocalFakeHikeRepository()
        val serviceBridge = LocalFakeServiceBridge()
        val reminderNotifier = LocalFakeHikeReminderNotifier()
        val reminderController =
            DefaultHikeReminderController(reminderNotifier, userSettingsRepository, hikeClock, scope)
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = barometerFeed,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = trailGraphProvider,
            powerMonitor = powerMonitor,
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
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
            clock, journal, locationFeed, barometerFeed, powerMonitor, userSettingsRepository,
            hikeRepository, serviceBridge, reminderNotifier, reminderController, scope, controller
        )
    }

    private fun fixAt(
        offsetSeconds: Long,
        lat: Double,
        lon: Double = 12.83177,
        clock: TestClock = TestClock()
    ): LocationFix = LocationFix(
        latitude = lat,
        longitude = lon,
        timestampEpochMillis = clock.now().toEpochMilli() + offsetSeconds * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private fun pointAt(epochMillis: Long, lat: Double): RecordingPoint = RecordingPoint(
        latitude = lat,
        longitude = 12.83177,
        timestampEpochMillis = epochMillis,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        flags = RecordingPointFlags.NONE
    )

    private data class Harness(
        val clock: TestClock,
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val barometerFeed: LocalFakeBarometerFeed,
        val powerMonitor: LocalFakeDevicePowerMonitor,
        val userSettingsRepository: LocalFakeUserSettingsRepository,
        val hikeRepository: LocalFakeHikeRepository,
        val serviceBridge: LocalFakeServiceBridge,
        val reminderNotifier: LocalFakeHikeReminderNotifier,
        val reminderController: DefaultHikeReminderController,
        val scope: CoroutineScope,
        val controller: DefaultRecordingController
    )
}
