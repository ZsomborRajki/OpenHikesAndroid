package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.RecordingTap.PAUSED
import app.openhikes.wear.record.RecordingTap.RESUMED
import app.openhikes.wear.record.RecordingTap.STARTED
import app.openhikes.wear.record.RecordingTap.STOPPED
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What the wrist is told of the watch's own recording: each change once, when it has happened, and
 * nothing that did not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderTapTest {
    private val clock = TestClock(START_MILLIS)
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = EndingLocationSource()
    private val service = FakeRecordingServiceStarter()

    /** Every tap, with the state on screen and the journal's last entry as it came. */
    private val taps = mutableListOf<RecordingTap>()
    private val shownAtTap = mutableListOf<WatchRecordingState>()
    private val writtenAtTap = mutableListOf<WatchJournalEntry?>()

    /** The watch's location, whose fixes end for good while [hasEnded], as when Location goes off. */
    private class EndingLocationSource(val fake: FakeWatchLocationSource = FakeWatchLocationSource()) :
        WatchLocationSource by fake {
        val hasEnded = MutableStateFlow(false)

        override fun fixes(): Flow<LocationFix> = merge(fake.fixes(), hasEnded.filter { it }.map { null })
            .takeWhile { it != null }
            .filterNotNull()
    }

    /** One run of the watch app, over the same journal and walks as the one before. */
    private inner class Process(test: TestScope) {
        private val scope = CoroutineScope(
            test.backgroundScope.coroutineContext +
                SupervisorJob(test.backgroundScope.coroutineContext.job) +
                UnconfinedTestDispatcher(test.testScheduler)
        )
        private val link = FakeWearableMessageLink()
        private val hikeClock = HikeClock(clock)
        val recorder: WatchRecorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = service,
            tapper = ::felt,
            phone = PhoneRecordingRepository(link, clock, scope),
            follow = TrailFollowController(
                trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, scope),
                location = location,
                tapper = {},
                service = object : FollowServiceStarter {
                    override fun start(sessionId: Long) = true

                    override fun stop() = Unit
                },
                junctionWarnings = { flowOf(true) },
                clock = hikeClock,
                scope = scope
            ),
            sender = WatchWalkSender(
                link,
                outbox,
                FakeWatchWalkRetryScheduler(),
                { false },
                1L,
                UnconfinedTestDispatcher(test.testScheduler),
                scope
            ),
            units = { DistanceUnit.METRIC },
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = UnconfinedTestDispatcher(test.testScheduler),
            scope = scope
        )

        val active: WatchRecordingState.Active
            get() = recorder.state.value as WatchRecordingState.Active

        private fun felt(tap: RecordingTap) {
            taps += tap
            shownAtTap += recorder.state.value
            writtenAtTap += journal.entries.lastOrNull()
        }

        fun die() = scope.cancel()
    }

    /** The next run, whose service answers each start as it is asked for unless a test says otherwise. */
    private fun TestScope.launched(): Process = Process(this).also {
        service.answer = { it.recorder.onServiceRunning() }
        it.recorder.load()
        runCurrent()
    }

    private fun TestScope.started(): Process = launched().also {
        it.recorder.start()
        runCurrent()
    }

    /** Moves the clock [seconds] on and reports a fix [metersNorth] of the start. */
    private fun TestScope.fix(seconds: Long, metersNorth: Double) {
        clock.advanceBy(Duration.ofSeconds(seconds))
        location.fake.fixes.tryEmit(fixAt(clock.nowEpochMillis(), metersNorth))
        runCurrent()
    }

    private fun TestScope.walkAndRest() {
        fix(5, 0.0)
        fix(30, 60.0)
        repeat(REST_FIXES) { fix(5, 60.0) }
    }

    private fun TestScope.walkOn() = repeat(6) { count -> fix(5, 75.0 + count * 10.0) }

    private fun shownPaused(): List<Boolean?> = shownAtTap.map { (it as? WatchRecordingState.Active)?.isPaused }

    @Test
    fun startPauseResumeAndStopEachTapOnceWhenTheyHaveHappened() = runTest {
        val process = started()
        fix(5, 0.0)
        fix(5, 10.0)
        process.recorder.pause()
        runCurrent()
        process.recorder.resume()
        runCurrent()
        process.recorder.stop()
        runCurrent()

        assertThat(taps).containsExactly(STARTED, PAUSED, RESUMED, STOPPED).inOrder()
        assertThat(shownPaused()).containsExactly(false, true, false, null).inOrder()
        assertThat(shownAtTap.last()).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(writtenAtTap.map { it?.javaClass }).containsExactly(
            WatchJournalEntry.Began::class.java,
            // A pause does not wait for the disk.
            WatchJournalEntry.Point::class.java,
            WatchJournalEntry.Resumed::class.java,
            null
        ).inOrder()
    }

    @Test
    fun aPressThatChangesNothingTapsNothing() = runTest {
        val process = started()
        process.recorder.start()
        process.recorder.resume()
        runCurrent()
        assertThat(taps).containsExactly(STARTED)

        process.recorder.pause()
        process.recorder.pause()
        runCurrent()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
    }

    @Test
    fun aRefusedStartOrResumeTapsNothing() = runTest {
        location.fake.isOn.value = false
        val process = started()
        assertThat(process.recorder.state.value)
            .isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.LOCATION_OFF))
        location.fake.isOn.value = true
        service.refuses = true
        process.recorder.start()
        runCurrent()
        service.refuses = false
        journal.failWrites = true
        process.recorder.start()
        runCurrent()
        assertThat(process.recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.STORAGE))
        assertThat(taps).isEmpty()

        journal.failWrites = false
        process.recorder.start()
        process.recorder.pause()
        runCurrent()
        taps.clear()
        service.refuses = true
        process.recorder.resume()
        runCurrent()
        service.refuses = false
        journal.failWrites = true
        process.recorder.resume()
        runCurrent()

        assertThat(process.active.isPaused).isTrue()
        assertThat(taps).isEmpty()
    }

    @Test
    fun aStartWhoseServiceIsLostBeforeItIsShownRecordingTapsNothing() = runTest {
        val process = launched()
        // Android refuses the foreground while the hike's first line is being written.
        service.answer = {}
        journal.beforeBegin = { process.recorder.onServiceRefused() }

        process.recorder.start()
        runCurrent()

        assertThat(process.active.serviceRefused).isTrue()
        assertThat(taps).isEmpty()
    }

    @Test
    fun aHikeThatRecordsTapsOnlyOnceItsServiceRuns() = runTest {
        val process = launched()
        service.answer = {}
        process.recorder.start()
        runCurrent()
        // Written and shown, but Android may still refuse it.
        assertThat(process.active.isPaused).isFalse()
        assertThat(taps).isEmpty()
        process.recorder.onServiceRunning()
        runCurrent()
        assertThat(taps).containsExactly(STARTED)

        process.recorder.pause()
        process.recorder.resume()
        runCurrent()
        assertThat(process.active.isPaused).isFalse()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
        process.recorder.onServiceRunning()
        process.recorder.onServiceRunning()
        runCurrent()
        assertThat(taps).containsExactly(STARTED, PAUSED, RESUMED).inOrder()
    }

    @Test
    fun aHikeWhoseServiceIsRefusedAfterItWasWrittenTapsNothing() = runTest {
        val process = launched()
        service.answer = {}
        process.recorder.start()
        runCurrent()
        process.recorder.onServiceRefused()
        runCurrent()
        assertThat(process.active.serviceRefused).isTrue()
        assertThat(taps).isEmpty()

        process.recorder.resume()
        runCurrent()
        assertThat(process.active.isPaused).isFalse()
        process.recorder.onServiceRefused()
        runCurrent()

        assertThat(process.active.serviceRefused).isTrue()
        assertThat(taps).isEmpty()
    }

    @Test
    fun aHikePausedOrStoppedBeforeItsServiceAnsweredIsNotSaidToRecordAfterwards() = runTest {
        val process = launched()
        service.answer = {}
        process.recorder.start()
        process.recorder.pause()
        process.recorder.onServiceRunning()
        runCurrent()
        assertThat(taps).containsExactly(PAUSED)

        process.recorder.resume()
        process.recorder.stop()
        process.recorder.onServiceRunning()
        runCurrent()
        assertThat(taps).containsExactly(PAUSED, STOPPED).inOrder()
    }

    @Test
    fun aPauseTheFullStorageDoesNotTakeIsAPauseAllTheSameAndTapsOnce() = runTest {
        val process = started()
        fix(5, 0.0)
        journal.failWrites = true

        process.recorder.pause()
        runCurrent()
        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.storageFull).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())

        assertThat(process.active.storageFull).isFalse()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
    }

    @Test
    fun aHikeThatRestedAgainBeforeTheStorageTookItsResumeEndsWithThePausesTap() = runTest {
        val process = started()
        walkAndRest()
        journal.failWrites = true
        walkOn()
        repeat(REST_FIXES) { fix(5, 125.0) }
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()

        journal.failWrites = false
        fix(5, 125.0)

        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED, RESUMED, PAUSED).inOrder()
        assertThat(shownPaused()).containsExactly(false, true, false, true).inOrder()
    }

    @Test
    fun aHikeThatPausesAndResumesByItselfTapsAsForTheButtons() = runTest {
        val process = started()
        walkAndRest()
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()

        walkOn()

        assertThat(process.active.isPaused).isFalse()
        assertThat(taps).containsExactly(STARTED, PAUSED, RESUMED).inOrder()
        assertThat(shownPaused()).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun aWalkOnTheFullStorageDoesNotTakeIsNotSaidToHaveResumedNorPausedAgain() = runTest {
        val process = started()
        walkAndRest()
        journal.failWrites = true
        walkOn()
        assertThat(process.active.isAutoPaused).isTrue()

        // Location goes: the hike takes in the ground walked, and is paused as it was all along.
        location.hasEnded.value = true
        runCurrent()

        assertThat(process.active.locationUnavailable).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
    }

    @Test
    fun takingOverAnAutomaticPauseTapsNothingMoreForTheHikeStoodStillAlready() = runTest {
        val process = started()
        walkAndRest()

        process.recorder.pause()
        runCurrent()

        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()
    }

    @Test
    fun aHikePausedBecauseLocationOrItsServiceWentTaps() = runTest {
        val process = started()
        fix(5, 0.0)
        location.hasEnded.value = true
        runCurrent()
        assertThat(process.active.locationUnavailable).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED).inOrder()

        location.hasEnded.value = false
        process.recorder.resume()
        runCurrent()
        process.recorder.onServiceRefused()
        runCurrent()

        assertThat(process.active.serviceRefused).isTrue()
        assertThat(taps).containsExactly(STARTED, PAUSED, RESUMED, PAUSED).inOrder()
    }

    @Test
    fun aHikeFoundInterruptedTapsOnlyOnceTheHikerContinuesIt() = runTest {
        started().also { fix(5, 0.0) }.die()
        taps.clear()

        val next = launched()
        assertThat(next.recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(taps).isEmpty()

        next.recorder.continueInterrupted()
        advanceTimeBy(Duration.ofSeconds(10).toMillis())

        assertThat(next.active.isPaused).isFalse()
        assertThat(taps).containsExactly(STARTED)
    }

    @Test
    fun anInterruptedHikeTapsAsItIsSavedAndNotAsItIsDiscarded() = runTest {
        started().also { walkAndRest() }.die()
        val saving = launched()
        taps.clear()
        saving.recorder.saveInterrupted()
        runCurrent()
        assertThat(saving.recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(taps).containsExactly(STOPPED)

        saving.recorder.acknowledge()
        saving.recorder.start()
        runCurrent()
        saving.die()
        val discarding = launched()
        taps.clear()
        discarding.recorder.discard()
        runCurrent()
        assertThat(discarding.recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(taps).isEmpty()
    }

    @Test
    fun aHikeInterruptedWhilePausedStaysPausedWhenContinuedAndTapsNothing() = runTest {
        val process = started()
        fix(5, 0.0)
        process.recorder.pause()
        runCurrent()
        process.die()
        taps.clear()

        val next = launched()
        next.recorder.continueInterrupted()
        advanceTimeBy(Duration.ofSeconds(10).toMillis())

        assertThat(next.active.isPaused).isTrue()
        assertThat(taps).isEmpty()
    }

    @Test
    fun aStopThatCannotBeSavedTapsOnceTryAgainHasSavedIt() = runTest {
        val process = started()
        fix(5, 0.0)
        fix(5, 10.0)
        outbox.failWrites = true

        process.recorder.stop()
        runCurrent()
        assertThat(process.recorder.state.value).isInstanceOf(WatchRecordingState.Unsaved::class.java)
        assertThat(taps).containsExactly(STARTED)

        outbox.failWrites = false
        process.recorder.retrySave()
        runCurrent()
        assertThat(taps).containsExactly(STARTED, STOPPED).inOrder()
    }

    @Test
    fun aHikeTooShortToKeepIsStoppedAllTheSame() = runTest {
        val process = started()

        process.recorder.stop()
        runCurrent()

        assertThat(process.recorder.state.value)
            .isEqualTo(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))
        assertThat(taps).containsExactly(STARTED, STOPPED).inOrder()
    }

    private companion object {
        /** Five minutes of fixes, five seconds apart: what it takes to call a rest one. */
        const val REST_FIXES = 61
    }
}
