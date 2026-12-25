package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchRecordingSession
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
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderLocationEndTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val service = FakeRecordingServiceStarter()
    private val location = ScriptedWatchLocationSource()

    private class ScriptedWatchLocationSource : WatchLocationSource {
        var precise = true
        var isOn = true
        var listeners = 0
            private set
        var nextFlow: () -> Flow<LocationFix> = { emptyFlow() }

        override fun hasPreciseLocation(): Boolean = precise

        override fun isLocationOn(): Boolean = isOn

        override fun locationOn(): Flow<Boolean> = flowOf(isOn)

        override fun fixes(): Flow<LocationFix> = nextFlow()
            .onStart { listeners += 1 }
            .onCompletion { listeners -= 1 }
    }

    private fun TestScope.recorder(): WatchRecorder {
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        val sender = WatchWalkSender(link, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, backgroundScope)
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        val follow = TrailFollowController(
            trails = trails,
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
            service = service,
            tapper = {},
            phone = phone,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = backgroundScope
        ).also {
            it.load()
            runCurrent()
        }
    }

    private fun WatchRecorder.active(): WatchRecordingState.Active = state.value as WatchRecordingState.Active

    @Test
    fun emptyLocationFeedAtStartPausesRecordingPreservesJournalAndAllowsRetry() = runTest {
        location.nextFlow = { emptyFlow() }
        val recorder = recorder()

        recorder.start()
        runCurrent()

        val paused = recorder.active()
        assertThat(paused.isPaused).isTrue()
        assertThat(paused.clock.isRunning).isFalse()
        assertThat(paused.locationUnavailable).isTrue()
        assertThat(paused.serviceRefused).isFalse()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.map { it::class })
            .containsExactly(WatchJournalEntry.Began::class, WatchJournalEntry.Paused::class)
            .inOrder()

        // Advancing time while paused does not advance the walk clock.
        clock.advanceBy(Duration.ofMinutes(10))
        assertThat(paused.clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(0L)

        // Retrying from the foreground once location is back resumes recording.
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        recorder.resume()
        runCurrent()

        val resumed = recorder.active()
        assertThat(resumed.isPaused).isFalse()
        assertThat(resumed.clock.isRunning).isTrue()
        assertThat(resumed.locationUnavailable).isFalse()
        assertThat(location.listeners).isEqualTo(1)

        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()

        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
    }

    @Test
    fun locationFeedClosingAfterTwoGoodFixesPausesPreservesPointsAndResumeStartsNewSegment() = runTest {
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        val recorder = recorder()

        recorder.start()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()

        channel.close()
        runCurrent()

        val paused = recorder.active()
        assertThat(paused.isPaused).isTrue()
        assertThat(paused.clock.isRunning).isFalse()
        assertThat(paused.locationUnavailable).isTrue()
        assertThat(paused.distanceMeters).isWithin(0.5).of(10.0)
        assertThat(journal.entries.count { it is WatchJournalEntry.Point }).isEqualTo(2)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Paused::class.java)

        clock.advanceBy(Duration.ofMinutes(10))
        assertThat(paused.clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)

        // Resuming starts a new segment: distance covered during the gap is never counted.
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        recorder.resume()
        runCurrent()

        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 500.0))
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 510.0))
        runCurrent()

        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(20.0)
        assertThat(recorder.active().locationUnavailable).isFalse()

        recorder.stop()
        runCurrent()
        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        val saved = outbox.walk(kept.walkId)!!
        assertThat(saved.points).hasSize(4)
        assertThat(saved.points[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun stoppingAfterLocationFeedClosesSavesTheKeptPoints() = runTest {
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        val recorder = recorder()

        recorder.start()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()
        channel.close()
        runCurrent()

        recorder.stop()
        runCurrent()

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(outbox.walk(kept.walkId)!!.points).hasSize(2)
        assertThat(kept.distanceMeters).isWithin(0.5).of(10.0)
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun quietButStillOpenLocationFeedIndoorsStaysRecording() = runTest {
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        val recorder = recorder()

        recorder.start()
        runCurrent()
        clock.advanceBy(Duration.ofMinutes(2))
        runCurrent()

        val active = recorder.active()
        assertThat(active.isPaused).isFalse()
        assertThat(active.clock.isRunning).isTrue()
        assertThat(active.locationUnavailable).isFalse()
        assertThat(active.hasFix).isFalse()
        assertThat(location.listeners).isEqualTo(1)
    }

    @Test
    fun resumingAfterRecoveryWhenLocationEndedBeforeDeathStartsANewSegment() = runTest {
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        val first = recorder()
        first.start()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()
        channel.close()
        runCurrent()

        clock.advanceBy(Duration.ofMinutes(15))
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        val recovered = recorder()
        assertThat(recovered.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)

        recovered.continueInterrupted()
        runCurrent()
        assertThat(recovered.active().isPaused).isTrue()

        recovered.resume()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 600.0))
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 610.0))
        runCurrent()

        assertThat(recovered.active().distanceMeters).isWithin(0.5).of(20.0)
        recovered.stop()
        runCurrent()
        val keptId = ((recovered.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept).walkId
        assertThat(outbox.walk(keptId)!!.points[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun resumingAfterContinueWhoseLocationFeedEndedStartsANewSegment() = runTest {
        val began = WatchJournalEntry.Began("walk-2", START_MILLIS, null)
        val session = WatchRecordingSession.begin(began)
        var bytes = WatchJournalCodec.encodeLine(began)
        listOf(5_000L to 0.0, 10_000L to 10.0).forEach { (at, north) ->
            val point = checkNotNull(session.admit(fixAt(START_MILLIS + at, north), START_MILLIS + at))
            val entry = WatchJournalEntry.Point(point)
            session.apply(entry)
            bytes += WatchJournalCodec.encodeLine(entry)
        }
        journal.bytes = bytes
        clock.set(Instant.ofEpochMilli(START_MILLIS + 60_000L))
        location.nextFlow = { emptyFlow() }

        val recovered = recorder()
        recovered.continueInterrupted()
        runCurrent()
        assertThat(recovered.active().isPaused).isTrue()
        assertThat(recovered.active().locationUnavailable).isTrue()

        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        recovered.resume()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 700.0))
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 710.0))
        runCurrent()

        assertThat(recovered.active().distanceMeters).isWithin(0.5).of(20.0)
        recovered.stop()
        runCurrent()
        val keptId = ((recovered.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept).walkId
        assertThat(outbox.walk(keptId)!!.points[2].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun aCollectorEndingAfterPauseOrStopNeverTouchesTheWalkThatReplacedIt() = runTest {
        // Each held feed outlives its cancellation, then ends normally once released: a late collector.
        val releases = mutableListOf<CompletableDeferred<Unit>>()
        val held = {
            flow<LocationFix> {
                val release = CompletableDeferred<Unit>().also(releases::add)
                withContext(NonCancellable) { release.await() }
            }
        }
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = held
        val recorder = recorder()
        recorder.start()
        runCurrent()

        // Paused by hand, then resumed on a new feed while the one Pause cancelled still runs.
        recorder.pause()
        runCurrent()
        location.nextFlow = { open }
        recorder.resume()
        runCurrent()
        assertThat(location.listeners).isEqualTo(2)
        val resumed = recorder.state.value
        val journalAfterResume = journal.bytes!!.copyOf()

        releases[0].complete(Unit)
        runCurrent()

        assertThat(location.listeners).isEqualTo(1)
        assertThat(recorder.state.value).isSameInstanceAs(resumed)
        assertThat(recorder.active().clock.isRunning).isTrue()
        assertThat(journal.bytes).isEqualTo(journalAfterResume)

        // Stopped, then a new walk started while the stopped walk's feed still runs.
        recorder.stop()
        runCurrent()
        recorder.acknowledge()
        runCurrent()
        location.nextFlow = held
        recorder.start()
        runCurrent()
        val firstWalkId = recorder.active().walkId
        recorder.stop()
        runCurrent()
        recorder.acknowledge()
        runCurrent()
        location.nextFlow = { open }
        recorder.start()
        runCurrent()
        val next = recorder.state.value as WatchRecordingState.Active
        assertThat(next.walkId).isNotEqualTo(firstWalkId)
        assertThat(location.listeners).isEqualTo(2)

        releases[1].complete(Unit)
        runCurrent()

        assertThat(recorder.state.value).isSameInstanceAs(next)
        assertThat(recorder.active().clock.isRunning).isTrue()
        assertThat(recorder.active().locationUnavailable).isFalse()
        assertThat(journal.entries.map { it::class }).containsExactly(WatchJournalEntry.Began::class)
    }

    @Test
    fun aFeedEndingWhenThePauseCannotBeWrittenStillStopsTheClockAndResumeWritesTheBreakFirst() = runTest {
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        val recorder = recorder()
        recorder.start()
        runCurrent()
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 0.0))
        clock.advanceBy(Duration.ofSeconds(5))
        channel.trySend(fixAt(clock.nowEpochMillis(), 10.0))
        runCurrent()
        val written = journal.bytes!!.copyOf()
        journal.failWrites = true

        channel.close()
        runCurrent()

        val paused = recorder.active()
        assertThat(paused.isPaused).isTrue()
        assertThat(paused.clock.isRunning).isFalse()
        assertThat(paused.locationUnavailable).isTrue()
        assertThat(journal.bytes).isEqualTo(written)
        clock.advanceBy(Duration.ofMinutes(10))
        assertThat(paused.clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)

        // The break must reach the journal before any fix is asked for.
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.bytes).isEqualTo(written)

        journal.failWrites = false
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(journal.entries.takeLast(2).map { it::class })
            .containsExactly(WatchJournalEntry.Paused::class, WatchJournalEntry.Resumed::class)
            .inOrder()

        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 500.0))
        clock.advanceBy(Duration.ofSeconds(5))
        open.tryEmit(fixAt(clock.nowEpochMillis(), 510.0))
        runCurrent()
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(20.0)
        val replayed = checkNotNull(WatchRecordingSession.replay(journal.entries))
        assertThat(replayed.distanceMeters).isWithin(0.5).of(20.0)
    }

    @Test
    fun withLocationOffStartBeginsNothingAndSaysSoAndOnlyAnotherTapStartsOnceItIsOn() = runTest {
        location.nextFlow = { MutableSharedFlow() }
        location.isOn = false
        val recorder = recorder()
        recorder.start()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.LOCATION_OFF))
        assertThat(service.starts).isEqualTo(0)
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.bytes).isNull()

        location.isOn = true
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Idle::class.java)

        recorder.start()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
    }

    @Test
    fun withLocationOffContinueLeavesTheWalkInterruptedAndSaysSoAndItCanStillBeSaved() = runTest {
        switchedOffMidWalk()
        val startsBefore = service.starts
        val journalBefore = journal.bytes!!.copyOf()
        // The app is opened again after its process died.
        val recovered = recorder()

        recovered.continueInterrupted()
        runCurrent()

        val interrupted = recovered.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.refusal).isEqualTo(WatchStartRefusal.LOCATION_OFF)
        assertThat(interrupted.isStarting).isFalse()
        assertThat(service.starts).isEqualTo(startsBefore)
        assertThat(journal.bytes).isEqualTo(journalBefore)

        recovered.saveInterrupted()
        runCurrent()
        assertThat((recovered.state.value as WatchRecordingState.Stopped).outcome)
            .isInstanceOf(WatchStopOutcome.Kept::class.java)
    }

    @Test
    fun withLocationOffResumingAWalkPausedByHandSaysSoAndLeavesItPaused() = runTest {
        location.nextFlow = { MutableSharedFlow() }
        val recorder = recorder()
        recorder.start()
        runCurrent()
        recorder.pause()
        runCurrent()
        assertThat(recorder.active().locationUnavailable).isFalse()

        location.isOn = false
        recorder.resume()
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(service.starts).isEqualTo(1)
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Paused::class.java)
    }

    /** A walk of two fixes, ten metres, whose feed ended as Location was switched off. */
    private fun TestScope.switchedOffMidWalk(whenOff: () -> Unit = {}): WatchRecorder {
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        val recorder = recorder()
        recorder.start()
        runCurrent()
        for (metersNorth in listOf(0.0, 10.0)) {
            clock.advanceBy(Duration.ofSeconds(5))
            channel.trySend(fixAt(clock.nowEpochMillis(), metersNorth))
        }
        runCurrent()
        whenOff()
        location.isOn = false
        channel.close()
        runCurrent()
        return recorder
    }

    @Test
    fun locationSwitchedOffMidWalkPausesItAndAResumeStillOffSaysSoWithoutBeginningAnything() = runTest {
        val recorder = switchedOffMidWalk()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
        val startsBefore = service.starts
        val journalBefore = journal.bytes!!.copyOf()

        assertThat(recorder.active().resumeAttempt).isEqualTo(0L)
        repeat(2) { index ->
            recorder.resume()
            runCurrent()
            assertThat(recorder.active().resumeAttempt).isEqualTo(index + 1L)
        }

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(service.starts).isEqualTo(startsBefore)
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.bytes).isEqualTo(journalBefore)
    }

    @Test
    fun locationBackWithinASecondDoesNotResumeTheWalkByItself() = runTest {
        val recorder = switchedOffMidWalk()

        clock.advanceBy(Duration.ofMillis(500))
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        location.isOn = true
        advanceTimeBy(Duration.ofMinutes(5).toMillis())
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(location.listeners).isEqualTo(0)

        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().locationUnavailable).isFalse()
        assertThat(location.listeners).isEqualTo(1)
    }

    @Test
    fun locationSwitchedOffWithTheStorageFullPausesAndTheBreakIsWrittenOnceThereIsSpaceThoughStillOff() = runTest {
        val recorder = switchedOffMidWalk { journal.failWrites = true }

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Point::class.java)
        val pausedAt = clock.nowEpochMillis()

        journal.failWrites = false
        clock.advanceBy(Duration.ofSeconds(15))
        advanceTimeBy(Duration.ofSeconds(16).toMillis())
        runCurrent()

        assertThat((journal.entries.last() as WatchJournalEntry.Paused).atEpochMillis).isEqualTo(pausedAt)
        assertThat(recorder.active().storageFull).isFalse()
        assertThat(recorder.active().locationUnavailable).isTrue()

        // There is space again, but Resume still has no Location to resume on.
        val journalBefore = journal.bytes!!.copyOf()
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(journal.bytes).isEqualTo(journalBefore)
    }

    /**
     * The phone is in reach and does not answer: the watch waits for it, Location goes off
     * meanwhile, and the phone's silence is then taken for nothing recording.
     */
    private fun TestScope.locationGoesOffWhileThePhoneIsAsked(tap: () -> Unit) {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        tap()
        runCurrent()
        location.isOn = false
        advanceTimeBy(PHONE_WAIT_MILLIS)
        runCurrent()
    }

    @Test
    fun locationSwitchedOffWhileStartWaitsForThePhoneBeginsNoHike() = runTest {
        val recorder = recorder()

        locationGoesOffWhileThePhoneIsAsked {
            recorder.start()
            runCurrent()
            assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        }

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.LOCATION_OFF))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun locationSwitchedOffWhileContinueWaitsForThePhoneLeavesTheWalkAsItWas() = runTest {
        switchedOffMidWalk()
        location.isOn = true
        val journalBefore = journal.bytes!!.copyOf()
        // The app is opened again after its process died.
        val recovered = recorder()

        locationGoesOffWhileThePhoneIsAsked {
            recovered.continueInterrupted()
            runCurrent()
            assertThat((recovered.state.value as WatchRecordingState.Interrupted).isStarting).isTrue()
        }

        val interrupted = recovered.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.refusal).isEqualTo(WatchStartRefusal.LOCATION_OFF)
        assertThat(journal.bytes).isEqualTo(journalBefore)
    }

    @Test
    fun locationSwitchedOffWhileResumeWritesTheWaitingPauseLeavesTheWalkPaused() = runTest {
        val recorder = switchedOffMidWalk { journal.failWrites = true }
        location.isOn = true
        journal.failWrites = false
        // The storage takes the pause that waited for it, and Location goes off as it does.
        journal.beforeAppend = { location.isOn = false }

        recorder.resume()
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(recorder.active().storageFull).isFalse()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.count { it is WatchJournalEntry.Paused }).isEqualTo(1)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Paused::class.java)
    }

    @Test
    fun stoppingWithLocationOffKeepsTheWalkAndAFeedEndingAfterItChangesNothing() = runTest {
        val recorder = switchedOffMidWalk()

        recorder.stop()
        runCurrent()

        val stopped = recorder.state.value as WatchRecordingState.Stopped
        val kept = stopped.outcome as WatchStopOutcome.Kept
        assertThat(kept.distanceMeters).isWithin(0.5).of(10.0)
        assertThat(outbox.walk(kept.walkId)!!.points).hasSize(2)
        assertThat(journal.bytes).isNull()

        // Location is switched off just after another walk was stopped.
        recorder.acknowledge()
        runCurrent()
        location.isOn = true
        val channel = Channel<LocationFix>(Channel.UNLIMITED)
        location.nextFlow = { channel.consumeAsFlow() }
        recorder.start()
        runCurrent()
        recorder.stop()
        location.isOn = false
        channel.close()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun resumingWithoutPrecisePermissionKeepsWalkPausedWithoutStartingServiceOrWritingJournal() = runTest {
        location.nextFlow = { emptyFlow() }
        val recorder = recorder()
        recorder.start()
        runCurrent()

        val startsBefore = service.starts
        val entriesBefore = journal.entries.size
        location.precise = false

        assertThat(recorder.active().resumeAttempt).isEqualTo(0L)
        repeat(2) { index ->
            recorder.resume()
            runCurrent()
            assertThat(recorder.active().resumeAttempt).isEqualTo(index + 1L)
        }

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(service.starts).isEqualTo(startsBefore)
        assertThat(journal.entries).hasSize(entriesBefore)
    }

    private companion object {
        /** Longer than a Start waits for the phone's answer. */
        const val PHONE_WAIT_MILLIS = 10_000L
    }
}
