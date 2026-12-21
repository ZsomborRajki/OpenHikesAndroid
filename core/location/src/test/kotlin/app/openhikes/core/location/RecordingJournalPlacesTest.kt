package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrackJournalMetadata
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingJournalPlacesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun anInterruptedPlaceEditCannotReappearInTheJournalAfterFlushOrRecovery() = runTest {
        val directory = tempFolder.newFolder()
        val clock = TestClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(directory, clock, dispatcher)
        val hikeId = HikeId("d84d3e2f-acf9-4cec-a7ec-131b62046115")
        val startedAt = clock.now().toEpochMilli()
        journal.start(hikeId.value, startedAt)
        val waypoint = GpxWaypoint(GeoCoordinate(47.7, 12.8), name = "Ridge")
        assertThat(journal.replace(hikeId, listOf(waypoint)).getOrThrow()).isTrue()
        assertThat(checkNotNull(journal.loadSession()).sharePlaces).containsExactly(waypoint)

        journal.replace(hikeId, null).getOrThrow()
        // The process ends after invalidation and before republishing the places.
        journal.finish(startedAt + 1_000L)
        val recoveredJournal = TrackJournal(directory, clock, dispatcher)
        assertThat(checkNotNull(recoveredJournal.loadSession()).sharePlaces).isNull()
    }

    @Test
    fun onlyACompleteBoundedSnapshotForThisSessionIsReadable() {
        val directory = tempFolder.newFolder()
        val places = RecordingJournalPlaces(directory)
        val waypoint = GpxWaypoint(GeoCoordinate(47.7, 12.8), name = "Ridge")
        val owner = TrackJournalMetadata("session", startedAtEpochMillis = 1L, lastUpdatedAtEpochMillis = 1L)
        places.write(owner, listOf(waypoint))
        assertThat(places.read(owner.copy(sessionId = "other"))).isNull()
        assertThat(places.read(owner.copy(startedAtEpochMillis = 2L))).isNull()
        places.clear()
        places.write(owner, List(GpxImportLimits.STANDARD_MAX_PLACES + 1) { waypoint })
        assertThat(places.read(owner)).isNull()
        File(directory, RecordingJournalPlaces.FILE_NAME).writeText("{ broken")
        assertThat(places.read(owner)).isNull()
    }

    @Test
    fun aBlockedWaypointCopyCannotPreventRecordingOrExposeAnEarlierSessionsPlaces() = runTest {
        val directory = tempFolder.newFolder()
        val clock = TestClock()
        val journal = TrackJournal(directory, clock, StandardTestDispatcher(testScheduler))
        val hikeId = HikeId("d84d3e2f-acf9-4cec-a7ec-131b62046115")
        val startedAt = clock.now().toEpochMilli()
        journal.start(hikeId.value, startedAt)
        val waypoint = GpxWaypoint(GeoCoordinate(47.7, 12.8), name = "Earlier hike")
        journal.replace(hikeId, listOf(waypoint)).getOrThrow()
        blockWaypointScratch(directory)
        journal.markSaved(hikeId.value)

        journal.start(hikeId.value, startedAt + 1_000L)
        val session = checkNotNull(journal.loadSession())
        assertThat(session.metadata.startedAtEpochMillis).isEqualTo(startedAt + 1_000L)
        assertThat(session.sharePlaces).isNull()
        journal.finish(startedAt + 2_000L)
    }

    @Test
    fun aWaypointCleanupFailureDoesNotKeepTheTrackOrUndoTheDiscard() = runTest {
        val directory = tempFolder.newFolder()
        val clock = TestClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val journal = TrackJournal(directory, clock, dispatcher)
        val hikeId = HikeId("d84d3e2f-acf9-4cec-a7ec-131b62046115")
        val startedAt = clock.now().toEpochMilli()
        journal.start(hikeId.value, startedAt)
        val waypoint = GpxWaypoint(GeoCoordinate(47.7, 12.8), name = "Ridge")
        journal.replace(hikeId, listOf(waypoint)).getOrThrow()
        journal.finish(startedAt + 1_000L)
        val blocked = blockWaypointScratch(directory)

        val failedDiscard = runCatching { journal.discard() }
        assertThat(failedDiscard.exceptionOrNull()).isInstanceOf(TrackJournalException.Io::class.java)
        val recoveredJournal = TrackJournal(directory, clock, dispatcher)
        assertThat(recoveredJournal.journalFile.exists()).isFalse()
        assertThat(recoveredJournal.holdsUnsavedSession()).isFalse()
        val remnant = checkNotNull(recoveredJournal.loadSession())
        assertThat(remnant.metadata.discardedAtEpochMillis).isNotNull()
        assertThat(remnant.points).isEmpty()
        assertThat(remnant.sharePlaces).isNull()

        check(blocked.deleteRecursively())
        recoveredJournal.discard()
        assertThat(directory.listFiles().orEmpty().toList()).isEmpty()
    }

    private fun blockWaypointScratch(directory: File): File =
        File(directory, "${RecordingJournalPlaces.FILE_NAME}.tmp").apply {
            check(mkdir())
            File(this, "blocker").writeText("block")
        }
}
