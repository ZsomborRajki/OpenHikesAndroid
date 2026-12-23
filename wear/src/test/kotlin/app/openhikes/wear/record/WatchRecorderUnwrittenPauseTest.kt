package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What follows a pause the watch's storage did not take, or is slow to take: Resume, another Pause,
 * Stop, a late fix, a lost service, a clock put right, a process that dies, and a disk that stays
 * full. That the pause itself holds is [WatchRecorderTest]'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderUnwrittenPauseTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()
    private val disk = StallingDisk()

    private fun TestScope.recorder(): WatchRecorder {
        val io = UnconfinedTestDispatcher(testScheduler)
        val hikeClock = HikeClock(clock)
        val follow = TrailFollowController(
            trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = PhoneRecordingRepository(link, clock, backgroundScope),
            follow = follow,
            sender = WatchWalkSender(
                link,
                outbox,
                FakeWatchWalkRetryScheduler(),
                { false },
                1L,
                io,
                backgroundScope
            ),
            units = { DistanceUnit.METRIC },
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = disk,
            scope = backgroundScope
        ).also {
            it.load()
            runCurrent()
        }
    }

    private fun TestScope.started(): WatchRecorder = recorder().also {
        it.start()
        runCurrent()
    }

    /** Moves the clock [seconds] on and reports a fix [metersNorth] of the start. */
    private fun TestScope.walk(seconds: Long, metersNorth: Double) {
        clock.advanceBy(Duration.ofSeconds(seconds))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), metersNorth))
        runCurrent()
    }

    /** The pauses and resumes in the journal, in order, and when each was. */
    private fun breaks(): List<Pair<String, Long>> = journal.entries.mapNotNull { entry ->
        when (entry) {
            is WatchJournalEntry.Paused -> "paused" to entry.atEpochMillis
            is WatchJournalEntry.Resumed -> "resumed" to entry.atEpochMillis
            else -> null
        }
    }

    private fun WatchRecorder.active(): WatchRecordingState.Active = state.value as WatchRecordingState.Active

    @Test
    fun resumingWaitsForThePauseTheFullStorageDidNotTakeAndASecondPauseChangesNothing() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        val pausedAt = clock.nowEpochMillis()
        journal.failWrites = true
        recorder.pause()
        runCurrent()
        val written = journal.bytes!!.copyOf()
        clock.advanceBy(Duration.ofMinutes(10))

        recorder.resume()
        recorder.pause()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.bytes).isEqualTo(written)

        journal.failWrites = false
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().storageFull).isFalse()
        assertThat(location.listeners).isEqualTo(1)
        val breakInTheWalk = listOf("paused" to pausedAt, "resumed" to clock.nowEpochMillis())
        assertThat(breaks()).isEqualTo(breakInTheWalk)

        // Resume wrote the pause, so there is none left to write behind it.
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(breaks()).isEqualTo(breakInTheWalk)
        assertThat(recorder.active().isPaused).isFalse()
    }

    @Test
    fun aResumeTheFullStorageCannotTakeLeavesTheWalkPausedAndSaysSo() = runTest {
        val recorder = started()
        walk(5, 0.0)
        recorder.pause()
        runCurrent()
        assertThat(recorder.active().storageFull).isFalse()
        journal.failWrites = true

        recorder.resume()
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(location.listeners).isEqualTo(0)
    }

    @Test
    fun aFixThatArrivesWhileThePauseIsWrittenIsNoPartOfTheWalk() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        journal.failWrites = true
        // One fix, at the pause's own write: a fix for every write would be answered by another write.
        journal.beforeAppend = {
            journal.beforeAppend = {}
            clock.advanceBy(Duration.ofSeconds(5))
            location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), 20.0))
        }

        recorder.pause()
        runCurrent()
        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
        assertThat(journal.entries.count { it is WatchJournalEntry.Point }).isEqualTo(2)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Paused::class.java)
    }

    @Test
    fun aPauseTheStorageStaysTooFullForIsTriedAgainNowAndThenNeverInALoop() = runTest {
        val recorder = started()
        walk(5, 0.0)
        journal.failWrites = true
        var tries = 0
        journal.beforeAppend = { tries += 1 }

        recorder.pause()
        runCurrent()
        assertThat(tries).isEqualTo(1)

        advanceTimeBy(Duration.ofHours(1).toMillis())
        assertThat(tries).isIn(Range.closed(60, 240))
        assertThat(recorder.active().storageFull).isTrue()

        recorder.stop()
        runCurrent()
        val triesByStop = tries
        advanceTimeBy(Duration.ofHours(1).toMillis())
        assertThat(tries).isEqualTo(triesByStop)
    }

    @Test
    fun aPauseIsShownBeforeTheStorageAnswersAndAStopPressedMeanwhileWaitsAndKeepsTheWalk() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        disk.isStalled = true

        recorder.pause()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isFalse()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Point::class.java)

        // Nothing can say that the walk is kept before the storage answers: it stays shown paused.
        recorder.stop()
        clock.advanceBy(Duration.ofSeconds(30))
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)

        disk.recover()
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(outbox.walk(outbox.walkIds.single())!!.points).hasSize(2)
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aServiceLostWhileTheStorageStallsIsShownPausedAndSaysWhyBeforeItAnswers() = runTest {
        val recorder = started()
        walk(5, 0.0)
        disk.isStalled = true

        recorder.onServiceRefused()
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().serviceRefused).isTrue()
    }

    @Test
    fun aPausePressedWhileAFixIsStillBeingWrittenStopsTheClockAtTheTap() = runTest {
        val recorder = started()
        walk(5, 0.0)
        disk.isStalled = true
        walk(5, 10.0)
        val tappedAt = clock.nowEpochMillis()

        recorder.pause()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(30))
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)

        disk.recover()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.last()).isEqualTo(WatchJournalEntry.Paused(tappedAt))
    }

    @Test
    fun aServiceRefusedWhileResumeIsWrittenNeverShowsTheWalkRecordingNorAsksForItsFixes() = runTest {
        val recorder = started()
        walk(5, 0.0)
        val pausedAt = clock.nowEpochMillis()
        journal.failWrites = true
        recorder.pause()
        runCurrent()
        journal.failWrites = false
        clock.advanceBy(Duration.ofMinutes(10))
        val resumedAt = clock.nowEpochMillis()
        val timesAsked = location.timesAsked
        val shown = mutableListOf<WatchRecordingState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { recorder.state.toList(shown) }

        disk.isStalled = true
        recorder.resume()
        runCurrent()
        recorder.onServiceRefused()
        clock.advanceBy(Duration.ofSeconds(30))
        runCurrent()
        disk.recover()
        runCurrent()

        assertThat(shown.filterNot { (it as WatchRecordingState.Active).isPaused }).isEmpty()
        assertThat(location.timesAsked).isEqualTo(timesAsked)
        assertThat(recorder.active().serviceRefused).isTrue()
        assertThat(recorder.active().storageFull).isFalse()
        assertThat(breaks())
            .containsExactly("paused" to pausedAt, "resumed" to resumedAt, "paused" to resumedAt)
            .inOrder()

        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(5_000L)
    }

    @Test
    fun aResumeThatFoundItsServiceButNoSpaceNoLongerBlamesTheService() = runTest {
        val recorder = started()
        walk(5, 0.0)
        journal.failWrites = true
        recorder.onServiceRefused()
        runCurrent()
        assertThat(recorder.active().resumesInApp).isTrue()

        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(recorder.active().serviceRefused).isFalse()

        // Written later, with the service there: the tile can offer Resume again.
        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(recorder.active().resumesInApp).isFalse()
    }

    @Test
    fun aPauseWrittenAfterTheWatchsClockWasMovedKeepsTheTimeItWasMadeAt() = runTest {
        val recorder = started()
        walk(5, 0.0)
        val pausedAt = clock.nowEpochMillis()
        journal.failWrites = true
        recorder.pause()
        runCurrent()

        clock.set(clock.now().minus(Duration.ofHours(1)))
        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())

        assertThat(journal.entries.last()).isEqualTo(WatchJournalEntry.Paused(pausedAt))
        // The walk's own clock did not move with the watch's.
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(5_000L)
    }

    @Test
    fun aWalkStoppedWithItsPauseUnwrittenIsKeptAndNothingIsWrittenAfterItsJournalWent() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        journal.failWrites = true
        recorder.pause()
        runCurrent()

        recorder.stop()
        runCurrent()
        assertThat(outbox.walk(outbox.walkIds.single())!!.points).hasSize(2)
        assertThat(journal.bytes).isNull()

        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aProcessThatDiesBeforeThePauseIsWrittenLeavesAGapThatIsNeitherDistanceNorTime() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        journal.failWrites = true
        recorder.pause()
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(10))

        // The process dies; there is space by the time the next one reads the journal.
        journal.failWrites = false
        val next = recorder()
        val interrupted = next.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.stoppedAtEpochMillis).isEqualTo(START_MILLIS + 10_000L)
        assertThat(interrupted.distanceMeters).isWithin(0.5).of(10.0)

        next.continueInterrupted()
        runCurrent()
        walk(5, 900.0)
        walk(5, 910.0)
        assertThat(next.active().distanceMeters).isWithin(0.5).of(20.0)
        assertThat(next.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(20_000L)
    }
}

/** The disk's dispatcher: answers at once, or while [isStalled] not until [recover]. */
private class StallingDisk : CoroutineDispatcher() {
    var isStalled = false
    private val waiting = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (isStalled) waiting += block else block.run()
    }

    fun recover() {
        isStalled = false
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
    }
}
