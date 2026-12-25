package app.openhikes.core.data

import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.network.OverpassCuratedTrailDataSource
import app.openhikes.core.network.TrailCellDataSource
import app.openhikes.core.network.TrailCellsBatchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.cellContaining
import app.openhikes.core.testing.fromRaw
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFirstCuratedTrailSourceTest {
    @Test
    fun servesDownloadedOfflineCountryCellsWithoutCallingRemoteOrOverpass() = runTest {
        val center = GeoCoordinate(47.674, 13.019)
        val area = CommunitySearchArea(center = center, radiusMeters = 5_000.0)
        val neededCells = TrailCellGrid.cellsReaching(
            app.openhikes.core.model.CuratedTrailBoundingBox(47.60, 12.90, 47.75, 13.15)
        )
        val sampleBytes = sampleCellBytes()
        val downloaded = FakeDownloadedTrailCells(
            cells = neededCells.associateWith { sampleBytes }
        )
        val remoteCells = FakeTrailCellDataSource(
            nextAnswer = TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE)
        )
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = downloaded,
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val outcome = source.trails(area, limit = 10)
        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val loaded = outcome as CuratedTrailOutcome.Trails
        assertThat(loaded.isComplete).isTrue()
        assertThat(loaded.trails.map { it.relationId }).containsExactly(10_411L)
        assertThat(remoteCells.readCellsCalls).isEqualTo(0)
        assertThat(overpass.queryCalls).isEqualTo(0)
    }

    @Test
    fun fallsBackToOverpassOnlyWithin40KmWhenTrailCellsUncoveredAndRefusesAbove40Km() = runTest {
        val sampleTrail = CommunityTestFixtures.almbachklammTrail()
        val remoteCells = FakeTrailCellDataSource(nextAnswer = TrailCellsBatchAnswer.Uncovered)
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Trails(listOf(sampleTrail), isComplete = true)
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = FakeDownloadedTrailCells(emptyMap()),
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val narrow = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 15_000.0)
        val narrowOutcome = source.trails(narrow, limit = 10)
        assertThat(narrowOutcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        assertThat(overpass.queryCalls).isEqualTo(1)

        val wide = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 55_000.0)
        val wideOutcome = source.trails(wide, limit = 10)
        assertThat(wideOutcome).isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE))
        assertThat(overpass.queryCalls).isEqualTo(1)
    }

    @Test
    fun returnsPartialCoverageWithOutageNoticeWhenSomeCellsAreDownloadedAndNetworkIsOffline() = runTest {
        val center = GeoCoordinate(47.674, 13.019)
        val centerCell = TrailCellGrid.cellContaining(center)
        val area = CommunitySearchArea(center = center, radiusMeters = 30_000.0)
        val downloaded = FakeDownloadedTrailCells(mapOf(centerCell to sampleCellBytes()))
        val remoteCells = FakeTrailCellDataSource(
            nextAnswer = TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE)
        )
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = downloaded,
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val outcome = source.trails(area, limit = 10)
        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val partial = outcome as CuratedTrailOutcome.Trails
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.OFFLINE)
        assertThat(partial.trails).hasSize(1)
    }

    @Test
    fun readsDiskCachedCellsAcrossWideAreaBeforeBreakingOnOfflineNetworkBatch() = runTest {
        val center = GeoCoordinate(47.674, 13.019)
        val centerCell = TrailCellGrid.cellContaining(center)
        val wideArea = CommunitySearchArea(center = center, radiusMeters = 90_000.0)
        val allCells = app.openhikes.core.model.CuratedTrailQuery.searchBoxes(wideArea)
            .flatMap(TrailCellGrid::cellsReaching)
            .distinct()
        assertThat(allCells.indexOf(centerCell)).isAtLeast(OfflineFirstCuratedTrailSource.MAX_CELLS_PER_REQUEST)

        val cachedFile = TrailCellFile.decode(sampleCellBytes())
        val remoteCells = FakeTrailCellDataSource(
            nextAnswer = TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE),
            cachedCells = mapOf(centerCell to cachedFile)
        )
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = FakeDownloadedTrailCells(emptyMap()),
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val outcome = source.trails(wideArea, limit = 25)
        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val partial = outcome as CuratedTrailOutcome.Trails
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.OFFLINE)
        assertThat(partial.trails.map { it.relationId }).containsExactly(10_411L)
    }

    @Test
    fun partialOverpassKeepsDownloadedCoverageMakesListedOnlyFindableByNameAndFetchesFullLineOnOpen() = runTest {
        val center = GeoCoordinate(47.674, 13.019)
        val centerCell = TrailCellGrid.cellContaining(center)
        val area = CommunitySearchArea(center = center, radiusMeters = 25_000.0)
        val listedOnlyDuplicate = CuratedTrail(
            relationId = 10_411L,
            title = "Almbachklamm Trail",
            route = emptyList(),
            distanceMeters = 0.0,
            trailhead = null,
            bounds = app.openhikes.core.model.CuratedTrailBoundingBox(47.668, 13.012, 47.681, 13.025)
        )
        val listedOnlyNew = CuratedTrail(
            relationId = 20_522L,
            title = "Gruenstein Ridge",
            route = emptyList(),
            distanceMeters = 0.0,
            trailhead = null,
            bounds = app.openhikes.core.model.CuratedTrailBoundingBox(47.660, 13.005, 47.672, 13.018)
        )
        val fullGruenstein = CommunityTestFixtures.gruensteinTrail().copy(relationId = 20_522L)
        val downloaded = FakeDownloadedTrailCells(mapOf(centerCell to sampleCellBytes()))
        val remoteCells = FakeTrailCellDataSource(nextAnswer = TrailCellsBatchAnswer.Uncovered)
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnlyDuplicate, listedOnlyNew),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailById = mapOf(20_522L to CuratedTrailLookup.Found(fullGruenstein))
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = downloaded,
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val outcome = source.trails(area, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(outcome.isComplete).isFalse()
        assertThat(outcome.outage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(outcome.trails.map { it.relationId }).containsExactly(10_411L, 20_522L)
        assertThat(outcome.trails.first { it.relationId == 10_411L }.hasRoute).isTrue()
        assertThat(outcome.trails.first { it.relationId == 20_522L }.hasRoute).isFalse()

        val nameMatches = source.trailsMatching(query = "gruenstein", area = null, limit = 5)
        assertThat(nameMatches.trails.map { it.relationId }).containsExactly(20_522L)

        val opened = source.trail(20_522L)
        assertThat(overpass.fetchTrailCalls).isEqualTo(1)
        assertThat(opened.trailOrNull?.hasRoute).isTrue()
    }

    @Test
    fun supersededAreaSearchDoesNotOverwriteRememberedListings() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stale = CuratedTrail(
            relationId = 1L,
            title = "Stale Valley Path",
            route = emptyList(),
            distanceMeters = 0.0,
            trailhead = null,
            bounds = app.openhikes.core.model.CuratedTrailBoundingBox(47.668, 13.012, 47.681, 13.025)
        )
        val fresh = CuratedTrail(
            relationId = 2L,
            title = "Fresh Alpine Path",
            route = emptyList(),
            distanceMeters = 0.0,
            trailhead = null,
            bounds = app.openhikes.core.model.CuratedTrailBoundingBox(47.668, 13.012, 47.681, 13.025)
        )
        var calls = 0
        val overpass = object : OverpassCuratedTrailDataSource {
            override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
                calls += 1
                return if (calls == 1) {
                    gate.await()
                    CuratedTrailOutcome.Trails(
                        trails = listOf(stale),
                        isComplete = false,
                        outage = CuratedTrailOutage.RATE_LIMITED
                    )
                } else {
                    CuratedTrailOutcome.Trails(
                        trails = listOf(fresh),
                        isComplete = false,
                        outage = CuratedTrailOutage.RATE_LIMITED
                    )
                }
            }

            override suspend fun fetchTrail(relationId: Long): CuratedTrailLookup = CuratedTrailLookup.NotFound
            override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
                emptyList()

            override suspend fun cacheTrails(trails: List<CuratedTrail>) = Unit
        }
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = FakeDownloadedTrailCells(emptyMap()),
            trailCellDataSource = FakeTrailCellDataSource(nextAnswer = TrailCellsBatchAnswer.Uncovered),
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)

        val first = async(start = CoroutineStart.UNDISPATCHED) { source.trails(area, limit = 10) }
        val second = source.trails(area, limit = 10)
        gate.complete(Unit)
        first.await()

        assertThat((second as CuratedTrailOutcome.Trails).trails.map { it.relationId }).containsExactly(2L)
        assertThat(source.trailsMatching(query = "stale", area = null, limit = 5).trails).isEmpty()
        assertThat(source.trailsMatching(query = "fresh", area = null, limit = 5).trails.map { it.relationId })
            .containsExactly(2L)
    }

    @Test
    fun fullPageAfterGeometryRefusalKeepsDownloadedRouteAheadOfListedOnlyRows() = runTest {
        val center = GeoCoordinate(47.674, 13.019)
        val area = CommunitySearchArea(center = center, radiusMeters = 25_000.0)
        val candidates = (1L..10L).map { id -> listedOnly(id, "Listed Path $id") }
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = FakeDownloadedTrailCells(
                mapOf(TrailCellGrid.cellContaining(center) to sampleCellBytes())
            ),
            trailCellDataSource = FakeTrailCellDataSource(nextAnswer = TrailCellsBatchAnswer.Uncovered),
            overpassSource = FakeOverpassCuratedTrailDataSource(
                nextOutcome = CuratedTrailOutcome.Trails(
                    trails = candidates,
                    isComplete = false,
                    outage = CuratedTrailOutage.RATE_LIMITED
                )
            ),
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val outcome = source.trails(area, limit = 10) as CuratedTrailOutcome.Trails

        assertThat(outcome.trails.map { it.relationId })
            .containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10_411L)
            .inOrder()
        assertThat(outcome.trails.last().hasRoute).isTrue()
    }

    @Test
    fun confirmedAbsentLineStopsOfferingListedOnlyRowButRefusalKeepsIt() = runTest {
        val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val overpass = FakeOverpassCuratedTrailDataSource(
            nextOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnly(1L, "Gone Ridge"), listedOnly(2L, "Busy Ridge")),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailById = mapOf(2L to CuratedTrailLookup.Failed(CuratedTrailOutage.RATE_LIMITED))
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = FakeDownloadedTrailCells(emptyMap()),
            trailCellDataSource = FakeTrailCellDataSource(nextAnswer = TrailCellsBatchAnswer.Uncovered),
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        source.trails(area, limit = 10)

        assertThat(source.trail(1L)).isEqualTo(CuratedTrailLookup.NotFound)
        assertThat(source.trail(2L)).isEqualTo(CuratedTrailLookup.Failed(CuratedTrailOutage.RATE_LIMITED))

        assertThat(source.trailsMatching(query = "ridge", area = null, limit = 5).trails.map { it.relationId })
            .containsExactly(2L)
    }

    private fun listedOnly(relationId: Long, title: String) = CuratedTrail(
        relationId = relationId,
        title = title,
        route = emptyList(),
        distanceMeters = 0.0,
        trailhead = null,
        bounds = app.openhikes.core.model.CuratedTrailBoundingBox(47.668, 13.012, 47.681, 13.025)
    )

    private fun sampleCellBytes(): ByteArray = TrailCellFile.fromRaw(
        listOf(
            RawTrailRelation(
                relationId = 10_411L,
                tags = mapOf("type" to "route", "route" to "hiking", "name" to "Almbachklamm Trail"),
                ways = listOf(
                    RawTrailWay(
                        role = "",
                        coordinates = listOf(
                            GeoCoordinate(47.6680, 13.0250),
                            GeoCoordinate(47.6740, 13.0190),
                            GeoCoordinate(47.6810, 13.0120)
                        )
                    )
                )
            )
        )
    ).encode()

    private class FakeDownloadedTrailCells(private val cells: Map<TrailCell, ByteArray>) : DownloadedTrailCells {
        override suspend fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray> =
            cells.mapNotNull { cell -> this.cells[cell]?.let { cell to it } }.toMap()
    }

    private class FakeTrailCellDataSource(
        private val nextAnswer: TrailCellsBatchAnswer,
        private val cachedCells: Map<TrailCell, TrailCellFile> = emptyMap()
    ) : TrailCellDataSource {
        var readCellsCalls = 0

        override suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile> =
            cells.mapNotNull { cell -> cachedCells[cell]?.let { cell to it } }.toMap()

        override suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer {
            readCellsCalls += 1
            return nextAnswer
        }
    }

    private class FakeOverpassCuratedTrailDataSource(
        private val nextOutcome: CuratedTrailOutcome,
        private val trailById: Map<Long, CuratedTrailLookup> = emptyMap()
    ) : OverpassCuratedTrailDataSource {
        var queryCalls = 0
        var fetchTrailCalls = 0
        val cached = mutableListOf<CuratedTrail>()

        override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
            queryCalls += 1
            return nextOutcome
        }

        override suspend fun fetchTrail(relationId: Long): CuratedTrailLookup {
            fetchTrailCalls += 1
            return trailById[relationId] ?: CuratedTrailLookup.NotFound
        }

        override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> =
            cached.take(limit)

        override suspend fun cacheTrails(trails: List<CuratedTrail>) {
            cached.clear()
            cached.addAll(trails)
        }
    }
}
