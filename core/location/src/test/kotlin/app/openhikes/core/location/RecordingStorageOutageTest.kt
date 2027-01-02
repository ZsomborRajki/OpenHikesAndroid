package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.FailedRecordingStop
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.TrackJournalSession
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A recording while the journal cannot be written for some seconds: it goes on, takes pauses and
 * ends as any other does, and once a retry succeeds the journal holds what the hiker saw recorded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStorageOutageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()
    private val handles = FaultyHandleFactory()
    private lateinit var journalIo: HoldingDispatcher

    @Test
    fun anOutageOfTwentySecondsDoesNotSpendTheRetriesOnThePointsWalkedMeanwhile() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.failAllSynchronizes = true
        repeat(5) { step -> walkTo(launch, 47.71842 + (step + 1) * STEP, afterSeconds = 4) }

        assertGoesOn(launch, RecordingPhase.RECORDING)
        assertThat(readJournal().points).hasSize(1)
        handles.failAllSynchronizes = false
        pass(seconds = 20)

        assertGoesOn(launch, RecordingPhase.RECORDING)
        assertJournalHoldsWhatIsShown(launch, pointCount = 6)
    }

    @Test
    fun aPhoneFullForAMomentThatTakesTheTrackButNotTheMetadataEndsNothing() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        val blocked = File(journalDir, "${TrackJournal.METADATA_FILE_NAME}.tmp").apply { mkdirs() }
        repeat(4) { step -> walkTo(launch, 47.71842 + (step + 1) * STEP, afterSeconds = 4) }
        assertGoesOn(launch, RecordingPhase.RECORDING)

        blocked.deleteRecursively()
        pass(seconds = 20)
        assertGoesOn(launch, RecordingPhase.RECORDING)
        assertJournalHoldsWhatIsShown(launch, pointCount = 5)
    }

    @Test
    fun anOutageThatOutlastsTheRetriesEndsTheRecordingAndKeepsEveryPointForAResume() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.failAllSynchronizes = true
        // The write due five seconds from now fails, and its retries take 5, 10 and 20 seconds more.
        repeat(9) { step -> walkTo(launch, 47.71842 + (step + 1) * STEP, afterSeconds = 4) }
        pass(seconds = 3)
        assertGoesOn(launch, RecordingPhase.RECORDING)
        pass(seconds = 1)

        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        val failure = launch.controller.state.value.failure as RecordingFailure.Storage
        assertThat(failure.failedStop).isNull()
        assertThat(launch.serviceBridge.isRunning).isFalse()
        assertThat(readJournal().points).hasSize(1)

        handles.failAllSynchronizes = false
        launch.controller.dismissFailure()
        launch.controller.resume()
        runCurrent()
        assertGoesOn(launch, RecordingPhase.RECORDING)
        assertJournalHoldsWhatIsShown(launch, pointCount = 10)
    }

    @Test
    fun aPauseAndAResumeDuringAnOutageAreWrittenWithThePointsAroundThem() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.failAllSynchronizes = true
        walkTo(launch, 47.71855, afterSeconds = 6)
        launch.controller.pause()
        runCurrent()
        assertGoesOn(launch, RecordingPhase.PAUSED)
        val pausedAt = clock.now().toEpochMilli()

        pass(seconds = 3)
        launch.controller.resume()
        runCurrent()
        assertGoesOn(launch, RecordingPhase.RECORDING)
        val resumedAt = clock.now().toEpochMilli()
        walkTo(launch, 47.71860, afterSeconds = 2)
        assertThat(readJournal().points).hasSize(1)
        assertThat(readJournal().metadata.pausedIntervals).isEmpty()

        handles.failAllSynchronizes = false
        pass(seconds = 30)

        assertGoesOn(launch, RecordingPhase.RECORDING)
        val onDisk = assertJournalHoldsWhatIsShown(launch, pointCount = 3)
        val pause = onDisk.metadata.pausedIntervals.single()
        assertThat(pause.startedAtEpochMillis).isEqualTo(pausedAt)
        assertThat(pause.endedAtEpochMillis).isEqualTo(resumedAt)
        assertThat(pause.isByHiker).isTrue()
        assertThat(onDisk.points.map { it.hasFlag(RecordingPointFlags.RESUMED) })
            .containsExactly(false, false, true).inOrder()
    }

    @Test
    fun aHikersPauseDuringAnOutageIsOnDiskOnceARetrySucceeds() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.failAllSynchronizes = true
        walkTo(launch, 47.71855, afterSeconds = 6)
        launch.controller.pause()
        runCurrent()
        handles.failAllSynchronizes = false
        pass(seconds = 30)

        assertGoesOn(launch, RecordingPhase.PAUSED)
        val onDisk = assertJournalHoldsWhatIsShown(launch, pointCount = 2)
        assertThat(onDisk.metadata.isPausedByHiker).isTrue()
    }

    @Test
    fun anAutoPauseDuringAnOutageTakesBackTheStandingPointsOnceAndGoesOnWithTheHiker() =
        runRecording(autoPauseSeconds = 30.0) { launch ->
            walkTo(launch, 47.71842, afterSeconds = 6)
            walkTo(launch, 47.71882, afterSeconds = 12)
            val stoppedAt = clock.now().toEpochMilli()
            // Standing still: one such point is written, the next waits for a write that cannot be made.
            walkTo(launch, 47.71882, afterSeconds = 12)
            assertThat(readJournal().points).hasSize(3)
            handles.failAllSynchronizes = true
            walkTo(launch, 47.71882, afterSeconds = 12)
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(4)
            walkTo(launch, 47.71882, afterSeconds = 12)

            assertGoesOn(launch, RecordingPhase.PAUSED)
            assertThat(launch.controller.state.value.isAutoPaused).isTrue()
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(2)

            walkTo(launch, 47.71922, afterSeconds = 12)
            walkTo(launch, 47.71950, afterSeconds = 8)
            assertGoesOn(launch, RecordingPhase.RECORDING)
            assertThat(readJournal().metadata.pausedIntervals).isEmpty()

            handles.failAllSynchronizes = false
            pass(seconds = 30)

            assertGoesOn(launch, RecordingPhase.RECORDING)
            val shown = launch.controller.trace.value.points.mapNotNull { it.timestampEpochMillis }
            val onDisk = assertJournalHoldsWhatIsShown(launch, pointCount = shown.size)
            assertThat(shown.count { it <= stoppedAt }).isEqualTo(2)
            assertThat(onDisk.metadata.pausedIntervals.single().startedAtEpochMillis).isEqualTo(stoppedAt)
            assertThat(onDisk.metadata.pausedIntervals.single().isOpen).isFalse()
            assertThat(onDisk.points.map { it.hasFlag(RecordingPointFlags.RESUMED) }.indexOf(true)).isEqualTo(2)
            assertThat(onDisk.points.count { it.hasFlag(RecordingPointFlags.RESUMED) }).isEqualTo(1)
        }

    @Test
    fun anAutoPauseWhileTheTrackCannotBeReadEndsNothingAndTakesTheStandingPointsBackLater() =
        runRecording(autoPauseSeconds = 30.0) { launch ->
            walkTo(launch, 47.71842, afterSeconds = 6)
            walkTo(launch, 47.71882, afterSeconds = 12)
            val outage = JournalOutage(journalDir)
            repeat(2) { walkTo(launch, 47.71882, afterSeconds = 12) }
            outage.blockTrack()
            walkTo(launch, 47.71882, afterSeconds = 12)
            assertGoesOn(launch, RecordingPhase.PAUSED)
            assertThat(launch.controller.state.value.isAutoPaused).isTrue()

            outage.end()
            walkTo(launch, 47.71922, afterSeconds = 12)
            walkTo(launch, 47.71950, afterSeconds = 8)
            pass(seconds = 10)

            assertGoesOn(launch, RecordingPhase.RECORDING)
            val onDisk = assertJournalHoldsWhatIsShown(launch, launch.controller.stats.value.pointCount)
            assertThat(onDisk.points.map { it.hasFlag(RecordingPointFlags.RESUMED) }.indexOf(true)).isEqualTo(2)
        }

    /** The points of the stand leave the map when they leave the journal, though nobody walks on. */
    @Test
    fun standingPointsTakenBackByARetryLeaveTheMapThen() = runRecording(autoPauseSeconds = 30.0) { launch ->
        val outage = standUntilAutoPausedWithTheTrackUnreadable(launch)
        assertThat(launch.controller.stats.value.pointCount).isEqualTo(4)

        outage.end()
        pass(seconds = 10)

        assertGoesOn(launch, RecordingPhase.PAUSED)
        assertJournalHoldsWhatIsShown(launch, pointCount = 2)
    }

    @Test
    fun standingPointsLeaveTheMapToo_whenTheHikerResumedBeforeTheRetry() =
        runRecording(autoPauseSeconds = 30.0) { launch ->
            val outage = standUntilAutoPausedWithTheTrackUnreadable(launch)
            pass(seconds = 1)
            launch.controller.resume()
            runCurrent()
            walkTo(launch, 47.71890, afterSeconds = 2)
            assertGoesOn(launch, RecordingPhase.RECORDING)
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(5)

            outage.end()
            pass(seconds = 10)
            assertJournalHoldsWhatIsShown(launch, pointCount = 3)

            // The next point follows the last one kept, not the one before the pause.
            walkTo(launch, 47.71900, afterSeconds = 6)
            pass(seconds = 6)
            assertGoesOn(launch, RecordingPhase.RECORDING)
            val onDisk = assertJournalHoldsWhatIsShown(launch, pointCount = 4)
            assertThat(onDisk.points.map { it.hasFlag(RecordingPointFlags.RESUMED) })
                .containsExactly(false, false, true, false).inOrder()
        }

    /** The cut is on disk; only the look at what it left failed, and nothing else asks for one. */
    @Test
    fun standingPointsLeaveTheMapWithTheNextFix_whenTheTrackCouldNotBeReadRightAfterTheCut() =
        runRecording(autoPauseSeconds = 30.0) { launch ->
            val outage = JournalOutage(journalDir)
            walkTo(launch, 47.71842, afterSeconds = 6)
            walkTo(launch, 47.71882, afterSeconds = 12)
            repeat(2) { walkTo(launch, 47.71882, afterSeconds = 12) }
            handles.onNextTruncate = outage::blockTrack
            walkTo(launch, 47.71882, afterSeconds = 12)
            assertGoesOn(launch, RecordingPhase.PAUSED)
            assertThat(launch.controller.stats.value.pointCount).isEqualTo(4)

            outage.end()
            walkTo(launch, 47.71882, afterSeconds = 6)

            assertGoesOn(launch, RecordingPhase.PAUSED)
            assertJournalHoldsWhatIsShown(launch, pointCount = 2)
        }

    /** The pause ends the recording and its service, which this Resume then must not count on. */
    @Test
    fun aResumeWhileThePauseFailsLeavesTheRecordingEndedAndTheNextOneGoesOn() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        val outage = JournalOutage(journalDir)
        outage.blockMetadata()
        outage.blockTrack()
        // Only the pause's write fails: what Resume writes after it would succeed.
        backgroundScope.launch {
            launch.controller.state.first { it.phase == RecordingPhase.FAILED }
            outage.end()
        }
        journalIo.isHolding = true
        launch.controller.pause()
        val answer = backgroundScope.async { launch.controller.resume() }
        runCurrent()
        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        journalIo.release()
        runCurrent()

        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
        assertThat(answer.await()).isInstanceOf(RecordingFailure.Storage::class.java)
        assertThat(launch.locationFeed.activeProfile.value).isNull()
        assertThat(launch.serviceBridge.isRunning).isFalse()

        launch.controller.dismissFailure()
        launch.controller.resume()
        runCurrent()
        assertGoesOn(launch, RecordingPhase.RECORDING)
        assertThat(launch.controller.state.value.isRunning).isTrue()
    }

    @Test
    fun aStopWhoseFirstReadFailsStillSavesTheHike() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        walkTo(launch, 47.71855, afterSeconds = 6)
        walkTo(launch, 47.71860, afterSeconds = 6)
        val outage = JournalOutage(journalDir)
        handles.onNextClose = {
            outage.blockTrack()
            journalIo.isHolding = true
        }
        val save = async { launch.controller.stop(customName = null, offeredTitle = null) }
        runCurrent()
        journalIo.runNext()
        runCurrent()
        outage.end()
        journalIo.release()

        assertThat(save.await().getOrThrow().route).hasSize(3)
        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun aStaleResumeDoesNotMakePauseWaitForAWritingPoint() = runRecording { launch ->
        journalIo.isHolding = true
        walkTo(launch, 47.71842, afterSeconds = 6)
        val resume = async { launch.controller.resume() }
        val pause = async { launch.controller.pause() }
        runCurrent()
        assertThat(resume.isCompleted).isTrue()
        assertThat(pause.isCompleted).isTrue()
        assertGoesOn(launch, RecordingPhase.PAUSED)
        journalIo.release()
    }

    @Test
    fun aNewSessionDoesNotWaitForTheLastOnesUnreadCut() = runRecording(autoPauseSeconds = 30.0) { launch ->
        val outage = JournalOutage(journalDir)
        walkTo(launch, 47.71842, afterSeconds = 6)
        walkTo(launch, 47.71882, afterSeconds = 12)
        repeat(2) { walkTo(launch, 47.71882, afterSeconds = 12) }
        handles.onNextTruncate = outage::blockTrack
        walkTo(launch, 47.71882, afterSeconds = 12)
        assertThat(launch.journal.cutsMade.value).isGreaterThan(0)
        assertThat(launch.controller.stats.value.pointCount).isEqualTo(4)
        outage.end()
        launch.controller.discard()
        launch.controller.start()
        runCurrent()

        journalIo.isHolding = true
        walkTo(launch, 47.71900, afterSeconds = 6)
        assertThat(launch.controller.stats.value.pointCount).isEqualTo(1)
        journalIo.release()
    }

    @Test
    fun aStopWhileARetryWaitsSavesEveryPoint() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.remainingSyncFailures = 2
        walkTo(launch, 47.71855, afterSeconds = 6)
        walkTo(launch, 47.71860, afterSeconds = 2)
        assertThat(readJournal().points).hasSize(1)

        val saved = launch.controller.stop(customName = null, offeredTitle = null).getOrThrow()

        assertThat(saved.route).hasSize(3)
        assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        pass(seconds = 60)
        assertThat(launch.journal.hasSession()).isFalse()
    }

    @Test
    fun aStopDuringAnOutageSaysSoAndTheNextStopSavesEveryPoint() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        handles.failAllSynchronizes = true
        walkTo(launch, 47.71855, afterSeconds = 6)
        walkTo(launch, 47.71860, afterSeconds = 2)

        assertThat(launch.controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike").isFailure).isTrue()
        val failure = launch.controller.state.value.failure as RecordingFailure.Storage
        assertThat(failure.failedStop)
            .isEqualTo(FailedRecordingStop("Ridge Loop", "Morning Hike", clock.now().toEpochMilli()))

        handles.failAllSynchronizes = false
        launch.controller.dismissFailure()
        val saved = launch.controller.stop(customName = null, offeredTitle = null).getOrThrow()
        assertThat(saved.route).hasSize(3)
    }

    @Test
    fun aFailedStopDoneAgainEndsTheHikeWhenItWasStoppedHoweverOftenItFailed() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        walkTo(launch, 47.71855, afterSeconds = 6)
        handles.failAllSynchronizes = true
        walkTo(launch, 47.71860, afterSeconds = 2)
        val sessionId = checkNotNull(launch.controller.state.value.sessionId)
        val stoppedAt = clock.now().toEpochMilli()
        assertThat(launch.controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike").isFailure).isTrue()
        val failure = launch.controller.state.value.failure

        pass(seconds = 600)
        assertThat(launch.controller.stopAgain(sessionId).isFailure).isTrue()
        assertThat(launch.controller.state.value.failure).isEqualTo(failure)
        assertThat(launch.serviceBridge.isRunning).isFalse()

        handles.failAllSynchronizes = false
        pass(seconds = 600)
        assertThat(launch.controller.stopAgain("another").isFailure).isTrue()
        val saved = launch.controller.stopAgain(sessionId).getOrThrow()

        assertThat(saved.route).hasSize(3)
        assertThat(saved.customName).isEqualTo("Ridge Loop")
        assertThat(launch.hikeRepository.lastFinalizedEndedAtEpochMillis).isEqualTo(stoppedAt)
        assertThat(launch.controller.stopAgain(sessionId).isFailure).isTrue()
    }

    @Test
    fun aProcessThatEndsBeforeTheRetryLosesOnlyWhatWaitedForIt() = runRecording { launch ->
        walkTo(launch, 47.71842, afterSeconds = 6)
        walkTo(launch, 47.71855, afterSeconds = 6)
        handles.failAllSynchronizes = true
        walkTo(launch, 47.71860, afterSeconds = 6)
        assertGoesOn(launch, RecordingPhase.RECORDING)
        launch.end()
        handles.failAllSynchronizes = false
        pass(seconds = 60)

        val relaunched = launchEngine()
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(relaunched.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(relaunched.controller.stats.value.pointCount).isEqualTo(2)
            walkTo(relaunched, 47.71870, afterSeconds = 6)
            assertJournalHoldsWhatIsShown(relaunched, pointCount = 3)
        } finally {
            relaunched.end()
        }
    }

    /** Two points walked and two standing, which the Auto-Pause cannot take back yet. */
    private suspend fun TestScope.standUntilAutoPausedWithTheTrackUnreadable(
        launch: RecordingEngineLaunch
    ): JournalOutage {
        walkTo(launch, 47.71842, afterSeconds = 6)
        walkTo(launch, 47.71882, afterSeconds = 12)
        repeat(2) { walkTo(launch, 47.71882, afterSeconds = 12) }
        val outage = JournalOutage(journalDir).apply { blockTrack() }
        walkTo(launch, 47.71882, afterSeconds = 12)
        assertGoesOn(launch, RecordingPhase.PAUSED)
        return outage
    }

    private fun runRecording(
        autoPauseSeconds: Double? = null,
        body: suspend TestScope.(RecordingEngineLaunch) -> Unit
    ) = runTest {
        val launch = launchEngine(autoPauseSeconds)
        try {
            launch.controller.start()
            runCurrent()
            body(launch)
        } finally {
            launch.end()
        }
    }

    private fun TestScope.launchEngine(autoPauseSeconds: Double? = null): RecordingEngineLaunch = launchRecordingEngine(
        StandardTestDispatcher(testScheduler),
        journalDir,
        LibraryStorage.Durable,
        clock,
        journalHandles = handles,
        launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = autoPauseSeconds),
        journalDispatcher = HoldingDispatcher(StandardTestDispatcher(testScheduler)).also { journalIo = it }
    )

    /** Time goes by a second at a time, so that whatever is due then finds the clock at its own second. */
    private fun TestScope.pass(seconds: Int) = repeat(seconds) {
        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        runCurrent()
    }

    private suspend fun TestScope.walkTo(launch: RecordingEngineLaunch, latitude: Double, afterSeconds: Int) {
        pass(afterSeconds)
        launch.emitFix(latitude)
        runCurrent()
    }

    private fun assertGoesOn(launch: RecordingEngineLaunch, phase: RecordingPhase) {
        assertThat(launch.controller.state.value.failure).isNull()
        assertThat(launch.controller.state.value.phase).isEqualTo(phase)
        assertThat(launch.serviceBridge.isRunning).isTrue()
    }

    /** The files as the next process would find them: [RecordingEngineLaunch.journal] would write first. */
    private suspend fun TestScope.readJournal(): TrackJournalSession = checkNotNull(
        TrackJournal(journalDir, clock, StandardTestDispatcher(testScheduler)).loadSession()
    )

    /** Each point shown is on disk once and in order, and they come to the distance and climb shown. */
    private suspend fun TestScope.assertJournalHoldsWhatIsShown(
        launch: RecordingEngineLaunch,
        pointCount: Int
    ): TrackJournalSession {
        val onDisk = readJournal()
        val stats = launch.controller.stats.value
        assertThat(stats.pointCount).isEqualTo(pointCount)
        assertThat(onDisk.points.map { it.timestampEpochMillis })
            .containsExactlyElementsIn(launch.controller.trace.value.points.map { it.timestampEpochMillis })
            .inOrder()
        assertThat(onDisk.points.map { it.timestampEpochMillis }).isInStrictOrder()
        val recounted = RecordingDistanceAccumulator().apply { onDisk.points.forEach(::append) }
        assertThat(stats.distanceMeters).isWithin(0.01).of(recounted.distanceMeters)
        assertThat(stats.elevationGainMeters).isEqualTo(recounted.elevationGainMeters)
        return onDisk
    }

    private companion object {
        /** Between five and six meters: each fix is one the recording keeps. */
        const val STEP = 0.00005
    }
}
