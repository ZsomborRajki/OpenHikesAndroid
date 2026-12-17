package app.openhikes.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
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

    private fun TestScope.createStore(): GpxImportStore {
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
            clock = TestClock(),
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
