package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.FakeGeoidModel
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A session of an app version that recorded heights above the ellipsoid, found by this one. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackJournalEarlierHeightsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val geoid = FakeGeoidModel(seaLevelMeters = 45.0)
    private val heights = seaLevelHeights(geoid)

    private fun TestScope.journal() = TrackJournal(
        directory = tempFolder.root,
        clock = clock,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        heightOfEarlierVersion = heights::ofEarlierVersion
    )

    private suspend fun TestScope.leaveEarlierSession() {
        val journal = journal()
        journal.start(
            sessionId = UUID.randomUUID().toString(),
            startedAtEpochMillis = clock.nowEpochMillis(),
            carryingPoints = listOf(point(0, 480.0).copy(flags = RecordingPointFlags.CARRIED))
        )
        journal.append(point(1, 545.0))
        journal.append(point(2, null))
        journal.close()
        // Its header said nothing of its heights.
        journal.journalFile.writeBytes(
            journal.journalFile.readBytes().also {
                it[6] = 0
                it[7] = 0
            }
        )
    }

    private suspend fun TestScope.readHeights() = checkNotNull(journal().loadSession()).points.map {
        it.elevationMeters
    }

    @Test
    fun itReadsAboveSeaLevelHoweverOftenAndNothingIsWritten() = runTest {
        leaveEarlierSession()
        val onDisk = journal().journalFile.readBytes()

        repeat(2) { assertThat(readHeights()).containsExactly(480.0, 500.0, null).inOrder() }

        assertThat(journal().journalFile.readBytes()).isEqualTo(onDisk)
    }

    @Test
    fun goneOnWithItHoldsOneKindOfHeight() = runTest {
        leaveEarlierSession()

        val journal = journal()
        journal.reopenForAppending()
        journal.append(point(3, 501.0))
        assertThat(journal.takenPoints()?.map { it.elevationMeters })
            .containsExactly(480.0, 500.0, null, 501.0)
            .inOrder()
        journal.close()

        repeat(2) { assertThat(readHeights()).containsExactly(480.0, 500.0, null, 501.0).inOrder() }
    }

    /** One process died writing a point, and the next while it rewrote the file. */
    @Test
    fun itsTornLastPointIsLeftOutAndTheRestIsWhole() = runTest {
        leaveEarlierSession()
        val file = journal().journalFile
        file.writeBytes(file.readBytes() + ByteArray(20) { 7 })
        File(tempFolder.root, "${TrackJournal.JOURNAL_FILE_NAME}.tmp").writeBytes(file.readBytes().copyOf(100))

        val journal = journal()
        journal.reopenForAppending()
        journal.append(point(3, 501.0))
        journal.close()

        val points = checkNotNull(journal().loadSession()).points
        assertThat(points.map { it.elevationMeters }).containsExactly(480.0, 500.0, null, 501.0).inOrder()
        assertThat(points.last().hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun withNoRoomToRewriteItItStaysAsItWasUntilThereIs() = runTest {
        leaveEarlierSession()
        val onDisk = journal().journalFile.readBytes()
        val inTheWay = File(tempFolder.root, "${TrackJournal.JOURNAL_FILE_NAME}.tmp").apply { check(mkdirs()) }

        val refused = runCatching { journal().reopenForAppending() }.exceptionOrNull()

        assertThat(refused).isInstanceOf(TrackJournalException.Io::class.java)
        assertThat(journal().journalFile.readBytes()).isEqualTo(onDisk)
        check(inTheWay.delete())
        journal().reopenForAppending()
        assertThat(readHeights()).containsExactly(480.0, 500.0, null).inOrder()
    }

    @Test
    fun withoutAMapOfSeaLevelEveryPointIsKeptWithoutItsHeight() = runTest {
        leaveEarlierSession()
        geoid.fails = true

        val journal = journal()
        journal.reopenForAppending()
        journal.append(point(3, 501.0))
        journal.close()

        assertThat(readHeights()).containsExactly(480.0, null, null, 501.0).inOrder()
    }

    private fun point(step: Int, elevation: Double?) = RecordingPoint(
        latitude = 47.7 + step * 0.001,
        longitude = 12.8,
        timestampEpochMillis = clock.nowEpochMillis() + step * 10_000L,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = elevation
    )
}
