package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The map's full route is decoded for the one hike asked for, and only when that hike changed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MapRouteDecodingTest {
    private var database: OpenHikesDatabase? = null

    /** The latitude of the first point of every route decoded, which tells the hikes apart. */
    private val decoded = mutableListOf<Double>()
    private val given = mutableListOf<HikeMapRoute?>()

    /** How often Room has read the hike's rows, which it does after a write to any hike. */
    private var reads = 0

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun oneHikeOfManyIsDecodedAndKeepsItsPause() = runTest {
        follow(library(), hikeId = "hike-2")

        assertThat(decoded).containsExactly(42.0)
        val route = checkNotNull(given.single())
        assertThat(route.hikeId).isEqualTo(HikeId("hike-2"))
        assertThat(route.route).isEqualTo(points(startLatitude = 42.0))
        assertThat(route.route.indices.filter { route.route[it].isPauseBoundary }).containsExactly(PAUSE_AT)
    }

    @Test
    fun aWriteToAnotherHikeDecodesNothing() = runTest {
        val hikeDao = library()
        follow(hikeDao, hikeId = "hike-2")
        val writes = listOf<suspend () -> Unit>(
            { hikeDao.updateCustomName("hike-1", "Renamed") },
            { hikeDao.updateRouteStyle("hike-1", "#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED.id) },
            { hikeDao.replaceHikeWithRoute(hike("hike-1"), chunks("hike-1", startLatitude = 50.0)) },
            { hikeDao.insertHikeWithRoute(hike("hike-9"), chunks("hike-9", startLatitude = 49.0)) },
            { hikeDao.deleteHikeById("hike-3") },
            // Its own name is not on the map either.
            { hikeDao.updateCustomName("hike-2", "Renamed") }
        )

        for (write in writes) {
            val readsBefore = reads
            write()
            runCurrent()
            assertThat(reads).isGreaterThan(readsBefore)
        }

        assertThat(decoded).hasSize(1)
        assertThat(given).hasSize(1)
    }

    @Test
    fun itsOwnNewLookNewRouteAndDeletionArrive() = runTest {
        val hikeDao = library()
        follow(hikeDao, hikeId = "hike-2")

        hikeDao.updateRouteStyle("hike-2", "#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED.id)
        runCurrent()
        assertThat(given.last()?.tintHex).isEqualTo("#D85A17")
        assertThat(given.last()?.routeBorderHex).isEqualTo(RouteBorder.WHITE_HEX)
        assertThat(given.last()?.routeWidthDp).isEqualTo(5.5)
        assertThat(given.last()?.linePattern).isEqualTo(RouteLinePattern.DASHED)

        hikeDao.replaceHikeWithRoute(hike("hike-2"), chunks("hike-2", startLatitude = 60.0))
        runCurrent()
        assertThat(given.last()?.route).isEqualTo(points(startLatitude = 60.0))

        hikeDao.deleteHikeById("hike-2")
        runCurrent()
        assertThat(given).hasSize(4)
        assertThat(given.last()).isNull()
        assertThat(decoded).containsExactly(42.0, 42.0, 60.0).inOrder()
    }

    @Test
    fun aHikeStillBeingRecordedHasNoRouteOnTheMapUntilItIsFinished() = runTest {
        val hikeDao = library()
        val draft = hike("draft").copy(isRecording = true)
        hikeDao.insertHikeWithRoute(draft, chunks("draft", startLatitude = 45.0))
        follow(hikeDao, hikeId = "draft")
        assertThat(given).containsExactly(null)
        assertThat(decoded).isEmpty()

        hikeDao.updateHike(draft.copy(isRecording = false))
        runCurrent()

        assertThat(given.last()?.route).isEqualTo(points(startLatitude = 45.0))
    }

    private fun TestScope.follow(hikeDao: HikeDao, hikeId: String) {
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) {
            hikeDao.observeMapRouteChunks(hikeId)
                .onEach { reads++ }
                .toMapRoute(::countedDecoding)
                .collect(given::add)
        }
        runCurrent()
    }

    private fun countedDecoding(chunks: List<ByteArray>): List<RouteCoordinate> =
        RouteBlobCodec.decodeChunksOrEmpty(chunks).also { decoded += it.first().latitude }

    /** A library of three hikes. */
    private suspend fun TestScope.library(): HikeDao {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val library = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
            .build()
        database = library
        (1..3).forEach { number ->
            library.hikeDao().insertHikeWithRoute(
                hike("hike-$number"),
                chunks("hike-$number", startLatitude = 40.0 + number)
            )
        }
        return library.hikeDao()
    }

    private fun hike(id: String) = HikeEntity(
        id = id,
        title = "Hike",
        customName = null,
        distanceMeters = 2_000.0,
        durationSeconds = null,
        dateEpochMillis = 1_780_000_000_000L,
        tintHex = RouteTint.DEFAULT_HEX,
        routeWidthDp = 4.0,
        routeLinePatternId = RouteLinePattern.Default.id,
        routeBorderHex = RouteBorder.NONE_HEX,
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = ROUTE_POINTS
    )

    /** In several chunks, as a long route is stored. */
    private fun chunks(id: String, startLatitude: Double): List<HikeRouteChunkEntity> =
        RouteBlobCodec.encodeChunked(points(startLatitude), maxChunkBytes = 300).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = id, chunkIndex = index, chunkBlob = blob)
        }

    private fun points(startLatitude: Double) = List(ROUTE_POINTS) { index ->
        RouteCoordinate(
            latitude = startLatitude + index * 0.001,
            longitude = 11.0,
            boundary = RouteBoundary.PAUSED.takeIf { index == PAUSE_AT }
        )
    }

    private companion object {
        const val ROUTE_POINTS = 21
        const val PAUSE_AT = 13
    }
}
