package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A drawn trail saved with the places its line passes: each written once, as the hike's own, and
 * a second save of the same drawing making a second hike with its own copies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DrawnTrailPlacesTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    private val route = listOf(
        RouteCoordinate(47.7180, 12.8300),
        RouteCoordinate(47.7220, 12.8300)
    )
    private val unassigned = HikeId("unassigned")
    private val hut = TrailPoint(
        id = "found-hut",
        hikeId = unassigned,
        coordinate = GeoCoordinate(47.7200, 12.8301),
        name = "Lakeshore Hut",
        symbol = TrailPlaceSymbol.SHELTER.rawValue,
        osm = TrailPlaceOsm(elementType = "node", elementId = 9_100_003L)
    )
    private val sameHutAgain = hut.copy(id = "stand-in-hut", name = "")
    private val spring = TrailPoint(
        id = "found-spring",
        hikeId = unassigned,
        coordinate = GeoCoordinate(47.7210, 12.8300),
        name = "",
        symbol = TrailPlaceSymbol.WATER.rawValue
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun placesTheLinePassesAreKeptOnceAsTheHikesOwn() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))

        val saved = repo.saveDrawnTrail(
            title = "Thumsee",
            distanceMeters = 450.0,
            route = route,
            madeOnEpochMillis = MADE_ON,
            places = listOf(hut, sameHutAgain, spring)
        ).getOrThrow()

        val places = requireNotNull(repo.observeHike(saved.id).first()).places
        assertThat(places.map { it.name }).containsExactly("Lakeshore Hut", "").inOrder()
        assertThat(places.all { it.hikeId == saved.id }).isTrue()
        assertThat(places.first().id).isEqualTo("${saved.id.value}:osm-node-9100003")
        assertThat(places.first().osm?.elementKey).isEqualTo(hut.osm?.elementKey)
        assertThat(places.map { it.symbolKind }).containsExactly(TrailPlaceSymbol.SHELTER, TrailPlaceSymbol.WATER)
            .inOrder()

        // Saved again, the drawing makes another hike with its own copies; neither loses its places.
        val again = repo.saveDrawnTrail("Thumsee", 450.0, route, MADE_ON, places = listOf(hut, spring)).getOrThrow()
        assertThat(requireNotNull(repo.observeHike(again.id).first()).places).hasSize(2)
        assertThat(requireNotNull(repo.observeHike(saved.id).first()).places).hasSize(2)
    }

    @Test
    fun aTrailSavedWithoutPlacesHasNone() = runTest {
        val repo = createRepository(UnconfinedTestDispatcher(testScheduler))

        val saved = repo.saveDrawnTrail("Thumsee", 450.0, route, MADE_ON).getOrThrow()

        assertThat(requireNotNull(repo.observeHike(saved.id).first()).places).isEmpty()
    }

    private fun createRepository(dispatcher: CoroutineDispatcher): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (_, photoStore) = createTestPhotoStore(dispatcher, context)
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = portableDb.hikeDao(),
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localDb.hikeLocalStateDao(),
            photoStore = photoStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = TestPhotoFileIo(),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
            },
            gpxFileSink = object : GpxFileSink {
                override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = null
            },
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            clock = TestClock(Instant.parse("2026-06-01T12:00:00Z")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
    }

    private companion object {
        const val MADE_ON = 1_760_000_000_000L
    }
}
