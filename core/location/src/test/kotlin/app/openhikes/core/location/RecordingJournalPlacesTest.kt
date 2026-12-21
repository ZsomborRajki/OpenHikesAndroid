package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId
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
        places.write("old", listOf(waypoint))
        assertThat(places.read("new")).isNull()
        places.clear()
        places.write("new", List(GpxImportLimits.STANDARD_MAX_PLACES + 1) { waypoint })
        assertThat(places.read("new")).isNull()
        File(directory, RecordingJournalPlaces.FILE_NAME).writeText("{ broken")
        assertThat(places.read("new")).isNull()
    }
}
