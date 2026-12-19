package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()

    @Test
    fun startAndFlushRoundTripHeaderMetadataAndPoints() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        val startedAt = clock.now().toEpochMilli()

        journal.start(
            sessionId = sessionId,
            startedAtEpochMillis = startedAt,
            title = "Morning Ridge",
            carryingPoints = listOf(
                pointAt(offsetSeconds = 0L, elevation = Double.NaN, speed = Double.POSITIVE_INFINITY)
            )
        )
        journal.append(pointAt(offsetSeconds = 2L, elevation = 540.5, speed = 1.4, flags = RecordingPointFlags.RESUMED))
        journal.flush()

        val loaded = checkNotNull(journal.loadSession())
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 2 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
        assertThat(loaded.metadata.sessionId).isEqualTo(sessionId)
        assertThat(loaded.metadata.title).isEqualTo("Morning Ridge")
        assertThat(loaded.points).hasSize(2)
        assertThat(loaded.points[0].elevationMeters).isNull()
        assertThat(loaded.points[0].speedMps).isNull()
        assertThat(loaded.points[1].elevationMeters).isWithin(0.01).of(540.5)
        assertThat(loaded.points[1].hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun batchAndTimedFlushPersistRecordsWithoutExplicitFlushCall() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())

        repeat(9) { index ->
            journal.append(pointAt(offsetSeconds = index.toLong()))
        }
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        journal.append(pointAt(offsetSeconds = 9L))
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 10 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )

        clock.advanceBy(Duration.ofSeconds(6))
        journal.append(pointAt(offsetSeconds = 15L))
        assertThat(journal.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 11 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
    }

    @Test
    fun scheduledFlushPersistsSmallBatchWhenGpsGoesQuiet() = runTest {
        val dir = tempFolder.newFolder("journal-quiet-flush")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(
            directory = dir,
            clock = clock,
            ioDispatcher = dispatcher,
            flushScope = backgroundScope
        )
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        journal.append(pointAt(offsetSeconds = 2L))
        runCurrent()
        assertThat(journal.journalFile.length()).isEqualTo(TrackJournalCodec.HEADER_BYTE_COUNT.toLong())

        clock.advanceBy(Duration.ofSeconds(45))
        advanceTimeBy(45_000L)
        runCurrent()

        val readerJournal = TrackJournal(directory = dir, clock = clock, ioDispatcher = dispatcher)
        val loaded = checkNotNull(readerJournal.loadSession())
        assertThat(loaded.points).hasSize(2)
    }

    @Test
    fun writeFailureRollsBackTruncatingPartialBatchAndAllowsRetry() = runTest {
        val failingHandleFactory = FaultyHandleFactory(failNextSynchronize = false)
        val journal = TrackJournal(
            directory = tempFolder.newFolder("journal-rollback"),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            handleFactory = failingHandleFactory
        )
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.append(pointAt(offsetSeconds = 1L))
        journal.flush()

        val committedSize = TrackJournalCodec.HEADER_BYTE_COUNT + TrackJournalCodec.RECORD_BYTE_COUNT
        assertThat(journal.journalFile.length()).isEqualTo(committedSize.toLong())

        failingHandleFactory.failNextSynchronize = true
        journal.append(pointAt(offsetSeconds = 5L))
        assertThrows(TrackJournalException.Io::class.java) {
            kotlinx.coroutines.runBlocking { journal.flush() }
        }
        assertThat(journal.journalFile.length()).isEqualTo(committedSize.toLong())

        journal.flush()
        val loaded = checkNotNull(journal.loadSession())
        assertThat(loaded.points).hasSize(2)
    }

    @Test
    fun reopenForAppendingTruncatesTornTrailingTailBeforeAppending() = runTest {
        val dir = tempFolder.newFolder("journal-torn")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val firstJournal = TrackJournal(dir, clock, dispatcher)
        val sessionId = UUID.randomUUID().toString()
        val startedAt = clock.now().toEpochMilli()
        firstJournal.start(sessionId = sessionId, startedAtEpochMillis = startedAt)
        firstJournal.append(pointAt(offsetSeconds = 1L))
        firstJournal.flush()
        firstJournal.close()

        RandomAccessFile(firstJournal.journalFile, "rw").use { raf ->
            raf.seek(raf.length())
            raf.write(byteArrayOf(1, 2, 3, 4, 5))
        }

        val recovered = TrackJournal(dir, clock, dispatcher)
        recovered.reopenForAppending()
        recovered.append(pointAt(offsetSeconds = 10L))
        recovered.flush()

        val session = checkNotNull(recovered.loadSession())
        assertThat(session.points).hasSize(2)
        assertThat(recovered.journalFile.length()).isEqualTo(
            (TrackJournalCodec.HEADER_BYTE_COUNT + 2 * TrackJournalCodec.RECORD_BYTE_COUNT).toLong()
        )
    }

    @Test
    fun pauseDiscardingPointsAfterTrimsBackdatedTailAndRecordsPauseInterval() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val startMillis = clock.now().toEpochMilli()
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startMillis)
        journal.append(pointAt(offsetSeconds = 1L))
        journal.append(pointAt(offsetSeconds = 5L))
        journal.append(pointAt(offsetSeconds = 12L))
        journal.append(pointAt(offsetSeconds = 20L))

        val cutoff = startMillis + 6_000L
        journal.pauseDiscardingPointsAfter(atEpochMillis = cutoff, cutoffEpochMillis = cutoff)

        val loaded = checkNotNull(journal.loadSession())
        assertThat(loaded.points).hasSize(2)
        assertThat(
            loaded.points.map {
                it.timestampEpochMillis - startMillis
            }
        ).containsExactly(1_000L, 5_000L).inOrder()
        assertThat(loaded.metadata.pausedIntervals).hasSize(1)
        assertThat(loaded.metadata.pausedIntervals.single().startedAtEpochMillis).isEqualTo(cutoff)
        assertThat(loaded.metadata.pausedIntervals.single().endedAtEpochMillis).isNull()
    }

    @Test
    fun discardAndDiscardIfSessionIsRespectSessionIdentity() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli())

        journal.discardIfSessionIs("other-session")
        assertThat(journal.journalFile.exists()).isTrue()

        journal.discardIfSessionIs(sessionId)
        assertThat(journal.journalFile.exists()).isFalse()
        assertThat(journal.metadataFile.exists()).isFalse()
    }

    @Test
    fun loadSessionRejectsInvalidHeaderAndUnsupportedVersion() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = clock.now().toEpochMilli())
        journal.close()

        val bytes = journal.journalFile.readBytes()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 99)
        journal.journalFile.writeBytes(bytes)
        assertThrows(TrackJournalException.UnsupportedVersion::class.java) {
            kotlinx.coroutines.runBlocking { journal.loadSession() }
        }

        bytes[0] = 0x00
        journal.journalFile.writeBytes(bytes)
        assertThrows(TrackJournalException.InvalidHeader::class.java) {
            kotlinx.coroutines.runBlocking { journal.loadSession() }
        }
    }

    @Test
    fun retitlingAFinishedSessionChangesItsTitleAloneAndSurvivesAReopen() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val directory = tempFolder.newFolder()
        val journal = TrackJournal(directory = directory, clock = clock, ioDispatcher = dispatcher)
        val startedAt = clock.now().toEpochMilli()
        journal.start(sessionId = "kept", startedAtEpochMillis = startedAt, title = "Hike")
        journal.append(pointAt(offsetSeconds = 0L))
        journal.pause(startedAt + 5_000L)
        journal.resume(startedAt + 65_000L)
        journal.append(pointAt(offsetSeconds = 70L))
        journal.finish(atEpochMillis = startedAt + 80_000L, title = "Morning Hike", customName = "Ridge Loop")
        val finished = checkNotNull(journal.loadSession())

        journal.retitle("Morning Hike near Zermatt")

        val reopened = checkNotNull(
            TrackJournal(directory = directory, clock = clock, ioDispatcher = dispatcher).loadSession()
        )
        assertThat(reopened.metadata).isEqualTo(finished.metadata.copy(title = "Morning Hike near Zermatt"))
        assertThat(reopened.points).isEqualTo(finished.points)
    }

    /**
     * A session counts as unsaved from its start until it is marked saved, a mark that changes
     * nothing else and is refused for another session; unreadable metadata counts as unsaved.
     */
    @Test
    fun aSessionIsUnsavedUntilMarkedSavedAndTheMarkKeepsEverythingElse() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val sessionId = UUID.randomUUID().toString()
        assertThat(journal.holdsUnsavedSession()).isFalse()

        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.now().toEpochMilli(), title = "Ridge")
        journal.append(pointAt(offsetSeconds = 1L))
        journal.finish(atEpochMillis = clock.now().toEpochMilli() + 60_000L, customName = "Ridge Loop")
        assertThat(journal.holdsUnsavedSession()).isTrue()
        val before = checkNotNull(journal.loadSession())

        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking { journal.markSaved(UUID.randomUUID().toString()) }
        }
        assertThat(journal.holdsUnsavedSession()).isTrue()

        clock.advanceBy(Duration.ofSeconds(5))
        journal.markSaved(sessionId)

        assertThat(journal.holdsUnsavedSession()).isFalse()
        val after = checkNotNull(journal.loadSession())
        assertThat(after.metadata.savedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
        assertThat(after.metadata.copy(savedAtEpochMillis = null)).isEqualTo(before.metadata)
        assertThat(after.points).isEqualTo(before.points)

        journal.metadataFile.writeText("{ not json")
        assertThat(journal.holdsUnsavedSession()).isTrue()
    }

    /**
     * A new session never replaces one not yet in the library, readable or not, and leaves its files
     * byte for byte; once that one is marked saved, or discarded, a new one starts.
     */
    @Test
    fun startRefusesToReplaceAnUnsavedSessionUntilItIsMarkedSaved() = runTest {
        val journal = newJournal(UnconfinedTestDispatcher(testScheduler))
        val keptId = UUID.randomUUID().toString()
        journal.start(sessionId = keptId, startedAtEpochMillis = clock.now().toEpochMilli(), title = "Ridge")
        journal.append(pointAt(offsetSeconds = 1L))
        journal.finish(atEpochMillis = clock.now().toEpochMilli() + 60_000L)
        val keptPoints = journal.journalFile.readBytes()
        val keptMetadata = journal.metadataFile.readBytes()

        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking {
                journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(journal.journalFile.readBytes()).isEqualTo(keptPoints)
        assertThat(journal.metadataFile.readBytes()).isEqualTo(keptMetadata)

        journal.metadataFile.writeText("{ not json")
        assertThrows(TrackJournalException::class.java) {
            kotlinx.coroutines.runBlocking {
                journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
            }
        }
        assertThat(journal.journalFile.readBytes()).isEqualTo(keptPoints)

        journal.metadataFile.writeBytes(keptMetadata)
        journal.markSaved(keptId)
        journal.start(sessionId = "next", startedAtEpochMillis = clock.now().toEpochMilli())
        assertThat(checkNotNull(journal.loadSession()).metadata.sessionId).isEqualTo("next")
    }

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

    private fun newJournal(dispatcher: kotlinx.coroutines.CoroutineDispatcher): TrackJournal = TrackJournal(
        directory = tempFolder.newFolder(),
        clock = clock,
        ioDispatcher = dispatcher
    )

    private fun pointAt(
        offsetSeconds: Long,
        elevation: Double? = 533.0,
        speed: Double? = 1.2,
        flags: Int = RecordingPointFlags.NONE
    ): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + offsetSeconds * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli() + offsetSeconds * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = elevation,
        courseDegrees = 45.0,
        speedMps = speed,
        flags = flags
    )

    private class FaultyHandleFactory(
        var failNextSynchronize: Boolean = false,
        var remainingSyncFailures: Int = 0,
        var failAllSynchronizes: Boolean = false
    ) : TrackJournalHandleFactory {
        var syncAttempts: Int = 0
            private set

        override fun open(file: File): TrackJournalHandle {
            val delegate = FileTrackJournalHandle(file)
            return object : TrackJournalHandle {
                override fun seekToEnd(): Long = delegate.seekToEnd()

                override fun write(bytes: ByteArray) = delegate.write(bytes)

                override fun synchronize() {
                    syncAttempts += 1
                    val failureMessage = when {
                        failAllSynchronizes -> "Injected sustained fsync failure"
                        remainingSyncFailures > 0 -> {
                            remainingSyncFailures -= 1
                            "Injected transient fsync failure"
                        }
                        failNextSynchronize -> {
                            failNextSynchronize = false
                            "Injected fsync failure"
                        }
                        else -> null
                    }
                    if (failureMessage != null) throw IOException(failureMessage)
                    delegate.synchronize()
                }

                override fun truncate(length: Long) = delegate.truncate(length)

                override fun close() = delegate.close()
            }
        }
    }
}
