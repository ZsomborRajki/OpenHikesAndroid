package app.openhikes.wear.record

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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What follows a pause the watch's full storage did not take: Resume, another Pause, Stop, a late
 * fix, a process that dies, and a disk that stays full. That the pause itself holds is
 * [WatchRecorderTest]'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderUnwrittenPauseTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()

    private fun TestScope.recorder(): WatchRecorder {
        val io = UnconfinedTestDispatcher(testScheduler)
        val follow = TrailFollowController(
            trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            clock = clock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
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
            clock = clock,
            ioDispatcher = io,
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
        val breakInTheWalk = listOf(
            WatchJournalEntry.Paused(pausedAt),
            WatchJournalEntry.Resumed(clock.nowEpochMillis())
        )
        assertThat(journal.entries.takeLast(2)).isEqualTo(breakInTheWalk)

        // Resume wrote the pause, so there is none left to write behind it.
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(journal.entries.takeLast(2)).isEqualTo(breakInTheWalk)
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
