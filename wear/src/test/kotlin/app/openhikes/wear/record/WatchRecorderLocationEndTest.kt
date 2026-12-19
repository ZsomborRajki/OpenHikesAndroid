package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.model.DistanceUnit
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
        var listeners = 0
            private set
        var nextFlow: () -> Flow<LocationFix> = { emptyFlow() }

        override fun hasPreciseLocation(): Boolean = precise

        override fun fixes(): Flow<LocationFix> = nextFlow()
            .onStart { listeners += 1 }
            .onCompletion { listeners -= 1 }
    }

    private fun TestScope.recorder(): WatchRecorder {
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
            clock = clock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = service,
            phone = phone,
            follow = follow,
            sender = sender,
            units = { DistanceUnit.METRIC },
            clock = clock,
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
    fun cancelledOrLateCollectorFromPauseOrPreviousSessionDoesNotInterruptNextState() = runTest {
        // A flow that completes normally when released, even after cancellation, simulating a late collector.
        val releaseFirst = CompletableDeferred<Unit>()
        location.nextFlow = {
            flow {
                try {
                    releaseFirst.await()
                } catch (_: Throwable) {
                    // Intentionally swallow to verify WatchRecorder's generation guard against a late completion.
                }
            }
        }
        val recorder = recorder()
        recorder.start()
        runCurrent()

        // Hand-pause: the stale collector completing must not flip locationUnavailable on.
        recorder.pause()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isFalse()

        // Resume with a new open flow: the stale collector from before Pause must not pause the resumed walk.
        val open = MutableSharedFlow<LocationFix>(extraBufferCapacity = 16)
        location.nextFlow = { open }
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().locationUnavailable).isFalse()

        // Stop and start a brand-new session while a previous session's collector finishes late.
        val releasePrevious = CompletableDeferred<Unit>()
        recorder.stop()
        runCurrent()
        recorder.acknowledge()
        runCurrent()

        location.nextFlow = {
            flow {
                try {
                    releasePrevious.await()
                } catch (_: Throwable) {
                    // Late return after Stop.
                }
            }
        }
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
        val secondWalkId = recorder.active().walkId
        assertThat(secondWalkId).isNotEqualTo(firstWalkId)
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().locationUnavailable).isFalse()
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

        recorder.resume()
        runCurrent()

        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().locationUnavailable).isTrue()
        assertThat(service.starts).isEqualTo(startsBefore)
        assertThat(journal.entries).hasSize(entriesBefore)
    }
}
