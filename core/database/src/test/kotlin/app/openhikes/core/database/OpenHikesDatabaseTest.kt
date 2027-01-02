package app.openhikes.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenHikesDatabaseTest {
    private lateinit var database: OpenHikesDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertsQueriesUpdatesAndCascadeDeletesHikeRouteAndTrailPoints() = runTest {
        val hikeDao = database.hikeDao()
        val trailPointDao = database.trailPointDao()
        val route = listOf(RouteCoordinate(47.71, 12.83), RouteCoordinate(47.72, 12.84))

        hikeDao.insertHikeWithRoute(
            hike = sampleHikeEntity(id = "h1", title = "Thumsee", routePointCount = route.size),
            routeChunks = RouteBlobCodec.encodeChunked(route).mapIndexed { index, chunk ->
                HikeRouteChunkEntity("h1", index, chunk)
            }
        )
        trailPointDao.insertAll(
            listOf(
                TrailPointEntity(
                    id = "w1",
                    hikeId = "h1",
                    latitude = 47.71,
                    longitude = 12.83,
                    elevationMeters = 530.0,
                    name = "Start",
                    symbol = null,
                    note = "",
                    sortOrder = 0
                )
            )
        )

        hikeDao.updateCustomName("h1", "Renamed Lake")
        hikeDao.updateRouteStyle("h1", "#D85A17", "#FFFFFFFF", 6.0, RouteLinePattern.DASHED.id)

        val updated = hikeDao.getHikeById("h1")!!
        assertThat(updated.customName).isEqualTo("Renamed Lake")
        assertThat(updated.tintHex).isEqualTo("#D85A17")
        assertThat(updated.routeLinePatternId).isEqualTo(RouteLinePattern.DASHED.id)

        val stored = hikeDao.getRouteChunksOf(listOf("h1", "missing"))
        assertThat(RouteBlobCodec.decodeChunks(stored.map { it.chunkBlob })).isEqualTo(route)
        hikeDao.observeMapRouteLooks().test {
            val look = awaitItem().single()
            assertThat(look.tintHex).isEqualTo("#D85A17")
            assertThat(look.routeBytes).isEqualTo(stored.sumOf { it.chunkBlob.size })
            cancelAndIgnoreRemainingEvents()
        }

        hikeDao.deleteHikeById("h1")
        assertThat(hikeDao.getHikeById("h1")).isNull()
        assertThat(hikeDao.observeHikeWithRoute("h1").first()).isNull()
        assertThat(hikeDao.observeMapRouteLooks().first()).isEmpty()
        assertThat(trailPointDao.getByHikeId("h1")).isEmpty()
    }

    @Test
    fun readsLarge80000PointRouteExceedingCursorWindowLimit() = runTest {
        val hikeDao = database.hikeDao()
        val route = List(80_000) { idx ->
            RouteCoordinate(
                latitude = 47.0 + idx * 0.00001,
                longitude = 12.8,
                elevationMeters = 500.0 + (idx % 200),
                timestampEpochMillis = 1_767_225_600_000L + idx * 1_000L
            )
        }
        val chunks = RouteBlobCodec.encodeChunked(route).mapIndexed { index, blob ->
            HikeRouteChunkEntity(hikeId = "large", chunkIndex = index, chunkBlob = blob)
        }
        assertThat(chunks.sumOf { it.chunkBlob.size }).isGreaterThan(2 * 1024 * 1024)

        hikeDao.insertHikeWithRoute(
            hike = sampleHikeEntity(id = "large", title = "Long Alpine Traverse", routePointCount = route.size),
            routeChunks = chunks
        )

        assertThat(hikeDao.observeMapRouteLooks().first().single().routeBytes)
            .isEqualTo(chunks.sumOf { it.chunkBlob.size })
        val mapChunkRows = hikeDao.getRouteChunksOf(listOf("large"))
        assertThat(mapChunkRows).hasSize(chunks.size)
        assertThat(RouteBlobCodec.decodeChunks(mapChunkRows.map { it.chunkBlob })).hasSize(80_000)

        val detailRow = hikeDao.observeHikeWithRoute("large").first()!!
        val decodedDetail = RouteBlobCodec.decodeChunks(
            detailRow.routeChunks.sortedBy {
                it.chunkIndex
            }.map { it.chunkBlob }
        )
        assertThat(decodedDetail).isEqualTo(route)
    }

    /** What SQLite groups, it first sorts whole: here that would be every stored route at once. */
    @Test
    fun theLengthsOfTheRoutesAreReadWithoutSortingTheRoutes() = runTest {
        val asked = CopyOnWriteArrayList<String>()
        val watched = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesDatabase::class.java
        ).allowMainThreadQueries().setQueryCallback({ sql, _ -> asked += sql }, { it.run() }).build()
        try {
            watched.hikeDao().observeMapRouteLooks().first()
            val looks = asked.single { "route_bytes" in it }
            val plan = watched.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $looks").use { steps ->
                generateSequence { if (steps.moveToNext()) steps.getString(steps.getColumnIndexOrThrow("detail")) else null }
                    .toList()
            }
            assertThat(plan).isNotEmpty()
            assertThat(plan).doesNotContain("USE TEMP B-TREE FOR GROUP BY")
        } finally {
            watched.close()
        }
    }

    @Test
    fun excludesRecordingDraftsFromLibraryQueriesAndCascadeDeletesWalks() = runTest {
        val hikeDao = database.hikeDao()
        val walkDao = database.hikeWalkDao()

        hikeDao.insertHike(sampleHikeEntity("draft", "Active Draft", 0).copy(isRecording = true))
        assertThat(hikeDao.observeAllHikes().first()).isEmpty()
        assertThat(hikeDao.getRecordingHikeIds()).containsExactly("draft")

        val route = listOf(RouteCoordinate(47.71, 12.83), RouteCoordinate(47.72, 12.84))
        val chunks = RouteBlobCodec.encodeChunked(route).mapIndexed { idx, blob ->
            HikeRouteChunkEntity("draft", idx, blob)
        }
        hikeDao.replaceHikeWithRoute(sampleHikeEntity("draft", "Saved Hike", route.size), chunks)
        walkDao.insert(HikeWalkEntity("walk-1", "draft", 1_000L, 5_000L, 120.0, 4.0))

        assertThat(hikeDao.observeAllHikes().first().map { it.id }).containsExactly("draft")
        assertThat(walkDao.getByHikeId("draft")).hasSize(1)

        hikeDao.deleteHikeById("draft")
        assertThat(walkDao.getByHikeId("draft")).isEmpty()
    }

    private fun sampleHikeEntity(id: String, title: String, routePointCount: Int): HikeEntity = HikeEntity(
        id = id,
        title = title,
        customName = null,
        distanceMeters = 1200.0,
        durationSeconds = 900.0,
        dateEpochMillis = 10_000L,
        tintHex = "#1B7F3B",
        routeWidthDp = 3.0,
        routeLinePatternId = RouteLinePattern.SOLID.id,
        routeBorderHex = "",
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = routePointCount
    )
}
