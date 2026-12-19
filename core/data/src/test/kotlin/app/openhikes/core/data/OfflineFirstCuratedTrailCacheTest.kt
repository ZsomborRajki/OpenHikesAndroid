package app.openhikes.core.data

import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.network.OverpassCuratedTrailDataSource
import app.openhikes.core.network.TrailCellDataSource
import app.openhikes.core.network.TrailCellsBatchAnswer
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFirstCuratedTrailCacheTest {
    @Test
    fun manyAreaPagesBoundRetainedTrailsAndGeometry() = runTest {
        var nextId = 1L
        val overpass = FakeOverpassSource(
            queryHandler = { _, limit ->
                val page = List(limit) {
                    val id = nextId++
                    syntheticTrail(id = id, title = "Trail $id", pointCount = 400)
                }
                CuratedTrailOutcome.Trails(page, isComplete = true)
            }
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = EmptyDownloadedTrailCells,
            trailCellDataSource = UncoveredTrailCellDataSource,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        repeat(40) { pageIndex ->
            val area = CommunitySearchArea(
                center = GeoCoordinate(47.0 + pageIndex * 0.25, 11.0 + pageIndex * 0.25),
                radiusMeters = 15_000.0
            )
            val outcome = source.trails(area, limit = 25)
            assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        }
        // Ask for an invalid area to clear the active page snapshot.
        val cleared = source.trails(
            area = CommunitySearchArea(center = GeoCoordinate(47.0, 11.0), radiusMeters = 0.0),
            limit = 25
        )
        assertThat(cleared).isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE))

        val retained = (1L..1_000L).mapNotNull { id -> source.trail(id).trailOrNull }
        val retainedPoints = retained.sumOf { it.route.size }
        val retainedWeight = retained.sumOf(OfflineFirstCuratedTrailSource::cacheWeight)

        assertThat(retained.map { it.relationId }).doesNotContain(1L)
        assertThat(retained.map { it.relationId }).contains(1_000L)
        assertThat(retained.size).isAtMost(MAX_ENTRY_COUNT)
        assertThat(retainedPoints).isGreaterThan(0)
        assertThat(retainedPoints).isAtMost(OfflineFirstCuratedTrailSource.MAX_CACHED_TRAIL_WEIGHT)
        assertThat(retainedWeight).isAtMost(OfflineFirstCuratedTrailSource.MAX_CACHED_TRAIL_WEIGHT)
    }

    @Test
    fun manyTitleQueriesBoundCacheAndPreserveLastAreaFallbackOffline() = runTest {
        val activeCenter = GeoCoordinate(47.5, 12.5)
        val activeArea = CommunitySearchArea(center = activeCenter, radiusMeters = 15_000.0)
        val activeTrail = syntheticTrail(id = 1L, title = "Active Valley Trail", pointCount = 400)
        val overpass = FakeOverpassSource(
            queryHandler = { _, _ -> CuratedTrailOutcome.Trails(listOf(activeTrail), isComplete = true) },
            fetchHandler = { CuratedTrailLookup.Failed(CuratedTrailOutage.OFFLINE) }
        )
        val titleCells = MutableTrailCellDataSource(uncovered = true)
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = EmptyDownloadedTrailCells,
            trailCellDataSource = titleCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val initial = source.trails(activeArea, limit = 25)
        assertThat(initial).isInstanceOf(CuratedTrailOutcome.Trails::class.java)

        // Issue many title queries that populate far more trails than the LRU budget holds.
        titleCells.uncovered = false
        val titleIds = mutableListOf<Long>()
        var nextTitleId = 10_000L
        repeat(15) { batch ->
            val batchCenter = GeoCoordinate(46.0 + batch * 0.25, 10.0)
            val batchCell = TrailCellGrid.cellContaining(batchCenter)
            val relations = List(10) {
                val id = nextTitleId++
                titleIds.add(id)
                rawRelation(id = id, name = "Alpine Match $batch $id", center = batchCenter, pointCount = 400)
            }
            titleCells.cellsByKey = mapOf(batchCell to TrailCellFile.fromRaw(relations))
            val answer = source.trailsMatching(
                query = "Alpine Match $batch",
                area = CommunitySearchArea(center = batchCenter, radiusMeters = 2_500.0),
                limit = 10
            )
            assertThat(answer.trails).hasSize(10)
        }

        // Local name-search fallback uses lastAreaTrails with no extra cell or Overpass requests.
        val cellCallsBeforeLocal = titleCells.readCellsCalls
        val localMatch = source.trailsMatching(query = "Active Valley", area = null, limit = 5)
        assertThat(localMatch.trails.map { it.relationId }).containsExactly(activeTrail.relationId)
        assertThat(titleCells.readCellsCalls).isEqualTo(cellCallsBeforeLocal)

        // Active page result still opens offline even after title queries evicted it from the LRU.
        val openedActive = source.trail(activeTrail.relationId)
        assertThat(openedActive).isEqualTo(CuratedTrailLookup.Found(activeTrail))
        assertThat(overpass.fetchCalls).isEqualTo(0)

        // Clearing the active page leaves only bounded title entries in the LRU.
        source.trails(CommunitySearchArea(activeCenter, radiusMeters = 0.0), limit = 25)
        overpass.fetchHandler = { CuratedTrailLookup.NotFound }
        val retainedTitleTrails = titleIds.mapNotNull { id -> source.trail(id).trailOrNull }
        assertThat(retainedTitleTrails.size).isAtMost(MAX_ENTRY_COUNT)
        assertThat(retainedTitleTrails.sumOf { it.route.size })
            .isAtMost(OfflineFirstCuratedTrailSource.MAX_CACHED_TRAIL_WEIGHT)
    }

    @Test
    fun hotOldEntrySurvivesEvictionAcrossManyPages() = runTest {
        var nextId = 1L
        val overpass = FakeOverpassSource(
            queryHandler = { _, limit ->
                val page = List(limit) {
                    val id = nextId++
                    syntheticTrail(id = id, title = "Trail $id", pointCount = 400)
                }
                CuratedTrailOutcome.Trails(page, isComplete = true)
            }
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = EmptyDownloadedTrailCells,
            trailCellDataSource = UncoveredTrailCellDataSource,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        repeat(40) { pageIndex ->
            val area = CommunitySearchArea(
                center = GeoCoordinate(47.0 + pageIndex * 0.25, 11.0 + pageIndex * 0.25),
                radiusMeters = 15_000.0
            )
            source.trails(area, limit = 25)
            // Keep Trail 1 hot on every page browse.
            assertThat(source.trail(1L).trailOrNull?.relationId).isEqualTo(1L)
        }
        source.trails(CommunitySearchArea(GeoCoordinate(47.0, 11.0), radiusMeters = 0.0), limit = 25)

        assertThat(source.trail(1L).trailOrNull?.relationId).isEqualTo(1L)
        assertThat(overpass.fetchCalls).isEqualTo(0)
        assertThat(source.trail(2L)).isEqualTo(CuratedTrailLookup.NotFound)
        assertThat(overpass.fetchCalls).isEqualTo(1)
    }

    @Test
    fun oversizedRouteDoesNotEvictHotEntriesAndRemainsOpenableWhileActive() = runTest {
        val hotTrails = (1L..5L).map { id -> syntheticTrail(id = id, title = "Hot $id", pointCount = 400) }
        val oversizedTrail = syntheticTrail(
            id = 9_001L,
            title = "Trans-Alpine Epic",
            pointCount = OfflineFirstCuratedTrailSource.MAX_CACHED_TRAIL_POINTS + 500
        )
        val normalTrail = syntheticTrail(id = 9_002L, title = "Short Spur", pointCount = 400)
        var pageCall = 0
        val overpass = FakeOverpassSource(
            queryHandler = { _, _ ->
                pageCall += 1
                val trails = if (pageCall == 1) hotTrails else listOf(oversizedTrail, normalTrail)
                CuratedTrailOutcome.Trails(trails, isComplete = true)
            }
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = EmptyDownloadedTrailCells,
            trailCellDataSource = UncoveredTrailCellDataSource,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        source.trails(CommunitySearchArea(GeoCoordinate(47.0, 11.0), radiusMeters = 15_000.0), limit = 25)
        source.trails(CommunitySearchArea(GeoCoordinate(47.5, 11.5), radiusMeters = 15_000.0), limit = 25)

        // Oversized route is still openable offline while on the active page, and hot entries survived.
        assertThat(source.trail(oversizedTrail.relationId)).isEqualTo(CuratedTrailLookup.Found(oversizedTrail))
        for (hot in hotTrails) {
            assertThat(source.trail(hot.relationId)).isEqualTo(CuratedTrailLookup.Found(hot))
        }
        assertThat(overpass.fetchCalls).isEqualTo(0)

        // Once the active page is cleared, the oversized route is not retained in the LRU.
        source.trails(CommunitySearchArea(GeoCoordinate(47.5, 11.5), radiusMeters = 0.0), limit = 25)
        assertThat(source.trail(oversizedTrail.relationId)).isEqualTo(CuratedTrailLookup.NotFound)
        assertThat(overpass.fetchCalls).isEqualTo(1)
        assertThat(source.trail(normalTrail.relationId)).isEqualTo(CuratedTrailLookup.Found(normalTrail))
        for (hot in hotTrails) {
            assertThat(source.trail(hot.relationId)).isEqualTo(CuratedTrailLookup.Found(hot))
        }
    }

    @Test
    fun evictedIdReloadsThroughFallbackAndRecaches() = runTest {
        var nextId = 1L
        val trailsById = mutableMapOf<Long, CuratedTrail>()
        val overpass = FakeOverpassSource(
            queryHandler = { _, limit ->
                val page = List(limit) {
                    val id = nextId++
                    syntheticTrail(id = id, title = "Trail $id", pointCount = 400).also { trail ->
                        trailsById[id] = trail
                    }
                }
                CuratedTrailOutcome.Trails(page, isComplete = true)
            },
            fetchHandler = { id -> trailsById[id]?.let(CuratedTrailLookup::Found) ?: CuratedTrailLookup.NotFound }
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = EmptyDownloadedTrailCells,
            trailCellDataSource = UncoveredTrailCellDataSource,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        repeat(40) { pageIndex ->
            source.trails(
                area = CommunitySearchArea(
                    center = GeoCoordinate(47.0 + pageIndex * 0.25, 11.0 + pageIndex * 0.25),
                    radiusMeters = 15_000.0
                ),
                limit = 25
            )
        }
        source.trails(CommunitySearchArea(GeoCoordinate(47.0, 11.0), radiusMeters = 0.0), limit = 25)

        val reloaded = source.trail(1L)
        assertThat(reloaded).isEqualTo(CuratedTrailLookup.Found(trailsById.getValue(1L)))
        assertThat(overpass.fetchCalls).isEqualTo(1)

        // Second lookup is served from the LRU without another disk/network read.
        val cachedAgain = source.trail(1L)
        assertThat(cachedAgain).isEqualTo(CuratedTrailLookup.Found(trailsById.getValue(1L)))
        assertThat(overpass.fetchCalls).isEqualTo(1)
    }

    @Test
    fun concurrentPreviewReadsDoNotBlockOnSlowEvictedLookup() = runBlocking {
        val cachedTrail = syntheticTrail(id = 10L, title = "Cached Peak", pointCount = 400)
        val evictedTrail = syntheticTrail(id = 999L, title = "Evicted Ridge", pointCount = 400)
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val overpass = FakeOverpassSource(
            queryHandler = { _, _ -> CuratedTrailOutcome.Trails(listOf(cachedTrail), isComplete = true) },
            fetchHandler = { id ->
                if (id == evictedTrail.relationId) {
                    fetchStarted.complete(Unit)
                    releaseFetch.await()
                    CuratedTrailLookup.Found(evictedTrail)
                } else {
                    CuratedTrailLookup.NotFound
                }
            }
        )
        Executors.newFixedThreadPool(4).asCoroutineDispatcher().use { pool ->
            val source = OfflineFirstCuratedTrailSource(
                downloadedTrailCells = EmptyDownloadedTrailCells,
                trailCellDataSource = UncoveredTrailCellDataSource,
                overpassSource = overpass,
                defaultDispatcher = pool
            )

            source.trails(CommunitySearchArea(GeoCoordinate(47.0, 11.0), radiusMeters = 15_000.0), limit = 25)

            val slowFetch = launch(pool) {
                val lookup = source.trail(evictedTrail.relationId)
                assertThat(lookup).isEqualTo(CuratedTrailLookup.Found(evictedTrail))
            }
            fetchStarted.await()

            // While the evicted fetch is suspended, concurrent preview reads must complete immediately.
            val reads = List(16) {
                async(pool) {
                    repeat(50) {
                        assertThat(source.trail(cachedTrail.relationId))
                            .isEqualTo(CuratedTrailLookup.Found(cachedTrail))
                    }
                }
            }
            reads.awaitAll()

            releaseFetch.complete(Unit)
            slowFetch.join()
            assertThat(source.trail(evictedTrail.relationId)).isEqualTo(CuratedTrailLookup.Found(evictedTrail))
        }
    }

    private fun syntheticTrail(id: Long, title: String, pointCount: Int): CuratedTrail {
        val baseLat = 47.0 + (id % 50) * 0.01
        val baseLon = 11.0 + (id / 50) * 0.01
        val route = List(pointCount) { idx ->
            RouteCoordinate(latitude = baseLat + idx * 0.0001, longitude = baseLon + idx * 0.0001)
        }
        val coords = route.map { it.coordinate }
        return CuratedTrail(
            relationId = id,
            title = title,
            route = route,
            distanceMeters = 5_000.0,
            trailhead = coords.first(),
            bounds = requireNotNull(CuratedTrailBoundingBox.from(coords))
        )
    }

    private fun rawRelation(id: Long, name: String, center: GeoCoordinate, pointCount: Int): RawTrailRelation {
        val coords = List(pointCount) { idx ->
            GeoCoordinate(latitude = center.latitude + idx * 0.00001, longitude = center.longitude + idx * 0.00001)
        }
        return RawTrailRelation(
            relationId = id,
            tags = mapOf("type" to "route", "route" to "hiking", "name" to name),
            ways = listOf(RawTrailWay(role = "", coordinates = coords))
        )
    }

    private object EmptyDownloadedTrailCells : DownloadedTrailCells {
        override suspend fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray> = emptyMap()
    }

    private object UncoveredTrailCellDataSource : TrailCellDataSource {
        override suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile> = emptyMap()

        override suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer = TrailCellsBatchAnswer.Uncovered
    }

    private class MutableTrailCellDataSource(var uncovered: Boolean = false) : TrailCellDataSource {
        var cellsByKey: Map<TrailCell, TrailCellFile> = emptyMap()
        var readCellsCalls: Int = 0

        override suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile> = emptyMap()

        override suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer {
            readCellsCalls += 1
            return if (uncovered) {
                TrailCellsBatchAnswer.Uncovered
            } else {
                TrailCellsBatchAnswer.Complete(
                    cells.associateWith { cell -> cellsByKey[cell] ?: TrailCellFile.EMPTY }
                )
            }
        }
    }

    private class FakeOverpassSource(
        private val queryHandler: suspend (CommunitySearchArea, Int) -> CuratedTrailOutcome = { _, _ ->
            CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
        },
        var fetchHandler: suspend (Long) -> CuratedTrailLookup = { CuratedTrailLookup.NotFound }
    ) : OverpassCuratedTrailDataSource {
        var fetchCalls: Int = 0

        override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome =
            queryHandler(area, limit)

        override suspend fun fetchTrail(relationId: Long): CuratedTrailLookup {
            fetchCalls += 1
            return fetchHandler(relationId)
        }

        override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> = emptyList()

        override suspend fun cacheTrails(trails: List<CuratedTrail>) = Unit
    }

    companion object {
        private const val MAX_ENTRY_COUNT =
            OfflineFirstCuratedTrailSource.MAX_CACHED_TRAIL_WEIGHT / OfflineFirstCuratedTrailSource.TRAIL_BASE_WEIGHT
    }
}
