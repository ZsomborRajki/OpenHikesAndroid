package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.testing.AutoPauseWalkFixture
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
 * The pause a walk makes by itself when the hiker stops, and every way it ends or becomes another
 * kind of pause. When a stop is one is [app.openhikes.core.model.WatchAutoPause]'s to say.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderAutoPauseTest {
    private val clock = TestClock(START_MILLIS)
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = EndingLocationSource()
    private val service = FakeRecordingServiceStarter()
    private val isSwitchOn = MutableStateFlow(true)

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
        val recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = service,
            tapper = {},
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
            autoPauseSwitch = { isSwitchOn },
            clock = hikeClock,
            ioDispatcher = UnconfinedTestDispatcher(test.testScheduler),
            scope = scope
        ).also { it.load() }

        val active: WatchRecordingState.Active
            get() = recorder.state.value as WatchRecordingState.Active

        fun die() = scope.cancel()
    }

    private fun TestScope.started(): Process = Process(this).also {
        runCurrent()
        it.recorder.start()
        runCurrent()
    }

    /** Moves the clock [seconds] on and reports a fix [metersNorth] of the start. */
    private fun TestScope.fix(seconds: Long, metersNorth: Double, elevationMeters: Double = 500.0) {
        clock.advanceBy(Duration.ofSeconds(seconds))
        val fix = fixAt(clock.nowEpochMillis(), metersNorth).copy(elevationMeters = elevationMeters)
        location.fake.fixes.tryEmit(fix)
        runCurrent()
    }

    /** Two fixes on foot, 60 meters apart, then a rest at the second until the walk has paused itself. */
    private fun TestScope.walkAndRest() {
        fix(5, 0.0)
        fix(30, 60.0)
        repeat(REST_FIXES) { count -> fix(5, 60.0 + count % 3 * 4.0) }
    }

    /** Six fixes on foot, straight away from the rest: the third is far enough to be sure of. */
    private fun TestScope.walkOn() = repeat(6) { count -> fix(5, 75.0 + count * 10.0) }

    private fun seconds(epochMillis: Long): Long = (epochMillis - START_MILLIS) / 1_000L

    /** The breaks in the journal, in order, and the second of each. */
    private fun breaks(): List<Pair<String, Long>> = journal.entries.mapNotNull { entry ->
        when (entry) {
            is WatchJournalEntry.Paused -> "paused" to seconds(entry.atEpochMillis)
            is WatchJournalEntry.AutoPaused -> "autoPaused" to seconds(entry.sinceEpochMillis)
            is WatchJournalEntry.Resumed -> "resumed" to seconds(entry.atEpochMillis)
            else -> null
        }
    }

    private fun nowSecond(): Long = seconds(clock.nowEpochMillis())

    private fun Process.activeSeconds(): Long = active.clock.activeMillisAt(clock.nowEpochMillis()) / 1_000L

    private fun keptSeconds(): List<Long> =
        checkNotNull(outbox.walk(outbox.walkIds.single())).points.map { seconds(it.timestampEpochMillis) }

    /** The phone's recorder is held to the same fixture, so a rest breaks a hike alike on either device. */
    @Test
    fun aWalkWithARestKeepsWhatThePhoneKeepsOfItAndReachesThePhoneAsABreak() = runTest {
        val process = started()
        val pauses = mutableListOf<Boolean>()

        AutoPauseWalkFixture.fixes(START_MILLIS).values.forEach { fix ->
            clock.advanceBy(Duration.ofSeconds(5))
            location.fake.fixes.tryEmit(fix)
            runCurrent()
            if (pauses.lastOrNull() != process.active.isAutoPaused) pauses += process.active.isAutoPaused
            assertThat(location.fake.listeners).isEqualTo(1)
        }
        assertThat(process.active.climbMeters).isEqualTo(AutoPauseWalkFixture.CLIMB_METERS)
        assertThat(process.active.averageSpeedMps).isWithin(0.005).of(AutoPauseWalkFixture.AVERAGE_SPEED_MPS)
        process.recorder.stop()
        runCurrent()

        assertThat(pauses).containsExactly(false, true, false).inOrder()
        assertThat(keptSeconds()).containsExactlyElementsIn(AutoPauseWalkFixture.KEPT_SECONDS).inOrder()
        val resumed = checkNotNull(outbox.walk(outbox.walkIds.single())).points
            .single { it.hasFlag(RecordingPointFlags.RESUMED) }
        assertThat(seconds(resumed.timestampEpochMillis)).isEqualTo(AutoPauseWalkFixture.RESUMED_AT_SECOND)
    }

    @Test
    fun theFiguresGoOnWhereTheyWereInAHikeContinuedAfterItsProcessDied() = runTest {
        started().also { walkAndRest() }.die()
        val next = Process(this)
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(20))
        next.recorder.continueInterrupted()
        advanceTimeBy(Duration.ofSeconds(10).toMillis())
        // 60 meters in the half minute before the process died.
        assertThat(next.active.climbMeters).isEqualTo(0.0)
        assertThat(next.active.averageSpeedMps).isWithin(0.01).of(2.0)

        // A height 40 meters above the last one, on the other side of the gap, is not climbed.
        repeat(9) { count -> fix(5, 800.0 + count * 10.0, elevationMeters = 540.0 + count) }

        assertThat(next.active.climbMeters).isEqualTo(8.0)
        // And 80 in the 40 since: the gap is no part of it.
        assertThat(next.active.averageSpeedMps).isWithin(0.01).of(2.0)
    }

    @Test
    fun aRestStopsTheClockWhereItBeganAndWalkingOnResumesFromTheFirstStep() = runTest {
        val process = started()
        walkAndRest()

        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(process.activeSeconds()).isEqualTo(35L)
        assertThat(process.active.distanceMeters).isWithin(1.0).of(60.0)
        assertThat(breaks()).containsExactly("autoPaused" to 35L)

        val restedUntil = nowSecond()
        walkOn()

        assertThat(process.active.isPaused).isFalse()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(process.active.hasFix).isTrue()
        // From the first step away, not from the fix that made the rule sure of it.
        val resumedAt = breaks().last().second
        assertThat(resumedAt).isAtMost(restedUntil + 5)
        assertThat(process.activeSeconds()).isEqualTo(35L + nowSecond() - resumedAt)
        assertThat(process.active.distanceMeters).isGreaterThan(60.0 + 45.0)
    }

    @Test
    fun aRestWhereGpsGoesQuietPausesTheWalkWhenItIsLongEnough() = runTest {
        val process = started()
        fix(5, 0.0)
        fix(30, 60.0)
        repeat(8) { fix(5, 61.0) }
        assertThat(process.active.isPaused).isFalse()

        // Indoors: no fix comes any more. The recorder set its check as the rest began, and the fixes
        // since moved only the hike's clock, so the scheduler has the five minutes still before it.
        clock.advanceBy(Duration.ofSeconds(335L - nowSecond()))
        advanceTimeBy(Duration.ofMinutes(5).toMillis() + 1L)
        runCurrent()

        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(breaks()).containsExactly("autoPaused" to 35L)
    }

    @Test
    fun aPauseByHandIsNotEndedByWalkingOnNorIsAnAutomaticOneTheHikerTookOver() = runTest {
        val process = started()
        fix(5, 0.0)
        process.recorder.pause()
        runCurrent()
        walkOn()
        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isFalse()
        process.recorder.resume()
        runCurrent()

        fix(30, 60.0)
        repeat(REST_FIXES) { fix(5, 60.0) }
        assertThat(process.active.isAutoPaused).isTrue()
        val stoppedAt = breaks().last().second
        val activeSeconds = process.activeSeconds()

        process.recorder.pause()
        runCurrent()
        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(location.fake.listeners).isEqualTo(0)
        assertThat(breaks().takeLast(2)).containsExactly("autoPaused" to stoppedAt, "paused" to nowSecond()).inOrder()

        walkOn()
        assertThat(process.active.isPaused).isTrue()
        // The rest before the tap is no more part of the hike than the pause after it.
        assertThat(process.activeSeconds()).isEqualTo(activeSeconds)
    }

    @Test
    fun resumeEndsAnAutomaticPauseAtTheTap() = runTest {
        val process = started()
        walkAndRest()
        val startsBefore = service.starts

        process.recorder.resume()
        runCurrent()

        assertThat(process.active.isPaused).isFalse()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(breaks()).containsExactly("autoPaused" to 35L, "resumed" to nowSecond()).inOrder()
        assertThat(location.fake.listeners).isEqualTo(1)
        assertThat(service.starts).isEqualTo(startsBefore + 1)
        // The rest that is over does not count towards the next one.
        repeat(10) { fix(5, 60.0) }
        assertThat(process.active.isPaused).isFalse()
    }

    @Test
    fun locationSwitchedOffDuringAnAutomaticPauseLeavesTheResumingToTheHiker() = runTest {
        val process = started()
        walkAndRest()

        location.fake.isOn.value = false
        location.hasEnded.value = true
        runCurrent()

        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(process.active.locationUnavailable).isTrue()

        location.fake.isOn.value = true
        location.hasEnded.value = false
        runCurrent()
        walkOn()
        assertThat(process.active.isPaused).isTrue()
        assertThat(location.fake.listeners).isEqualTo(0)

        process.recorder.resume()
        runCurrent()
        assertThat(process.active.isPaused).isFalse()
        assertThat(process.active.locationUnavailable).isFalse()
    }

    @Test
    fun aResumeThatFindsLocationOffOrALostServiceEndsTheWaitForTheHikerToWalkOn() = runTest {
        val process = started()
        walkAndRest()
        // Off, though the feed has not ended yet.
        location.fake.isOn.value = false

        process.recorder.resume()
        runCurrent()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(process.active.locationUnavailable).isTrue()

        location.fake.isOn.value = true
        process.recorder.resume()
        runCurrent()
        repeat(REST_FIXES + 1) { fix(5, 60.0) }
        assertThat(process.active.isAutoPaused).isTrue()

        process.recorder.onServiceRefused()
        runCurrent()
        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(process.active.serviceRefused).isTrue()
        walkOn()
        assertThat(process.active.isPaused).isTrue()
    }

    @Test
    fun aWalkStoppedDuringAnAutomaticPauseIsKeptWithoutTheScatterOfTheRest() = runTest {
        val process = started()
        walkAndRest()

        process.recorder.stop()
        runCurrent()

        assertThat(process.recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(keptSeconds()).containsExactly(5L, 35L).inOrder()
        assertThat(journal.bytes).isNull()
        assertThat(location.fake.listeners).isEqualTo(0)
    }

    @Test
    fun aWalkWhoseProcessDiedDuringAnAutomaticPauseGoesOnWhenContinued() = runTest {
        started().also { walkAndRest() }.die()
        val next = Process(this)
        runCurrent()
        val interrupted = next.recorder.state.value as WatchRecordingState.Interrupted
        assertThat(seconds(interrupted.stoppedAtEpochMillis)).isEqualTo(35L)
        clock.advanceBy(Duration.ofMinutes(20))

        next.recorder.continueInterrupted()
        advanceTimeBy(Duration.ofSeconds(10).toMillis())

        assertThat(next.active.isPaused).isFalse()
        assertThat(next.activeSeconds()).isEqualTo(35L)
        assertThat(breaks()).containsExactly("autoPaused" to 35L, "resumed" to nowSecond()).inOrder()
        fix(5, 800.0)
        assertThat(next.active.distanceMeters).isWithin(1.0).of(60.0)
    }

    @Test
    fun aWalkWhoseProcessDiedDuringAnAutomaticPauseTheHikerTookOverStaysPausedWhenContinued() = runTest {
        val process = started()
        walkAndRest()
        process.recorder.pause()
        runCurrent()
        process.die()
        val next = Process(this)
        runCurrent()

        next.recorder.continueInterrupted()
        advanceTimeBy(Duration.ofSeconds(10).toMillis())

        assertThat(next.active.isPaused).isTrue()
        assertThat(next.active.isAutoPaused).isFalse()
        assertThat(location.fake.listeners).isEqualTo(0)
    }

    @Test
    fun aWalkSavedAfterItsProcessDiedDuringAnAutomaticPauseEndsWhereTheHikerStopped() = runTest {
        started().also { walkAndRest() }.die()
        val next = Process(this)
        runCurrent()

        next.recorder.saveInterrupted()
        runCurrent()

        assertThat(keptSeconds()).containsExactly(5L, 35L).inOrder()
        val kept = checkNotNull(outbox.walk(outbox.walkIds.single()))
        assertThat(seconds(kept.endedAtEpochMillis)).isEqualTo(35L)
    }

    @Test
    fun withTheStorageFullTheWalkStillPausesAndResumesOnceThereIsSpaceWithTheGroundSince() = runTest {
        val process = started()
        fix(5, 0.0)
        fix(30, 60.0)
        journal.failWrites = true
        repeat(REST_FIXES) { fix(5, 60.0) }
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(process.active.storageFull).isTrue()

        walkOn()
        // Neither the pause nor its end is on disk, so nothing may follow them there.
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(process.active.distanceMeters).isWithin(1.0).of(60.0)
        assertThat(breaks()).isEmpty()

        journal.failWrites = false
        fix(5, 135.0)
        assertThat(process.active.isPaused).isFalse()
        assertThat(process.active.storageFull).isFalse()
        assertThat(breaks().map { it.first }).containsExactly("autoPaused", "resumed").inOrder()
        assertThat(process.active.distanceMeters).isGreaterThan(60.0 + 45.0)
    }

    @Test
    fun anAutomaticPauseTakenOverWithTheStorageFullIsWrittenInOrderOnceThereIsSpace() = runTest {
        val process = started()
        fix(5, 0.0)
        fix(30, 60.0)
        journal.failWrites = true
        repeat(REST_FIXES) { fix(5, 60.0) }
        process.recorder.pause()
        runCurrent()
        val pausedAt = nowSecond()
        assertThat(process.active.isAutoPaused).isFalse()

        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())

        assertThat(breaks()).containsExactly("autoPaused" to 35L, "paused" to pausedAt).inOrder()
        assertThat(process.active.storageFull).isFalse()
        assertThat(process.active.isPaused).isTrue()
    }

    /** Every write from the pause on, one by one: the pause itself, its end, and each fix after it. */
    @Test
    fun aWriteThatFailsAnywhereInAPauseAndItsEndLosesNoneOfTheWayOut() = runTest {
        val process = started()
        for (failing in 1..9) {
            fix(5, 0.0)
            fix(30, 60.0)
            repeat(REST_FIXES - 1) { fix(5, 60.0) }
            journal.failAppendIn = failing
            fix(5, 60.0)
            assertThat(process.active.isAutoPaused).isTrue()
            val restedUntil = nowSecond()

            walkOn()
            fix(5, 135.0)
            assertThat(process.active.isPaused).isFalse()
            process.recorder.stop()
            runCurrent()

            // The rule was sure by the third fix. A later one is recorded alone, or said not to be.
            assertWithMessage("write $failing").that(keptSeconds())
                .containsAtLeastElementsIn((1..3).map { restedUntil + it * 5 })
            outbox.remove(outbox.walkIds.single())
            process.recorder.acknowledge()
            process.recorder.start()
            advanceTimeBy(Duration.ofSeconds(10).toMillis())
        }
    }

    @Test
    fun groundWalkedWithTheStorageFullJoinsTheHikeHoweverTheWaitForSpaceEnds() = runTest {
        val process = started()
        val endings = mapOf<String, () -> Unit>(
            "stop" to { process.recorder.stop() },
            "pause" to { process.recorder.pause() },
            "service lost" to { process.recorder.onServiceRefused() },
            "location ended" to { location.hasEnded.value = true },
            "switch off" to { isSwitchOn.value = false },
            "resume" to {
                journal.failWrites = false
                process.recorder.resume()
            }
        )
        endings.forEach { (name, end) ->
            walkAndRest()
            val restedUntil = nowSecond()
            journal.failWrites = true
            walkOn()
            assertThat(process.active.isAutoPaused).isTrue()
            assertThat(process.active.storageFull).isTrue()

            end()
            runCurrent()
            journal.failWrites = false
            advanceTimeBy(Duration.ofMinutes(1).toMillis())
            assertThat((process.recorder.state.value as? WatchRecordingState.Active)?.isAutoPaused).isNotEqualTo(true)
            process.recorder.stop()
            runCurrent()

            assertWithMessage(name).that(keptSeconds())
                .containsAtLeastElementsIn((1..6).map { restedUntil + it * 5 })
            location.hasEnded.value = false
            isSwitchOn.value = true
            outbox.remove(outbox.walkIds.single())
            process.recorder.acknowledge()
            process.recorder.start()
            advanceTimeBy(Duration.ofSeconds(10).toMillis())
        }
    }

    /** The journal still has the scatter of the rest that the kept hike left out. */
    @Test
    fun aHikeStoppedWithItsPauseUnwrittenIsNotOfferedAgainWhenItsJournalOutlivesTheStop() = runTest {
        for (walksOn in listOf(false, true)) {
            val process = started()
            advanceTimeBy(Duration.ofSeconds(10).toMillis())
            fix(5, 0.0)
            fix(30, 60.0)
            val stoppedAt = nowSecond()
            repeat(REST_FIXES - 1) { count -> fix(5, 60.0 + count % 3 * 4.0) }
            journal.failWrites = true
            journal.failRemove = true
            fix(5, 60.0)
            assertThat(process.active.isAutoPaused).isTrue()
            if (walksOn) walkOn()

            process.recorder.stop()
            runCurrent()
            process.die()
            val journaled = journal.entries.filterIsInstance<WatchJournalEntry.Point>()
            assertThat(seconds(journaled.last().point.timestampEpochMillis)).isGreaterThan(stoppedAt)
            journal.failWrites = false
            journal.failRemove = false
            val next = Process(this)
            runCurrent()

            assertThat(next.recorder.state.value).isEqualTo(WatchRecordingState.Idle())
            assertThat(journal.bytes).isNull()
            outbox.remove(outbox.walkIds.single())
            next.die()
        }
    }

    @Test
    fun withThePhonesSwitchOffARestIsPartOfTheWalk() = runTest {
        isSwitchOn.value = false
        val process = started()
        walkAndRest()

        assertThat(process.active.isPaused).isFalse()
        assertThat(process.activeSeconds()).isEqualTo(nowSecond())

        // Turned on, it counts from then.
        isSwitchOn.value = true
        val turnedOnAt = nowSecond()
        repeat(REST_FIXES + 1) { fix(5, 60.0) }
        assertThat(process.active.isAutoPaused).isTrue()
        assertThat(breaks()).containsExactly("autoPaused" to turnedOnAt + 5)
    }

    @Test
    fun turningTheSwitchOffDuringAnAutomaticPauseMakesItTheHikers() = runTest {
        val process = started()
        walkAndRest()

        // Indoors, where no position may come to notice it with.
        clock.advanceBy(Duration.ofMinutes(1))
        isSwitchOn.value = false
        runCurrent()

        assertThat(process.active.isPaused).isTrue()
        assertThat(process.active.isAutoPaused).isFalse()
        assertThat(location.fake.listeners).isEqualTo(0)
        assertThat(breaks()).containsExactly("autoPaused" to 35L, "paused" to nowSecond()).inOrder()
    }

    private companion object {
        /** Five minutes of fixes, five seconds apart: what it takes to call a rest one. */
        const val REST_FIXES = 60
    }
}
