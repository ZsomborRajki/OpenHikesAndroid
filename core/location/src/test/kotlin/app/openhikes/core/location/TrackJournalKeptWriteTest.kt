package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.TrackJournalSession
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the journal keeps when a write fails, what it says of it, and what its retry then writes. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalKeptWriteTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val startMillis = clock.now().toEpochMilli()
    private val handles = FaultyHandleFactory()
    private val dir: File by lazy { tempFolder.newFolder("journal") }

    @Test
    fun aFailureSaysWhetherTheJournalKeptTheWriteForItsRetry() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        handles.failAllSynchronizes = true
        assertThat(failureOf { journal.flush() }.isKeptForRetry).isTrue()
        pass(seconds = RETRIES_SECONDS - 1)
        assertThat(failureOf { journal.pause(startMillis + 2_000L) }.isKeptForRetry).isTrue()
        pass(seconds = 1)

        assertThat(failureOf { journal.flush() }.isKeptForRetry).isFalse()
        assertThat(failureOf { journal.resume(startMillis + 3_000L) }.isKeptForRetry).isFalse()
    }

    /** On a full phone the few bytes of a point still fit the track file, and the metadata's new copy does not. */
    @Test
    fun metadataThatCannotBeWrittenBesideTheTrackIsKeptToo() = runTest {
        val journal = startJournal()
        val failures = collectFailures(journal)
        val blocked = blockMetadataFile()
        journal.append(pointAt(second = 1))
        assertThat(failureOf { journal.flush() }.isKeptForRetry).isTrue()
        assertThat(secondsOnDisk()).containsExactly(1L)
        assertThat(failureOf { journal.pause(startMillis + 2_000L) }.isKeptForRetry).isTrue()

        blocked.deleteRecursively()
        pass(seconds = 6)

        assertThat(secondsOnDisk()).containsExactly(1L)
        assertThat(readJournal().metadata.pausedIntervals.single().isOpen).isTrue()
        pass(seconds = RETRIES_SECONDS)
        assertThat(failures).isEmpty()
    }

    @Test
    fun aWriteTheJournalCannotTakeIsNotKept() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        journal.finish(atEpochMillis = startMillis + 2_000L)

        assertThat(failureOf { journal.pause(startMillis + 3_000L) }.isKeptForRetry).isFalse()
        assertThat(failureOf { journal.resume(startMillis + 4_000L) }.isKeptForRetry).isFalse()
        assertThat(readJournal().metadata.pausedIntervals).isEmpty()
        assertThat(readJournal().metadata.endedAtEpochMillis).isEqualTo(startMillis + 2_000L)
    }

    @Test
    fun writesTriedBeforeTheRetryIsDueSpendNoRetry() = runTest {
        val journal = startJournal()
        val failures = collectFailures(journal)
        journal.append(pointAt(second = 1))
        handles.failAllSynchronizes = true
        failureOf { journal.flush() }

        repeat(RETRIES_SECONDS - 1) { second ->
            pass(seconds = 1)
            val failure = runCatching { journal.append(pointAt(second = 2L + second)) }.exceptionOrNull()
            assertThat((failure as TrackJournalException?)?.isKeptForRetry).isNotEqualTo(false)
        }
        assertThat(failures).isEmpty()
        assertThat(handles.syncAttempts).isGreaterThan(TrackJournal.MAX_FLUSH_RETRY_ATTEMPTS + 1)
        pass(seconds = 1)
        assertThat(failures).hasSize(1)

        handles.failAllSynchronizes = false
        journal.flush()
        assertThat(secondsOnDisk()).containsExactlyElementsIn(1L..RETRIES_SECONDS.toLong()).inOrder()
    }

    @Test
    fun aPointMakesTheRetryThatIsDueWhileThePhoneSleptThroughItsTimer() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        handles.failAllSynchronizes = true
        failureOf { journal.flush() }

        // Time goes by on the clock alone: no timer runs.
        val kept = listOf(5L, 10L, 20L).mapIndexed { index, seconds ->
            clock.advanceBy(Duration.ofSeconds(seconds))
            failureOf { journal.append(pointAt(second = 2L + index)) }.isKeptForRetry
        }

        assertThat(kept).containsExactly(true, true, false).inOrder()
    }

    @Test
    fun aPauseThatWaitedIsTriedAgainUntilTheMetadataTakesItToo() = runTest {
        val journal = startJournal()
        val failures = collectFailures(journal)
        journal.append(pointAt(second = 1))
        handles.remainingSyncFailures = 1
        val pausedAt = startMillis + 2_000L
        assertThat(failureOf { journal.pause(pausedAt, byHiker = true) }.isKeptForRetry).isTrue()
        val blocked = blockMetadataFile()

        pass(seconds = 60)

        // Its points were written, once, and the pause only marked: the retries ran out over the metadata.
        assertThat(secondsOnDisk()).containsExactly(1L)
        assertThat(readJournal().metadata.isPausedByHiker).isTrue()
        assertThat(journal.isUnresolved(failures.single())).isTrue()

        blocked.deleteRecursively()
        journal.flush()
        assertThat(journal.isUnresolved(failures.single())).isFalse()
        val onDisk = readJournal()
        assertThat(onDisk.metadata.pausedIntervals.single().startedAtEpochMillis).isEqualTo(pausedAt)
        assertThat(onDisk.metadata.isPausedByHiker).isTrue()
        assertThat(secondsOnDisk()).containsExactly(1L)
    }

    @Test
    fun aCutThatWaitedTakesBackWrittenAndUnwrittenPointsAndNoneTakenSince() = runTest {
        val journal = startJournal()
        listOf(1L, 2L, 8L).forEach { journal.append(pointAt(it)) }
        journal.flush()
        journal.append(pointAt(second = 9))
        handles.failAllSynchronizes = true

        val stoppedAt = startMillis + 2_000L
        val failure = failureOf { journal.pauseDiscardingPointsAfter(stoppedAt, cutoffEpochMillis = stoppedAt) }
        assertThat(failure.isKeptForRetry).isTrue()
        assertThat(journal.takenPoints()?.map(::second)).containsExactly(1L, 2L).inOrder()
        assertThat(failureOf { journal.resume(startMillis + 12_000L) }.isKeptForRetry).isTrue()
        journal.append(pointAt(second = 13, flags = RecordingPointFlags.RESUMED))
        assertThat(journal.takenPoints()?.map(::second)).containsExactly(1L, 2L, 13L).inOrder()

        handles.failAllSynchronizes = false
        pass(seconds = 60)

        val onDisk = readJournal()
        assertThat(secondsOnDisk()).containsExactly(1L, 2L, 13L).inOrder()
        assertThat(onDisk.points.last().hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        val pause = onDisk.metadata.pausedIntervals.single()
        assertThat(pause.startedAtEpochMillis).isEqualTo(stoppedAt)
        assertThat(pause.endedAtEpochMillis).isEqualTo(startMillis + 12_000L)
    }

    @Test
    fun aCutThatLeavesNothingToWriteStillShortensTheFileAtTheRetry() = runTest {
        val journal = startJournal()
        listOf(1L, 8L, 9L).forEach { journal.append(pointAt(it)) }
        journal.flush()
        handles.remainingSyncFailures = 1

        val stoppedAt = startMillis + 2_000L
        val failure = failureOf { journal.pauseDiscardingPointsAfter(stoppedAt, cutoffEpochMillis = stoppedAt) }
        assertThat(failure.isKeptForRetry).isTrue()
        val attempts = handles.syncAttempts
        pass(seconds = 6)

        assertThat(handles.syncAttempts).isEqualTo(attempts + 1)
        assertThat(secondsOnDisk()).containsExactly(1L)
        assertThat(readJournal().metadata.pausedIntervals.single().isOpen).isTrue()
    }

    /** The points to take back are read from the track file first, which can fail as any write can. */
    @Test
    fun aCutTheTrackCouldNotBeReadForWaitsForItsRetryToo() = runTest {
        val journal = startJournal()
        listOf(1L, 2L, 8L).forEach { journal.append(pointAt(it)) }
        journal.flush()
        journal.append(pointAt(second = 9))
        val outage = JournalOutage(dir).apply { blockTrack() }

        val stoppedAt = startMillis + 2_000L
        val failure = failureOf { journal.pauseDiscardingPointsAfter(stoppedAt, cutoffEpochMillis = stoppedAt) }
        assertThat(failure.isKeptForRetry).isTrue()
        assertThat(failureOf { journal.resume(startMillis + 12_000L) }.isKeptForRetry).isTrue()
        journal.append(pointAt(second = 13, flags = RecordingPointFlags.RESUMED))

        outage.end()
        assertThat(journal.takenPoints()?.map(::second)).containsExactly(1L, 2L, 13L).inOrder()
        pass(seconds = 60)

        assertThat(secondsOnDisk()).containsExactly(1L, 2L, 13L).inOrder()
        val pause = readJournal().metadata.pausedIntervals.single()
        assertThat(pause.startedAtEpochMillis).isEqualTo(stoppedAt)
        assertThat(pause.endedAtEpochMillis).isEqualTo(startMillis + 12_000L)
    }

    @Test
    fun aDiscardLetsGoOfAPauseThatWaited() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        handles.failAllSynchronizes = true
        assertThat(failureOf { journal.pause(startMillis + 2_000L) }.isKeptForRetry).isTrue()

        journal.discard()
        handles.failAllSynchronizes = false
        journal.start(sessionId = "next", startedAtEpochMillis = startMillis)
        pass(seconds = 60)

        assertThat(readJournal().metadata.sessionId).isEqualTo("next")
        assertThat(readJournal().metadata.pausedIntervals).isEmpty()
        assertThat(readJournal().points).isEmpty()
    }

    private suspend fun TestScope.startJournal(): TrackJournal = TrackJournal(
        directory = dir,
        clock = clock,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        handleFactory = handles,
        flushScope = backgroundScope
    ).also { it.start(sessionId = "outage", startedAtEpochMillis = startMillis) }

    private fun TestScope.collectFailures(journal: TrackJournal): List<TrackJournalFlushFailure> {
        val failures = mutableListOf<TrackJournalFlushFailure>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) {
            journal.backgroundFlushFailures.toList(failures)
        }
        runCurrent()
        return failures
    }

    private suspend fun failureOf(write: suspend () -> Unit): TrackJournalException =
        runCatching { write() }.exceptionOrNull() as TrackJournalException

    /** The metadata is written beside itself first, so a folder in that place fails every write of it. */
    private fun blockMetadataFile(): File = File(dir, "${TrackJournal.METADATA_FILE_NAME}.tmp").apply { mkdirs() }

    private suspend fun TestScope.readJournal(): TrackJournalSession =
        checkNotNull(TrackJournal(dir, clock, StandardTestDispatcher(testScheduler)).loadSession())

    private suspend fun TestScope.secondsOnDisk(): List<Long> = readJournal().points.map(::second)

    private fun second(point: RecordingPoint): Long = (point.timestampEpochMillis - startMillis) / 1_000L

    private fun TestScope.pass(seconds: Int) = repeat(seconds) {
        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        runCurrent()
    }

    private fun pointAt(second: Long, flags: Int = RecordingPointFlags.NONE): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + second * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = startMillis + second * 1_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 533.0,
        courseDegrees = 45.0,
        speedMps = 1.2,
        flags = flags
    )

    private companion object {
        /** From the first failure until the last retry: 5, 10 and 20 seconds. */
        const val RETRIES_SECONDS = 35
    }
}
