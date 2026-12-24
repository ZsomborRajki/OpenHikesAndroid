package app.openhikes.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeElevationFill
import app.openhikes.core.model.LibraryHikeFacts
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A GPX file holding several tracks becomes one hike per chosen track, all of them in one
 * transaction, through the same bounded import a one-track file takes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GpxImportStoreTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
        portableDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesDatabase::class.java
        ).allowMainThreadQueries().build()
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun keepsTwoOfThreeTracksAsHikesEachWithThePlacesAlongIt() = runTest {
        val asked = mutableListOf<GpxTrackChoiceQuestion>()
        val chooser = GpxTrackChooser { question ->
            asked += question
            setOf(2, 0)
        }

        val result = createStore().importFile(TestFixtures.thumseeThreeDaysGpxBytes(), THREE_DAYS_FILE, chooser)

        val question = asked.single()
        assertThat(question.tracks.map { it.title })
            .containsExactly(TestFixtures.THUMSEE_DAY_ONE_TITLE, DAY_TWO_TITLE, TestFixtures.THUMSEE_DAY_THREE_TITLE)
            .inOrder()
        assertThat(question.waypointsOffTrack).isEqualTo(1)

        val success = result as GpxImportResult.Success
        assertThat(success.importedHikes.map { it.displayTitle })
            .containsExactly(TestFixtures.THUMSEE_DAY_ONE_TITLE, TestFixtures.THUMSEE_DAY_THREE_TITLE)
            .inOrder()
        assertThat(success.offeredTrackCount).isEqualTo(3)
        assertThat(success.waypointsOffTrack).isEqualTo(1)
        assertThat(success.placesPastLimit).isEqualTo(0)

        val stored = portableDb.hikeDao().observeAllHikes().first()
        assertThat(stored.map { it.title })
            .containsExactly(TestFixtures.THUMSEE_DAY_ONE_TITLE, TestFixtures.THUMSEE_DAY_THREE_TITLE)
        val placesByTitle = stored.associate { hike ->
            hike.title to portableDb.trailPointDao().getByHikeId(hike.id).map { it.name }
        }
        assertThat(placesByTitle[TestFixtures.THUMSEE_DAY_ONE_TITLE]).containsExactly("Boathouse")
        assertThat(placesByTitle[TestFixtures.THUMSEE_DAY_THREE_TITLE]).containsExactly("Spring")
        assertThat(stored.map { localDb.hikeLocalStateDao().getByHikeId(it.id) }).doesNotContain(null)
    }

    @Test
    fun anUnnamedTrackIsNamedForTheFileAndItsPlaceInIt() = runTest {
        val result = createStore().importFile(
            TestFixtures.thumseeThreeDaysGpxBytes(),
            THREE_DAYS_FILE,
            GpxTrackChooser { setOf(1) }
        ) as GpxImportResult.Success

        assertThat(result.importedHikes.map { it.displayTitle }).containsExactly(DAY_TWO_TITLE)
    }

    @Test
    fun choosingNoTrackImportsNothing() = runTest {
        val result = createStore().importFile(
            TestFixtures.thumseeThreeDaysGpxBytes(),
            THREE_DAYS_FILE,
            GpxTrackChooser { emptySet() }
        ) as GpxImportResult.Success

        assertThat(result.importedHikes).isEmpty()
        assertThat(result.offeredTrackCount).isEqualTo(3)
        assertThat(result.waypointsOffTrack).isEqualTo(0)
        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(0)
    }

    @Test
    fun aOneTrackFileIsNeverAskedAboutAndImportsAsItAlwaysHas() = runTest {
        var wasAsked = false
        val result = createStore().importFile(
            TestFixtures.thumseeLoopFastGpxBytes(),
            "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx",
            GpxTrackChooser {
                wasAsked = true
                emptySet()
            }
        ) as GpxImportResult.Success

        assertThat(wasAsked).isFalse()
        assertThat(result.importedHikes.map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(result.offeredTrackCount).isEqualTo(1)
    }

    @Test
    fun standaloneImportClearsZerosPerTrackBeforeStoringAndExporting() = runTest {
        val gpx = """
            <gpx version="1.1" creator="Logger">
              <trk><name>Missing heights</name>
                <trkseg>
                  <trkpt lat="47.60" lon="12.80"><ele>0</ele><time>2026-06-01T10:00:00Z</time></trkpt>
                  <trkpt lat="47.61" lon="12.81"/>
                </trkseg>
                <trkseg>
                  <trkpt lat="47.62" lon="12.82"><ele>-0</ele></trkpt>
                  <trkpt lat="47.63" lon="12.83"><ele>0</ele><time>2026-06-01T10:10:00Z</time></trkpt>
                </trkseg>
              </trk>
              <trk><name>Coast</name>
                <trkseg><trkpt lat="47.80" lon="12.80"><ele>0</ele></trkpt>
                  <trkpt lat="47.81" lon="12.81"/></trkseg>
                <trkseg><trkpt lat="47.82" lon="12.82"><ele>-1.5</ele></trkpt>
                  <trkpt lat="47.83" lon="12.83"><ele>0</ele></trkpt></trkseg>
              </trk>
            </gpx>
        """.trimIndent().encodeToByteArray()
        val result = createStore().importFile(gpx, "coast.gpx", GpxTrackChooser.EveryTrack)
        assertThat(result).isInstanceOf(GpxImportResult.Success::class.java)

        val dao = portableDb.hikeDao()
        val hikes = dao.observeAllHikes().first().associate { row ->
            row.title to row.toDomain(dao.getRouteChunks(row.id), emptyList())
        }
        val missing = hikes.getValue("Missing heights")
        val coast = hikes.getValue("Coast")
        assertThat(missing.route).hasSize(4)
        assertThat(missing.route.map { it.elevationMeters }).containsExactly(null, null, null, null)
        assertThat(missing.route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(HikeElevationFill.canFill(missing)).isTrue()
        val exported = GpxExporter.exportXml(missing)
        assertThat(exported).doesNotContain("<ele>")
        assertThat(exported).contains("<time>2026-06-01T10:00:00Z</time>")
        assertThat(coast.route.map { it.elevationMeters }).containsExactly(0.0, null, -1.5, 0.0).inOrder()
        assertThat(HikeElevationFill.canFill(coast)).isFalse()
    }

    @Test
    fun aOneTrackFileKeepsTheCappedPlacesAndPhotoMarkersAndCountsEachLeftOutOnce() = runTest {
        val store = createStore()

        val atTheCaps = store.importFile(
            CrowdedTrailFixture.gpxBytes(placeCount = 200, photoMarkerCount = 200),
            CROWDED_FILE,
            GpxTrackChooser.EveryTrack
        ) as GpxImportResult.Success
        val overBoth = store.importFile(
            CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 201),
            CROWDED_FILE,
            GpxTrackChooser.EveryTrack
        ) as GpxImportResult.Success

        assertThat(atTheCaps.placesPastLimit to atTheCaps.photoMarkersPastLimit).isEqualTo(0 to 0)
        assertThat(overBoth.placesPastLimit to overBoth.photoMarkersPastLimit).isEqualTo(1 to 1)
        assertThat(overBoth.waypointsOffTrack).isEqualTo(0)
        assertThat(overBoth.photosLeftOut).isEqualTo(0)
        // The route and the first places and photo markers are kept; the cap is policy, not a fault.
        val kept = overBoth.importedHikes.single().id.value
        assertThat(portableDb.trailPointDao().getByHikeId(kept)).hasSize(200)
        assertThat(portableDb.hikePhotoDao().getByHikeId(kept)).hasSize(200)
        assertThat(portableDb.trailPointDao().getByHikeId(kept).last().name).isEqualTo("Place 200")
    }

    @Test
    fun aHikeIsDatedByItsWalkAsTotalsCountItAndAPlaceholderTimeCostsNoPoint() = runTest {
        val walkedAt = Instant.parse("2025-12-31T10:00:00Z").toEpochMilli()
        val gpx = """
            <gpx version="1.1" creator="Logger">
              <metadata><time>2026-06-10T09:00:00Z</time></metadata>
              <wpt lat="47.605" lon="12.805"><time>1970-01-01T00:00:00Z</time><sym>Photo</sym></wpt>
              <trk><name>Year end</name><trkseg>
                <trkpt lat="47.60" lon="12.80"><time>1970-01-01T00:00:00Z</time></trkpt>
                <trkpt lat="47.61" lon="12.81"><time>2025-12-31T10:00:00Z</time></trkpt>
                <trkpt lat="47.62" lon="12.82"><time>2025-12-31T11:00:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val result = createStore().importFile(gpx, "year-end.gpx", GpxTrackChooser.EveryTrack)

        val summary = (result as GpxImportResult.Success).importedHikes.single()
        assertThat(summary.dateEpochMillis).isEqualTo(walkedAt)
        assertThat(summary.durationSeconds).isEqualTo(3_600.0)
        val dao = portableDb.hikeDao()
        val hike = dao.observeAllHikes().first().single().let { it.toDomain(dao.getRouteChunks(it.id), emptyList()) }
        assertThat(hike.route).hasSize(3)
        val counted = LibraryHikeFacts.of(
            hikeId = hike.id,
            title = hike.title,
            dateEpochMillis = hike.dateEpochMillis,
            distanceMeters = hike.distanceMeters,
            isFromCommunity = false,
            route = hike.route
        )
        assertThat(counted.clockStartEpochMillis).isEqualTo(hike.dateEpochMillis)
        // Where the photo was taken is still known; when is not, so it takes the hike's date.
        assertThat(portableDb.hikePhotoDao().getByHikeId(hike.id.value).single().capturedAtEpochMillis)
            .isEqualTo(walkedAt)
    }

    /** GPX 1.0 has no `<metadata>`: the file's name and time are children of its root. */
    @Test
    fun aGpx10RouteTakesItsNameAndDateFromTheFileAndNotFromTheImport() = runTest {
        val gpx = """
            <gpx version="1.0" creator="GPSBabel" xmlns="http://www.topografix.com/GPX/1/0">
              <name>Lake loop</name>
              <time>2009-05-01T08:00:00Z</time>
              <rte><rtept lat="47.60" lon="12.80"/><rtept lat="47.61" lon="12.81"/></rte>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val result = createStore().importFile(gpx, "export-17.gpx", GpxTrackChooser.EveryTrack)

        val summary = (result as GpxImportResult.Success).importedHikes.single()
        assertThat(summary.title).isEqualTo("Lake loop")
        assertThat(summary.dateEpochMillis).isEqualTo(Instant.parse("2009-05-01T08:00:00Z").toEpochMilli())
    }

    @Test
    fun aTimeStillToComeByTheInjectedClockIsReadAsMissing() = runTest {
        val clock = TestClock()
        val tooFarAhead = clock.now().plus(Duration.ofDays(2))
        val gpx = """
            <gpx version="1.1" creator="Logger">
              <metadata><time>$tooFarAhead</time></metadata>
              <trk><name>Ahead</name><trkseg>
                <trkpt lat="47.60" lon="12.80"><time>$tooFarAhead</time></trkpt>
                <trkpt lat="47.61" lon="12.81"><time>${tooFarAhead.plusSeconds(3_600)}</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent().encodeToByteArray()

        val today = createStore(clock).importFile(gpx, "ahead.gpx", GpxTrackChooser.EveryTrack)
        val importedAt = clock.nowEpochMillis()
        clock.advanceBy(Duration.ofDays(3))
        val laterOn = createStore(clock).importFile(gpx, "ahead.gpx", GpxTrackChooser.EveryTrack)

        val undated = (today as GpxImportResult.Success).importedHikes.single()
        assertThat(undated.dateEpochMillis to undated.durationSeconds).isEqualTo(importedAt to null)
        val dated = (laterOn as GpxImportResult.Success).importedHikes.single()
        assertThat(dated.dateEpochMillis to dated.durationSeconds).isEqualTo(tooFarAhead.toEpochMilli() to 3_600.0)
    }

    private fun TestScope.createStore(clock: TestClock = TestClock()): GpxImportStore {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return GpxImportStore(
            titleWords = EnglishHikeTitleWords,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            localStateRepairer = HikeLocalStateRepairer(
                hikeDao = portableDb.hikeDao(),
                hikeLocalStateDao = localDb.hikeLocalStateDao(),
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            ),
            clock = clock,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    private companion object {
        const val THREE_DAYS_FILE = "thumsee-three-days.gpx"
        const val CROWDED_FILE = "crowded.gpx"
        const val DAY_TWO_TITLE = "thumsee-three-days, Track 2"
    }
}
