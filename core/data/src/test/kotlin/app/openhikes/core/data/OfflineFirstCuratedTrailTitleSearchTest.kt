package app.openhikes.core.data

import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.network.OverpassCuratedTrailDataSource
import app.openhikes.core.network.TrailCellDataSource
import app.openhikes.core.network.TrailCellsBatchAnswer
import app.openhikes.core.testing.cellContaining
import app.openhikes.core.testing.fromRaw
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFirstCuratedTrailTitleSearchTest {
    private val valleyCenter = GeoCoordinate(latitude = 47.62, longitude = 12.97)
    private val rangeCenter = GeoCoordinate(latitude = 46.50, longitude = 11.50)

    private val sisakvirag = rawRelation(
        id = 4_115_849L,
        name = "Sisakvirág tanösvény (Nagykovácsi, Homok-hegy alja – Nagy-Kopasz)",
        from = GeoCoordinate(47.625, 12.975),
        to = GeoCoordinate(47.630, 12.985)
    )
    private val nearLoop = rawRelation(
        id = 11L,
        name = "Near Loop",
        from = GeoCoordinate(47.620, 12.970),
        to = GeoCoordinate(47.628, 12.980)
    )
    private val ridgeLoop = rawRelation(
        id = 99L,
        name = "Ridge Loop",
        from = GeoCoordinate(46.500, 11.500),
        to = GeoCoordinate(46.505, 11.510)
    )

    @Test
    fun findsNameInSquaresWithoutAreaSearchCachesForOpenAndNeverCallsOverpass() = runTest {
        val area = CommunitySearchArea(
            center = valleyCenter,
            radiusMeters = CommunityQueryPolicy.TITLE_SEARCH_MIN_RADIUS_METERS
        )
        val valleyCell = TrailCellGrid.cellContaining(valleyCenter)
        val remoteCells = StubTrailCellDataSource(
            cellsByKey = mapOf(valleyCell to TrailCellFile.fromRaw(listOf(nearLoop, sisakvirag)))
        )
        val overpass = CountingOverpassSource()
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = StubDownloadedTrailCells(emptyMap()),
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val answer = source.trailsMatching(query = "sisakvirag", area = area, limit = 5)
        val opened = source.trail(sisakvirag.relationId)

        assertThat(answer.trails.map { it.relationId }).containsExactly(sisakvirag.relationId)
        assertThat(answer.trails.first().route.size).isGreaterThan(1)
        assertThat(answer.isMissingSquares).isFalse()
        assertThat(opened.trailOrNull?.title).isEqualTo(sisakvirag.tags["name"])
        assertThat(remoteCells.readCellsCalls).isAtLeast(1)
        assertThat(overpass.queryCalls).isEqualTo(0)
        assertThat(overpass.fetchTrailCalls).isEqualTo(0)
    }

    @Test
    fun downloadedCountryCellsAnswerTitleSearchOfflineWithoutNetwork() = runTest {
        val area = CommunitySearchArea(center = valleyCenter, radiusMeters = 2_500.0)
        val needed = CuratedTrailQuery.searchBoxes(area).flatMap(TrailCellGrid::cellsReaching).distinct()
        val valleyBytes = TrailCellFile.fromRaw(listOf(sisakvirag)).encode()
        val downloaded = StubDownloadedTrailCells(needed.associateWith { valleyBytes })
        val remoteCells = StubTrailCellDataSource(
            forcedBatchAnswer = TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE)
        )
        val overpass = CountingOverpassSource()
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = downloaded,
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val answer = source.trailsMatching(query = "sisakvirag", area = area, limit = 5)

        assertThat(answer.trails.map { it.relationId }).containsExactly(sisakvirag.relationId)
        assertThat(answer.isMissingSquares).isFalse()
        assertThat(remoteCells.readCellsCalls).isEqualTo(0)
        assertThat(overpass.queryCalls).isEqualTo(0)
    }

    @Test
    fun squaresLeadAheadOfLastAreaSearchAndNoAreaSkipsSquares() = runTest {
        val valleyArea = CommunitySearchArea(center = valleyCenter, radiusMeters = 5_000.0)
        val rangeArea = CommunitySearchArea(center = rangeCenter, radiusMeters = 5_000.0)
        val remoteCells = StubTrailCellDataSource(
            cellsByKey = mapOf(
                TrailCellGrid.cellContaining(valleyCenter) to TrailCellFile.fromRaw(listOf(nearLoop, sisakvirag)),
                TrailCellGrid.cellContaining(rangeCenter) to TrailCellFile.fromRaw(listOf(ridgeLoop))
            )
        )
        val overpass = CountingOverpassSource()
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = StubDownloadedTrailCells(emptyMap()),
            trailCellDataSource = remoteCells,
            overpassSource = overpass,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        source.trails(valleyArea, limit = 10)
        val callsAfterArea = remoteCells.readCellsCalls

        val noAreaAnswer = source.trailsMatching(query = "near loop", area = null, limit = 5)
        assertThat(noAreaAnswer.trails.map { it.relationId }).containsExactly(nearLoop.relationId)
        assertThat(remoteCells.readCellsCalls).isEqualTo(callsAfterArea)

        val rangeMatches = source.trailsMatching(query = "loop", area = rangeArea, limit = 5)
        assertThat(rangeMatches.trails.map { it.relationId })
            .containsExactly(ridgeLoop.relationId, nearLoop.relationId)
            .inOrder()
        assertThat(overpass.queryCalls).isEqualTo(0)
    }

    @Test
    fun reportsMissingSquaresWhenUnreachableAndNotWhenServerUncovered() = runTest {
        val area = CommunitySearchArea(center = valleyCenter, radiusMeters = 2_500.0)
        val valleyCell = TrailCellGrid.cellContaining(valleyCenter)
        val remoteCells = StubTrailCellDataSource(
            forcedBatchAnswer = TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE)
        )
        val source = OfflineFirstCuratedTrailSource(
            downloadedTrailCells = StubDownloadedTrailCells(emptyMap()),
            trailCellDataSource = remoteCells,
            overpassSource = CountingOverpassSource(),
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val missed = source.trailsMatching(query = "sisakvirag", area = area, limit = 5)
        assertThat(missed.trails).isEmpty()
        assertThat(missed.isMissingSquares).isTrue()

        remoteCells.forcedBatchAnswer = null
        remoteCells.cellsByKey = mapOf(valleyCell to TrailCellFile.fromRaw(listOf(sisakvirag)))
        val recovered = source.trailsMatching(query = "sisakvirag", area = area, limit = 5)
        assertThat(recovered.trails.map { it.relationId }).containsExactly(sisakvirag.relationId)
        assertThat(recovered.isMissingSquares).isFalse()

        remoteCells.forcedBatchAnswer = TrailCellsBatchAnswer.Uncovered
        val uncovered = source.trailsMatching(query = "sisakvirag", area = area, limit = 5)
        assertThat(uncovered.trails).isEmpty()
        assertThat(uncovered.isMissingSquares).isFalse()
    }

    private fun rawRelation(id: Long, name: String, from: GeoCoordinate, to: GeoCoordinate): RawTrailRelation =
        RawTrailRelation(
            relationId = id,
            tags = mapOf("type" to "route", "route" to "hiking", "name" to name),
            ways = listOf(RawTrailWay(role = "", coordinates = listOf(from, to)))
        )

    private class StubDownloadedTrailCells(private val cells: Map<TrailCell, ByteArray>) : DownloadedTrailCells {
        override suspend fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray> =
            cells.mapNotNull { cell -> this.cells[cell]?.let { cell to it } }.toMap()
    }

    private class StubTrailCellDataSource(
        var cellsByKey: Map<TrailCell, TrailCellFile> = emptyMap(),
        var forcedBatchAnswer: TrailCellsBatchAnswer? = null
    ) : TrailCellDataSource {
        var readCellsCalls: Int = 0

        override suspend fun readCachedCells(cells: List<TrailCell>): Map<TrailCell, TrailCellFile> = emptyMap()

        override suspend fun readCells(cells: List<TrailCell>): TrailCellsBatchAnswer {
            readCellsCalls += 1
            forcedBatchAnswer?.let { return it }
            return TrailCellsBatchAnswer.Complete(
                cells.associateWith { cell -> cellsByKey[cell] ?: TrailCellFile.EMPTY }
            )
        }
    }

    private class CountingOverpassSource : OverpassCuratedTrailDataSource {
        var queryCalls: Int = 0
        var fetchTrailCalls: Int = 0

        override suspend fun queryTrails(area: CommunitySearchArea, limit: Int): CuratedTrailOutcome {
            queryCalls += 1
            return CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE)
        }

        override suspend fun fetchTrail(relationId: Long): CuratedTrailLookup {
            fetchTrailCalls += 1
            return CuratedTrailLookup.NotFound
        }

        override suspend fun readCachedTrails(area: CommunitySearchArea, limit: Int): List<CuratedTrail> = emptyList()

        override suspend fun cacheTrails(trails: List<CuratedTrail>) = Unit
    }
}
