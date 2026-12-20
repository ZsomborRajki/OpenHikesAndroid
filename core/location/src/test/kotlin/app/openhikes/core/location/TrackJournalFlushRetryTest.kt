package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A journal write that fails is retried a bounded number of times, never into another session. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalFlushRetryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun oneShotFlushFailureSchedulesBoundedRetryAndPersistsExactOnce() = runTest {
        val dir = tempFolder.newFolder("journal-one-shot-retry")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        val collectJob = backgroundScope.launch(dispatcher) {
            journal.backgroundFlushFailures.toList(failures)
        }
        val sessionId = UUID.randomUUID().toString()
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        val flushError = runCatching { journal.flush() }.exceptionOrNull()
        assertThat(flushError).isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(handleFactory.syncAttempts).isEqualTo(1)
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(2)
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
        assertThat(failures).isEmpty()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionId)
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(point.timestampEpochMillis)
        collectJob.cancel()
    }

    @Test
    fun sustainedFlushFailureStopsAfterBoundedRetriesAndPreservesPendingForRecovery() = runTest {
        val dir = tempFolder.newFolder("journal-sustained-failure")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(failAllSynchronizes = true)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        val collectJob = backgroundScope.launch(dispatcher) {
            journal.backgroundFlushFailures.toList(failures)
        }
        val sessionId = UUID.randomUUID().toString()
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        val flushError = runCatching { journal.flush() }.exceptionOrNull()
        assertThat(flushError).isInstanceOf(TrackJournalException.Io::class.java)

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        val expectedAttempts = 1 + TrackJournal.MAX_FLUSH_RETRY_ATTEMPTS
        assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)
        assertThat(failures).hasSize(1)

        // Full storage must not retry forever.
        clock.advanceBy(Duration.ofMinutes(5))
        advanceTimeBy(300_000L)
        runCurrent()
        assertThat(handleFactory.syncAttempts).isEqualTo(expectedAttempts)

        val readerDuringFailure = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        assertThat(checkNotNull(readerDuringFailure.loadSession()).points).isEmpty()

        // Once storage recovers, pending records are still preserved and flush exact-once.
        assertThat(journal.isUnresolved(failures.single())).isTrue()
        handleFactory.failAllSynchronizes = false
        journal.flush()
        assertThat(journal.isUnresolved(failures.single())).isFalse()
        val readerAfterRecovery = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val recovered = checkNotNull(readerAfterRecovery.loadSession())
        assertThat(recovered.metadata.sessionId).isEqualTo(sessionId)
        assertThat(recovered.points).hasSize(1)
        assertThat(recovered.points.single().timestampEpochMillis).isEqualTo(point.timestampEpochMillis)
        collectJob.cancel()
    }

    @Test
    fun scheduledRetryCannotWriteIntoDiscardedOrSubsequentSession() = runTest {
        val dir = tempFolder.newFolder("journal-retry-session-isolation")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 1)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        journal.start(sessionId = "discarded-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        runCurrent()
        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)

        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        journal.discard()
        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(1)
        assertThat(journal.journalFile.exists()).isFalse()
        assertThat(journal.metadataFile.exists()).isFalse()

        // Repeat with an immediate subsequent session before the failed session's retry would fire.
        handleFactory.remainingSyncFailures = 1
        journal.start(sessionId = "old-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 2L))
        runCurrent()
        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)

        journal.discard()
        val nextPoint = pointAt(offsetSeconds = 10L)
        journal.start(sessionId = "new-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(nextPoint)
        runCurrent()

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.metadata.sessionId).isEqualTo("new-session")
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.points.single().timestampEpochMillis).isEqualTo(nextPoint.timestampEpochMillis)
    }

    @Test
    fun readTriggeredFlushFailureKeepsBoundedRetryScheduled() = runTest {
        val dir = tempFolder.newFolder("journal-read-flush-retry")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val handleFactory = FaultyHandleFactory(remainingSyncFailures = 2)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            handleFactory = handleFactory,
            flushScope = backgroundScope
        )
        val failures = mutableListOf<TrackJournalFlushFailure>()
        backgroundScope.launch(dispatcher) { journal.backgroundFlushFailures.toList(failures) }
        val point = pointAt(offsetSeconds = 1L)
        journal.start(sessionId = "read-session", startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(point)
        runCurrent()

        assertThat(runCatching { journal.flush() }.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(runCatching { journal.loadSession() }.exceptionOrNull())
            .isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(handleFactory.syncAttempts).isEqualTo(2)

        clock.advanceBy(Duration.ofSeconds(60))
        advanceTimeBy(60_000L)
        runCurrent()

        assertThat(handleFactory.syncAttempts).isEqualTo(3)
        assertThat(failures).isEmpty()
        val loaded = checkNotNull(TrackJournal(dir, clock, dispatcher).loadSession())
        assertThat(loaded.points.map { it.timestampEpochMillis }).containsExactly(point.timestampEpochMillis)
    }

    @Test
    fun wallClockRollbackDoesNotDelayQuietFeedScheduledFlush() = runTest {
        val dir = tempFolder.newFolder("journal-wall-clock-rollback")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            flushScope = backgroundScope
        )
        val initialInstant = clock.now()
        journal.start(sessionId = "rollback-session", startedAtEpochMillis = initialInstant.toEpochMilli())

        // Roll wall clock back by one hour without rewinding monotonic time.
        clock.set(initialInstant.minus(Duration.ofHours(1)))
        val point = pointAt(offsetSeconds = 1L)
        journal.append(point)
        runCurrent()
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofMillis(TrackJournal.MAX_FLUSH_INTERVAL_MILLIS))
        advanceTimeBy(TrackJournal.MAX_FLUSH_INTERVAL_MILLIS)
        runCurrent()

        val freshReader = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(freshReader.loadSession())
        assertThat(loaded.points).hasSize(1)
        assertThat(loaded.metadata.lastUpdatedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
    }

    private fun pointAt(offsetSeconds: Long): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + offsetSeconds * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli() + offsetSeconds * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 533.0,
        courseDegrees = 45.0,
        speedMps = 1.2
    )
}
