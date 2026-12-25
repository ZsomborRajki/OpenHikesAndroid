package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingRecoverySummary
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class InterruptedHikeNoticeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val journalDir: File by lazy { tempFolder.newFolder("journal") }
    private val clock = TestClock()
    private val recording = LocalFakeRecordingController()
    private val walk = SyncWalkStub()
    private val library = WalksInProgressRepository()
    private val shade = FakeInterruptedHikeNotifier()
    private val reminders = LocalFakeHikeReminderNotifier()
    private val autoPauseAlarm = LocalFakeAutoPauseReminderAlarm()

    @Test
    fun everyWayARecordingEndsByItselfIsToldWithItsOwnReason() = runTest {
        startedNotice()
        val reasons = mapOf(
            RecordingFailure.LocationDenied to HikeInterruption.LOCATION_NOT_ALLOWED,
            RecordingFailure.PreciseLocationRequired to HikeInterruption.LOCATION_NOT_ALLOWED,
            RecordingFailure.LocationUnavailable to HikeInterruption.NO_LOCATION,
            RecordingFailure.Storage("No space left on device", isPhoneFull = true) to HikeInterruption.STORAGE_FULL,
            RecordingFailure.Storage("Journal is damaged") to HikeInterruption.NOT_WRITTEN,
            RecordingFailure.StorageUnavailable to HikeInterruption.NOT_WRITTEN,
            RecordingFailure.Save("Library refused it") to HikeInterruption.NOT_SAVED
        )
        for ((failure, reason) in reasons) {
            publish(RUNNING)
            assertWithMessage("$failure").that(shade.recording).isNull()
            publish(failed(failure))
            assertWithMessage("$failure").that(shade.recording).isEqualTo(reason)
        }
    }

    @Test
    fun aRecordingRefusedAsItTookOverFromATrailIsToldAndGoesOnceResumed() = runTest {
        startedNotice()

        publish(RUNNING.copy(phase = RecordingPhase.PAUSED, failure = RecordingFailure.TakeOverRefused))
        assertThat(shade.recording).isEqualTo(HikeInterruption.NOT_TAKEN_OVER)

        publish(RUNNING)
        assertThat(shade.recording).isNull()
    }

    @Test
    fun aScreenThatHasNotShownTheEndYetDoesNotCountAsSeen() = runTest {
        val notice = startedNotice()
        publish(RUNNING)
        val shown = recording.state.value
        publish(failed(STORAGE_FULL))

        notice.onRecordingScreenSeen(shown)

        assertThat(shade.recording).isEqualTo(HikeInterruption.STORAGE_FULL)
    }

    @Test
    fun anEndSeenOnTheRecordingScreenIsNotToldAfterARebootEither() = runTest {
        leaveARecordingUnderWay()
        val notice = startedNotice()
        publish(failed(STORAGE_FULL))
        notice.onRecordingScreenSeen(recording.state.value)
        runCurrent()

        recording.publish(RecordingSessionState())
        startedNotice().tellIfCutOff()

        assertThat(shade.recording).isNull()
    }

    @Test
    fun aStartRefusedAsTheAppLeftTheScreenIsToldThoughNoRecordingCameOfIt() = runTest {
        startedNotice()

        publish(RecordingSessionState(phase = RecordingPhase.FAILED, failure = RecordingFailure.StartRefused))
        assertThat(shade.recording).isEqualTo(HikeInterruption.NOT_STARTED)

        publish(RecordingSessionState(recoverySettled = true))
        assertThat(shade.recording).isNull()
    }

    @Test
    fun everyStartThatCameToNothingIsToldAsOneThatNeverBegan() = runTest {
        startedNotice()
        val failures = listOf(
            RecordingFailure.StartRefused,
            RecordingFailure.Save("database or disk is full"),
            STORAGE_FULL,
            RecordingFailure.Storage("Journal is damaged"),
            RecordingFailure.StorageUnavailable
        )
        for (failure in failures) {
            publish(notStarted(failure))
            assertWithMessage("$failure").that(shade.recording).isEqualTo(HikeInterruption.NOT_STARTED)

            publish(NOTHING_LEFT)
            assertWithMessage("$failure").that(shade.recording).isNull()
        }
    }

    /** The recording screen's sheet may be lowered to its header, with the words out of sight. */
    @Test
    fun aStartThatFailedBehindTheRecordingScreenIsToldUntilTheHikerDismissesIt() = runTest {
        val notice = startedNotice()
        notice.onAppForegrounded()
        publish(notStarted(RecordingFailure.StartRefused))
        notice.onRecordingScreenSeen(recording.state.value)

        notice.onAppBackgrounded()
        assertThat(shade.recording).isEqualTo(HikeInterruption.NOT_STARTED)

        notice.onRecordingScreenSeen(recording.state.value)
        assertThat(shade.recording).isEqualTo(HikeInterruption.NOT_STARTED)
        publish(NOTHING_LEFT)
        assertThat(shade.recording).isNull()
    }

    /** Denied where the hiker was asked, for a recording that never was: the screen has said it. */
    @Test
    fun aPermissionNotGivenAtTheStartIsNoInterruption() = runTest {
        startedNotice()

        publish(RecordingSessionState(phase = RecordingPhase.FAILED, failure = RecordingFailure.LocationDenied))

        assertThat(shade.told).isEmpty()
    }

    @Test
    fun whatTheHikersOwnTapRanIntoIsNoInterruption() = runTest {
        startedNotice()

        publish(failed(RecordingFailure.TooShort))
        publish(failed(RecordingFailure.Discard("Cannot delete")))
        publish(RUNNING.copy(phase = RecordingPhase.PAUSED, failure = RecordingFailure.ResumeRefused))

        assertThat(shade.told).isEmpty()
    }

    @Test
    fun nothingIsPostedWhileTheAppIsOnScreenAndAHikerWhoPutsItAwayASecondLaterIsTold() = runTest {
        val notice = startedNotice()
        publish(RUNNING)
        notice.onAppForegrounded()

        publish(failed(STORAGE_FULL))
        assertThat(shade.told).isEmpty()

        notice.onAppBackgrounded()
        assertThat(shade.recording).isEqualTo(HikeInterruption.STORAGE_FULL)
    }

    @Test
    fun aHikerWhoSawTheRecordingScreenIsNotToldAgainOfTheSameEnd() = runTest {
        val notice = startedNotice()
        notice.onAppForegrounded()
        publish(failed(STORAGE_FULL))

        notice.onRecordingScreenSeen(recording.state.value)
        notice.onAppBackgrounded()

        assertThat(shade.told).isEmpty()
    }

    @Test
    fun theNoticeStaysOnOtherScreensAndGoesOnceTheRecordingScreenWasSeen() = runTest {
        val notice = startedNotice()
        publish(failed(STORAGE_FULL))

        notice.onAppForegrounded()
        assertThat(shade.recording).isEqualTo(HikeInterruption.STORAGE_FULL)

        notice.onRecordingScreenSeen(recording.state.value)
        assertThat(shade.recording).isNull()
        notice.onAppBackgrounded()
        assertThat(shade.told).hasSize(1)
    }

    @Test
    fun aDismissedNoticeIsNotPostedAgainButTheNextEndIs() = runTest {
        val notice = startedNotice()
        publish(failed(STORAGE_FULL))
        shade.recording = null

        notice.onAppForegrounded()
        notice.onAppBackgrounded()
        assertThat(shade.recording).isNull()

        publish(RUNNING)
        publish(failed(STORAGE_FULL))
        assertThat(shade.recording).isEqualTo(HikeInterruption.STORAGE_FULL)
    }

    @Test
    fun theNoticeGoesWhenTheRecordingGoesOnOrIsSavedOrDiscarded() = runTest {
        startedNotice()
        val settled = listOf(RUNNING, RUNNING.copy(phase = RecordingPhase.SAVING), NOTHING_LEFT)
        for (state in settled) {
            publish(failed(STORAGE_FULL))
            assertThat(shade.recording).isNotNull()
            publish(state)
            assertWithMessage("$state").that(shade.recording).isNull()
        }
    }

    @Test
    fun aNewProcessLeavesTheNoticeUpUntilItKnowsWhatBecameOfTheRecording() = runTest {
        shade.recording = HikeInterruption.STORAGE_FULL
        startedNotice()
        assertThat(shade.recording).isNotNull()

        publish(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        publish(PAUSED_BY_RECOVERY)
        assertThat(shade.recording).isNotNull()

        publish(NOTHING_LEFT)
        assertThat(shade.recording).isNull()
    }

    @Test
    fun aRecordingCutOffByARestartIsToldFromItsJournalAndNothingOfItChanges() = runTest {
        leaveARecordingUnderWay()
        val files = journalFilesMap(journalDir)

        startedNotice().tellIfCutOff()

        assertThat(shade.recording).isEqualTo(HikeInterruption.APP_CLOSED)
        assertThat(shade.walk).isNull()
        assertThat(journalFilesMap(journalDir)).isEqualTo(files)
    }

    @Test
    fun aRestartWithNothingUnderWayTellsNothing() = runTest {
        startedNotice().tellIfCutOff()

        assertThat(shade.told).isEmpty()
    }

    @Test
    fun aCutOffRecordingIsNotToldWhileTheAppIsOnScreenOrOnceItIsKnown() = runTest {
        val notice = startedNotice()
        val cutOff = InterruptedHike(HikeInterruption.APP_CLOSED)

        notice.onAppForegrounded()
        notice.tellCutOff(cutOff)
        assertThat(shade.told).isEmpty()

        notice.onAppBackgrounded()
        publish(RUNNING)
        notice.tellCutOff(cutOff)
        assertThat(shade.told).isEmpty()

        // What stopped it since is the better reason.
        publish(failed(STORAGE_FULL))
        notice.tellCutOff(cutOff)
        assertThat(shade.recording).isEqualTo(HikeInterruption.STORAGE_FULL)
    }

    @Test
    fun aRecordingBroughtBackPausedOrKeptIsStillToldOf() = runTest {
        val notice = startedNotice()
        val kept = NOTHING_LEFT.copy(
            keptRecording = KeptRecording(sessionId = SESSION, waitsFor = KeptRecordingWait.SAVE_RETRY)
        )
        for (waiting in listOf(PAUSED_BY_RECOVERY, kept)) {
            shade.recording = null
            publish(waiting)
            notice.tellCutOff(InterruptedHike(HikeInterruption.APP_CLOSED))
            assertWithMessage("$waiting").that(shade.recording).isEqualTo(HikeInterruption.APP_CLOSED)
        }
    }

    @Test
    fun aCutOffWalkIsToldUnlessItGoesOnAndOpeningTheAppTakesItBack() = runTest {
        val notice = startedNotice()
        val cutOff = InterruptedHike(HikeInterruption.APP_CLOSED, walkedHikeId = TRAIL)

        walk.sessionState.value = TrailWalkSessionState(walkedHikeId = TRAIL, phase = TrailWalkPhase.FOLLOWING)
        notice.tellCutOff(cutOff)
        assertThat(shade.told).isEmpty()

        walk.sessionState.value = TrailWalkSessionState()
        notice.tellCutOff(cutOff)
        assertThat(shade.walk).isEqualTo(cutOff)
        assertThat(shade.recording).isNull()

        notice.onAppForegrounded()
        assertThat(shade.walk).isNull()
    }

    /** The alarm of the Auto-Pause outlived the process, and so did a reminder that was up already. */
    @Test
    fun aRecordingToldOfIsNoLongerAutoPaused() = runTest {
        leaveARecordingUnderWay()
        val notice = startedNotice()
        autoPauseAlarm.schedule(atElapsedMillis = 1_800_000L)

        // Not told of, so the alarm is still to say it.
        notice.onAppForegrounded()
        notice.tellIfCutOff()
        notice.onAppBackgrounded()
        notice.tellCutOff(InterruptedHike(HikeInterruption.APP_CLOSED, walkedHikeId = TRAIL))
        runCurrent()
        assertThat(shade.recording).isNull()
        assertThat(autoPauseAlarm.waitsForElapsedMillis).isNotNull()
        assertThat(reminders.withdrawn).isEmpty()

        notice.tellIfCutOff()
        runCurrent()
        assertThat(shade.recording).isEqualTo(HikeInterruption.APP_CLOSED)
        assertThat(autoPauseAlarm.waitsForElapsedMillis).isNull()
        assertThat(reminders.withdrawn).containsExactly(HikeReminderKind.LONG_AUTO_PAUSE)
    }

    private fun TestScope.publish(state: RecordingSessionState) {
        recording.publish(state)
        runCurrent()
    }

    private fun TestScope.startedNotice(): InterruptedHikeNotice {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val hikeClock = HikeClock(clock)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher)
        val appScope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        return InterruptedHikeNotice(
            recordingController = recording,
            trailWalkController = walk,
            cutOffHikes = CutOffHikeCheck(journal, library, LocalFakeLocationFeed(), hikeClock),
            notifier = shade,
            hikeReminderController = DefaultHikeReminderController(
                notifier = reminders,
                userSettingsRepository = LocalFakeUserSettingsRepository(),
                clock = hikeClock,
                applicationScope = appScope,
                autoPauseAlarm = autoPauseAlarm
            ),
            applicationScope = appScope
        ).also {
            it.start()
            runCurrent()
        }
    }

    private suspend fun TestScope.leaveARecordingUnderWay() {
        val journal = TrackJournal(journalDir, HikeClock(clock), StandardTestDispatcher(testScheduler))
        journal.start(SESSION, clock.now().toEpochMilli(), "Morning Hike")
        journal.close()
    }

    private companion object {
        const val SESSION = "session-1"
        val TRAIL = HikeId("trail-1")
        val STORAGE_FULL = RecordingFailure.Storage("No space left on device", isPhoneFull = true)
        val RUNNING = RecordingSessionState(
            phase = RecordingPhase.RECORDING,
            sessionId = SESSION,
            recoverySettled = true
        )
        val PAUSED_BY_RECOVERY = RUNNING.copy(
            phase = RecordingPhase.PAUSED,
            recoveryState = RecordingRecoveryState.NeedsDecision(
                RecordingRecoverySummary(
                    startedAtEpochMillis = 0L,
                    lastUpdatedAtEpochMillis = 0L,
                    distanceMeters = 0.0,
                    pointCount = 0
                )
            )
        )
        val NOTHING_LEFT = RecordingSessionState(recoverySettled = true)

        fun notStarted(failure: RecordingFailure) = NOTHING_LEFT.copy(phase = RecordingPhase.FAILED, failure = failure)

        fun failed(failure: RecordingFailure) = RUNNING.copy(phase = RecordingPhase.FAILED, failure = failure)
    }
}
