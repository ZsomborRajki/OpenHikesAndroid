package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.TrackJournalMetadata
import app.openhikes.core.model.TrackJournalSession
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a new process finds when the one before ended while a pause, a resume, an Auto-Pause's cut or
 * a stop was on its way to disk: one of the journal's two files may be ahead of the other by then.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalNextProcessTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val startMillis = clock.now().toEpochMilli()
    private val handles = FaultyHandleFactory()
    private val dir: File by lazy { tempFolder.newFolder("journal") }
    private val outage by lazy { JournalOutage(dir) }

    @Test
    fun aHikersPauseIsFoundThoughTheMetadataCouldNotTakeIt() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        outage.blockMetadata()
        val pausedAt = at(second = 2)
        assertThat(failureOf { journal.pause(pausedAt, byHiker = true) }.isKeptForRetry).isTrue()

        val found = nextProcess()
        assertThat(found.metadata.isPausedByHiker).isTrue()
        assertThat(found.metadata.pausedIntervals.single().startedAtEpochMillis).isEqualTo(pausedAt)
        assertThat(found.points.map(::second)).containsExactly(1L)
        assertThat(openInNextProcess()?.isPausedByHiker).isTrue()
    }

    @Test
    fun aHikersPauseIsFoundThoughThePointsBeforeItCouldNotBeWritten() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        handles.failAllSynchronizes = true
        assertThat(failureOf { journal.pause(at(second = 2), byHiker = true) }.isKeptForRetry).isTrue()

        assertThat(nextProcess().metadata.isPausedByHiker).isTrue()
        assertThat(nextProcess().points).isEmpty()
    }

    @Test
    fun anAutoPauseTheHikerMadeTheirOwnIsFoundAsTheirs() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        journal.pause(at(second = 2))
        outage.blockMetadata()
        failureOf { journal.pause(at(second = 5), byHiker = true) }

        val pause = nextProcess().metadata.pausedIntervals.single()
        assertThat(pause.isOpen && pause.isByHiker).isTrue()
        assertThat(pause.startedAtEpochMillis).isEqualTo(at(second = 2))
    }

    /** The recording then looks as if it still went on, which one that paused by itself may. */
    @Test
    fun anAutoPauseTheMetadataCouldNotTakeIsNotFoundAndItsCutIs() = runTest {
        val journal = startJournal()
        listOf(1L, 2L, 8L).forEach { journal.append(pointAt(it)) }
        journal.flush()
        outage.blockMetadata()
        val stoppedAt = at(second = 2)
        failureOf { journal.pauseDiscardingPointsAfter(stoppedAt, cutoffEpochMillis = stoppedAt) }

        assertThat(nextProcess().metadata.goesOnByItself(clock.now().toEpochMilli())).isTrue()
        assertThat(nextProcess().points.map(::second)).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun anAutoPauseWhoseCutCouldNotBeWrittenLeavesTheRecordingAsItWas() = runTest {
        val journal = startJournal()
        listOf(1L, 2L, 8L).forEach { journal.append(pointAt(it)) }
        journal.flush()
        handles.failAllSynchronizes = true
        journal.append(pointAt(second = 9))
        val stoppedAt = at(second = 2)
        failureOf { journal.pauseDiscardingPointsAfter(stoppedAt, cutoffEpochMillis = stoppedAt) }

        assertThat(nextProcess().metadata.goesOnByItself(clock.now().toEpochMilli())).isTrue()
        assertThat(nextProcess().points.map(::second)).containsAtLeast(1L, 2L).inOrder()
    }

    @Test
    fun aResumeIsFoundWithThePointsSinceThoughTheMetadataCouldNotTakeIt() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        journal.pause(at(second = 2), byHiker = true)
        outage.blockMetadata()
        assertThat(failureOf { journal.resume(at(second = 5)) }.isKeptForRetry).isTrue()
        failureOf {
            journal.append(pointAt(second = 6, flags = RecordingPointFlags.RESUMED))
            journal.flush()
        }

        val found = nextProcess()
        assertThat(found.metadata.goesOnByItself(clock.now().toEpochMilli())).isTrue()
        assertThat(found.metadata.pausedIntervals.single().endedAtEpochMillis).isEqualTo(at(second = 5))
        assertThat(found.points.map(::second)).containsExactly(1L, 6L).inOrder()
    }

    @Test
    fun aRecordingCarriedOnAfterAStopIsNotFoundStopped() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        journal.finish(at(second = 2), title = "Morning Hike", customName = "Short")
        outage.blockMetadata()
        journal.reopenForAppending()
        failureOf { journal.resume(at(second = 5)) }
        failureOf {
            journal.append(pointAt(second = 6, flags = RecordingPointFlags.RESUMED))
            journal.flush()
        }

        val found = nextProcess()
        assertThat(found.metadata.endedAtEpochMillis).isNull()
        assertThat(found.metadata.customName).isNull()
        assertThat(found.points.map(::second)).containsExactly(1L, 6L).inOrder()
        assertThat(openInNextProcess()).isNotNull()
    }

    /** With nowhere to put the resume down, the points since must not make the stopped hike longer. */
    @Test
    fun pointsTakenAfterAResumeWaitForItWhenNothingOnDiskSaysOfIt() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        journal.finish(at(second = 2))
        journal.reopenForAppending()
        outage.blockMetadata()
        outage.blockTrack()
        failureOf { journal.resume(at(second = 5)) }
        failureOf {
            journal.append(pointAt(second = 6, flags = RecordingPointFlags.RESUMED))
            journal.flush()
        }

        outage.end()
        assertThat(nextProcess().metadata.endedAtEpochMillis).isEqualTo(at(second = 2))
        assertThat(nextProcess().points.map(::second)).containsExactly(1L)

        journal.flush()
        assertThat(nextProcess().metadata.endedAtEpochMillis).isNull()
        assertThat(nextProcess().points.map(::second)).containsExactly(1L, 6L).inOrder()
    }

    @Test
    fun aStopTheMetadataCouldNotTakeIsFoundWaitingForTheHiker() = runTest {
        val journal = startJournal()
        journal.append(pointAt(second = 1))
        outage.blockMetadata()
        failureOf { journal.finish(at(second = 2)) }

        val found = nextProcess()
        assertThat(found.metadata.endedAtEpochMillis).isNull()
        assertThat(found.metadata.isPausedByHiker).isTrue()
        assertThat(found.points.map(::second)).containsExactly(1L)

        outage.end()
        journal.finish(at(second = 9))
        val stopped = nextProcess()
        assertThat(stopped.metadata.endedAtEpochMillis).isEqualTo(at(second = 9))
        assertThat(stopped.metadata.pausedIntervals.none { it.isOpen }).isTrue()
        assertThat(openInNextProcess()).isNull()
    }

    @Test
    fun whatTheMetadataSaysLaterCountsBeforeWhatItCouldNotTake() = runTest {
        val journal = startJournal()
        outage.blockMetadata()
        failureOf { journal.pause(at(second = 2), byHiker = true) }
        outage.end()
        journal.resume(at(second = 5))
        assertThat(nextProcess().metadata.goesOnByItself(clock.now().toEpochMilli())).isTrue()

        outage.blockMetadata()
        failureOf { journal.resume(at(second = 6)) }
        outage.end()
        journal.pause(at(second = 8), byHiker = true)
        assertThat(nextProcess().metadata.isPausedByHiker).isTrue()

        journal.finish(at(second = 9))
        assertThat(nextProcess().metadata.endedAtEpochMillis).isEqualTo(at(second = 9))
        assertThat(openInNextProcess()).isNull()
    }

    @Test
    fun aPauseFoundInTheTrackAloneIsClosedByTheResumeOfTheNextProcess() = runTest {
        val journal = startJournal()
        outage.blockMetadata()
        failureOf { journal.pause(at(second = 2), byHiker = true) }
        outage.end()

        val next = journal()
        next.reopenForAppending()
        next.resume(at(second = 60))

        val pause = nextProcess().metadata.pausedIntervals.single()
        assertThat(pause.startedAtEpochMillis).isEqualTo(at(second = 2))
        assertThat(pause.endedAtEpochMillis).isEqualTo(at(second = 60))
        assertThat(nextProcess().metadata.goesOnByItself(clock.now().toEpochMilli())).isTrue()
    }

    @Test
    fun aPauseOfARecordingLetGoOfSaysNothingOfTheNext() = runTest {
        val journal = startJournal()
        outage.blockMetadata()
        failureOf { journal.pause(at(second = 2), byHiker = true) }
        outage.end()
        journal.discard()
        journal.start(sessionId = "next", startedAtEpochMillis = startMillis)

        assertThat(nextProcess().metadata.pausedIntervals).isEmpty()
        assertThat(openInNextProcess()?.sessionId).isEqualTo("next")
    }

    private suspend fun TestScope.startJournal(): TrackJournal =
        journal().also { it.start(sessionId = "outage", startedAtEpochMillis = startMillis) }

    private fun TestScope.journal() = TrackJournal(
        directory = dir,
        clock = clock,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        handleFactory = handles,
        flushScope = backgroundScope
    )

    /** The process ends here, for whoever looks: what waits in the journal's memory is not on disk. */
    private suspend fun TestScope.nextProcess(): TrackJournalSession = checkNotNull(reader().loadSession())

    private suspend fun TestScope.openInNextProcess(): TrackJournalMetadata? = reader().openSession()

    private fun TestScope.reader() = TrackJournal(dir, clock, StandardTestDispatcher(testScheduler))

    private suspend fun TestScope.failureOf(write: suspend () -> Unit): TrackJournalException {
        clock.advanceBy(Duration.ofSeconds(1))
        advanceTimeBy(1_000L)
        runCurrent()
        return runCatching { write() }.exceptionOrNull() as TrackJournalException
    }

    private fun at(second: Long): Long = startMillis + second * 1_000L

    private fun second(point: RecordingPoint): Long = (point.timestampEpochMillis - startMillis) / 1_000L

    private fun pointAt(second: Long, flags: Int = RecordingPointFlags.NONE): RecordingPoint = RecordingPoint(
        latitude = 47.71842 + second * 0.0001,
        longitude = 12.83177,
        timestampEpochMillis = at(second),
        horizontalAccuracyMeters = 4.0,
        flags = flags
    )
}
