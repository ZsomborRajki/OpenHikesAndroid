package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchWalk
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
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A walk the watch records while its clock is changed, as a paired phone may at any moment: no fix
 * is lost and the walk sent to the phone has its times in order, on the clock it began with, in the
 * same process, in the next, and after a restart of the watch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderClockChangeTest {
    private val clock = TestClock(START_MILLIS)
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private var metersNorth = 0.0

    @Test
    fun aClockChangedMidWalkLosesNoFixAndKeepsItsTimesInOrder() = runTest {
        val watch = process()
        watch.recorder.start()
        runCurrent()
        watch.walk(fixes = 3)
        clock.set(clock.now().plus(Duration.ofHours(1)))
        watch.walk(fixes = 2)
        clock.set(clock.now().minus(Duration.ofHours(2)))
        watch.walk(fixes = 2)
        watch.recorder.stop()
        runCurrent()

        assertThat(secondsOf(keptWalk())).containsExactly(5L, 10L, 15L, 20L, 25L, 30L, 35L).inOrder()
        assertThat(keptWalk().endedAtEpochMillis).isEqualTo(START_MILLIS + 35_000L)
        watch.end()
    }

    @Test
    fun aClockChangedDuringAPauseLeavesTheTimeHikingAsItWas() = runTest {
        val watch = process()
        watch.recorder.start()
        runCurrent()
        watch.walk(fixes = 2)
        watch.recorder.pause()
        runCurrent()
        clock.set(clock.now().minus(Duration.ofHours(1)))
        clock.advanceBy(Duration.ofSeconds(60))
        watch.recorder.resume()
        runCurrent()
        watch.walk(fixes = 2)

        val active = watch.recorder.state.value as WatchRecordingState.Active
        assertThat(active.clock.activeMillisAt(watch.hikeClock.nowEpochMillis())).isEqualTo(20_000L)
        watch.recorder.stop()
        runCurrent()
        assertThat(secondsOf(keptWalk())).containsExactly(5L, 10L, 75L, 80L).inOrder()
        watch.end()
    }

    @Test
    fun aWalkContinuedByTheNextProcessGoesOnOnItsOwnClock() = runTest {
        recordAndDie()
        clock.set(clock.now().minus(Duration.ofHours(1)))
        clock.advanceBy(Duration.ofSeconds(60))

        continueAndStop()

        assertThat(secondsOf(keptWalk())).containsExactly(5L, 10L, 75L, 80L).inOrder()
    }

    @Test
    fun aWalkContinuedAfterARestartOfTheWatchKeepsItsTimesInOrder() = runTest {
        recordAndDie()
        clock.reboot(offFor = Duration.ofSeconds(50), upFor = Duration.ofSeconds(10))

        continueAndStop()

        assertThat(secondsOf(keptWalk())).containsExactly(5L, 10L, 75L, 80L).inOrder()
    }

    @Test
    fun aJournalFromBeforeTheClockWasMarkedGoesOnBehindNoneOfItsOwnPoints() = runTest {
        recordAndDie()
        val unmarked = checkNotNull(journal.bytes).decodeToString().replace(Regex(""","c":\{[^}]*\}"""), "")
        journal.bytes = unmarked.encodeToByteArray()
        assertThat(checkNotNull(journal.bytes?.let(WatchJournalCodec::decode))).isNotNull()
        clock.set(clock.now().minus(Duration.ofHours(1)))

        continueAndStop()

        assertThat(secondsOf(keptWalk())).containsExactly(5L, 10L, 15L, 20L).inOrder()
    }

    private suspend fun TestScope.recordAndDie() {
        val watch = process()
        watch.recorder.start()
        runCurrent()
        watch.walk(fixes = 2)
        watch.end()
    }

    private suspend fun TestScope.continueAndStop() {
        val watch = process()
        watch.recorder.continueInterrupted()
        runCurrent()
        watch.walk(fixes = 2)
        watch.recorder.stop()
        runCurrent()
        watch.end()
    }

    private fun keptWalk(): WatchWalk = checkNotNull(outbox.walk(outbox.walkIds.single()))

    private fun secondsOf(walk: WatchWalk): List<Long> =
        walk.points.map { (it.timestampEpochMillis - START_MILLIS) / 1_000L }

    private inner class Process(
        private val test: TestScope,
        private val scope: CoroutineScope,
        val hikeClock: HikeClock,
        private val location: FakeWatchLocationSource,
        val recorder: WatchRecorder
    ) {
        /** Fixes ten meters and five seconds apart, stamped as the watch's location source does. */
        fun walk(fixes: Int) = repeat(fixes) {
            clock.advanceBy(Duration.ofSeconds(5))
            metersNorth += 10.0
            location.fixes.tryEmit(fixAt(hikeClock.epochMillisAt(clock.monotonicMillis()), metersNorth))
            test.runCurrent()
        }

        fun end() = scope.cancel()
    }

    private suspend fun TestScope.process(): Process {
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        // Ends with the test too, so a failed assertion never leaves its timers running.
        val scope = CoroutineScope(
            backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job) + io
        )
        val link = FakeWearableMessageLink()
        val location = FakeWatchLocationSource()
        val recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            phone = PhoneRecordingRepository(link, clock, scope),
            follow = TrailFollowController(
                trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, scope),
                location = location,
                tapper = {},
                service = object : FollowServiceStarter {
                    override fun start(sessionId: Long) = true

                    override fun stop() = Unit
                },
                clock = hikeClock,
                scope = scope
            ),
            sender = WatchWalkSender(link, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, scope),
            units = { DistanceUnit.METRIC },
            clock = hikeClock,
            ioDispatcher = io,
            scope = scope
        )
        recorder.load()
        runCurrent()
        return Process(this, scope, hikeClock, location, recorder)
    }
}
