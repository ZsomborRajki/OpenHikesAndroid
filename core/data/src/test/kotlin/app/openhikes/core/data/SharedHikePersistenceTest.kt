package app.openhikes.core.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A hike someone shared by link, kept in the library: its pauses still pauses, its places and
 * the sender's duration kept, no time of day made up for its line, and a second keep of the same
 * id writing nothing over the first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SharedHikePersistenceTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private val hike: SharedHike =
        (
            SharedHikeDocument.read(
                SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK)
            ) as SharedHikeDocumentRead.Read
            ).hike
    private val date = hike.savedDateEpochMillis(ZoneId.of("Europe/Berlin"))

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
    fun keepsTheLineWithItsPauseTintPlacesAndDurationButNoMadeUpClock() = runTest {
        val saved = requireNotNull(createStore().persistSharedHike(hike, HIKE_ID, date))

        val stored = requireNotNull(portableDb.hikeDao().getHikeById(HIKE_ID))
        assertThat(stored.title).isEqualTo("Thumsee Loop")
        assertThat(stored.tintHex).isEqualTo("#1B7F3B")
        assertThat(stored.dateEpochMillis).isEqualTo(date)
        assertThat(stored.durationSeconds).isWithin(1e-6).of(7800.0)
        assertThat(stored.author).isEqualTo("Anna")
        assertThat(stored.trackDescription).startsWith("Clear water")

        val route = RouteBlobCodec.decodeChunks(portableDb.hikeDao().getRouteChunks(HIKE_ID).map { it.chunkBlob })
        assertThat(route).hasSize(49)
        assertThat(route.indices.filter { route[it].boundary == RouteBoundary.PAUSED }).containsExactly(25)
        // No point has a time, so nothing reads a clock the document never gave: a GPX export
        // writes no <time> on the line, Totals count no outing, and no photo is placed by the hour.
        assertThat(route.none { it.timestampEpochMillis != null }).isTrue()
        assertThat(HikeRouteStatistics.from(stored.distanceMeters, route).durationSeconds).isNull()
        assertThat(saved.durationSeconds).isWithin(1e-6).of(7800.0)
        // The distance leaves out the leg across the pause.
        val bridge = RouteGeometry.distanceMeters(route[24].coordinate, route[25].coordinate)
        val joined = route.zipWithNext { a, b -> RouteGeometry.distanceMeters(a.coordinate, b.coordinate) }.sum()
        assertThat(stored.distanceMeters).isWithin(1e-6).of(joined - bridge)
        assertThat(saved.distanceMeters).isEqualTo(stored.distanceMeters)

        val places = portableDb.trailPointDao().getByHikeId(HIKE_ID)
        assertThat(places.map { it.name }).containsExactly("Bench", "Parking by the Lake").inOrder()
        assertThat(places.map { it.symbol })
            .containsExactly(TrailPlaceSymbol.VIEWPOINT.rawValue, TrailPlaceSymbol.PARKING.rawValue).inOrder()
        assertThat(places.map { it.note }).containsExactly("", "Free before nine.").inOrder()
        assertThat(localDb.hikeLocalStateDao().getByHikeId(HIKE_ID)).isNotNull()
    }

    @Test
    fun aSecondKeepOfTheSameIdWritesNothing() = runTest {
        val store = createStore()
        requireNotNull(store.persistSharedHike(hike, HIKE_ID, date))
        val renamed = hike.copy(title = "Something Else", places = emptyList())

        assertThat(store.persistSharedHike(renamed, HIKE_ID, date)).isNull()

        assertThat(portableDb.hikeDao().getHikeCount()).isEqualTo(1)
        assertThat(portableDb.hikeDao().getHikeById(HIKE_ID)?.title).isEqualTo("Thumsee Loop")
        assertThat(portableDb.trailPointDao().getByHikeId(HIKE_ID)).hasSize(2)
    }

    @Test
    fun keepingASharedHikeAgainAfterDeletionOnlyReopensTheInsertedRoute() = runTest {
        val repo = createTestLibrary(portableDb, localDb, TestClock(), UnconfinedTestDispatcher(testScheduler))
        val id = HikeId(HIKE_ID)
        val old = TrailWalkRecord.routeRevision(hike.route)
        val changed = hike.copy(route = hike.route.reversed())
        val latest = TrailWalkRecord.routeRevision(changed.route)
        requireNotNull(repo.saveSharedHike(hike, id, date).getOrThrow())
        repo.deleteHike(id).getOrThrow()
        assertThat(repo.isRouteSuperseded(id, old)).isTrue()
        requireNotNull(repo.saveSharedHike(changed, id, date).getOrThrow())
        assertThat(repo.saveSharedHike(hike, id, date).getOrThrow()).isNull()
        assertThat(repo.isRouteSuperseded(id, latest)).isFalse()
        assertThat(repo.isRouteSuperseded(id, old)).isTrue()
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
        const val HIKE_ID = "7f1d1a5e-0000-3000-8000-000000000001"
    }
}
