package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.elevation.ElevationSquareFile
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquareGrid
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.ElevationSquareDataSource
import app.openhikes.core.network.ElevationSquaresBatchAnswer
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultReliefSquaresSourceTest {
    private val alpsTile = TileAddress(z = 13, x = 4390, y = 2857)
    private val edgeTile = TileAddress(z = 13, x = 4391, y = 2857)

    @Test
    fun concurrentNeighborTilesShareFetchesWithoutDuplicateRequests() = runTest {
        val east = TileAddress(z = alpsTile.z, x = alpsTile.x + 1, y = alpsTile.y)
        val south = TileAddress(z = alpsTile.z, x = alpsTile.x, y = alpsTile.y + 1)
        val allSquares = (
            ReliefHeights.squaresUnder(alpsTile) +
                ReliefHeights.squaresUnder(east) +
                ReliefHeights.squaresUnder(south)
            ).distinct()
        val gate = CompletableDeferred<Unit>()
        val remote = StubElevationSquareDataSource(
            remoteSquares = allSquares.associateWith<ElevationSquare, ElevationSquareFile?> { square ->
                flatSquareFile(square, 950)
            }.toMutableMap(),
            fetchGate = gate
        )
        val source = createSource(remote = remote)

        val jobs = listOf(alpsTile, east, south).map { tile ->
            async { source.heights(tile, allowNetwork = true) }
        }
        gate.complete(Unit)
        val answers = jobs.awaitAll()

        assertThat(answers.all { it is ReliefHeightsAnswer.Heights }).isTrue()
        assertThat(remote.fetchedSquares.size).isEqualTo(remote.fetchedSquares.distinct().size)
        assertThat(remote.fetchedSquares).containsExactlyElementsIn(allSquares)

        // Repeated calls and heldHeights answer from memory without hitting remote again.
        val beforeCount = remote.fetchedSquares.size
        assertThat(source.holdsSquares(alpsTile)).isTrue()
        assertThat(source.heldHeights(alpsTile)).isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
        assertThat(source.heights(alpsTile, allowNetwork = true)).isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
        assertThat(remote.fetchedSquares.size).isEqualTo(beforeCount)
    }

    @Test
    fun downloadedOfflineCountrySquaresServeReliefOfflineWithoutNetwork() = runTest {
        val needed = ReliefHeights.squaresUnder(alpsTile)
        val downloaded = needed.associateWith { square -> flatSquareFile(square, 1200).encode() }
        val remote = StubElevationSquareDataSource()
        val source = createSource(
            downloaded = DownloadedElevationSquares { req ->
                req.mapNotNull { sq -> downloaded[sq]?.let { sq to it } }.toMap()
            },
            remote = remote
        )

        val offlineAnswer = source.heights(alpsTile, allowNetwork = false)
        assertThat(offlineAnswer).isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
        assertThat(remote.fetchedSquares).isEmpty()
        assertThat(source.holdsSquares(alpsTile)).isTrue()
    }

    @Test
    fun diskCachedSquaresSurviveAcrossSourceInstancesAndSeaLevelIsZero() = runTest {
        val needed = ReliefHeights.squaresUnder(alpsTile)
        val disk = needed.associateWith { null as ElevationSquareFile? }.toMutableMap()
        val remote = StubElevationSquareDataSource(cachedSquares = disk)
        val source = createSource(remote = remote)

        val held = source.heldHeights(alpsTile) as ReliefHeightsAnswer.Heights
        assertThat(held.heights.heights.all { it == 0f }).isTrue()
        assertThat(remote.fetchedSquares).isEmpty()
    }

    @Test
    fun partialAvailabilityReturnsPartialHeightsAndRecoversWhenMissingSquareArrives() = runTest {
        val needed = ReliefHeights.squaresUnder(edgeTile)
        val eastCol = needed.maxOf { it.column }
        val westSquares = needed.filter { it.column != eastCol }
        val eastSquares = needed.filter { it.column == eastCol }
        assertThat(westSquares).isNotEmpty()
        assertThat(eastSquares).isNotEmpty()

        val remote = StubElevationSquareDataSource(
            remoteSquares = westSquares.associateWith { sq -> flatSquareFile(sq, 900) }.toMutableMap()
        )
        val source = createSource(remote = remote)

        val partialAnswer = source.heights(edgeTile, allowNetwork = true)
        assertThat(partialAnswer).isInstanceOf(ReliefHeightsAnswer.Unavailable::class.java)
        val partial = checkNotNull((partialAnswer as ReliefHeightsAnswer.Unavailable).partial)
        val midRow = partial.width / 2
        val row = partial.heights.copyOfRange(midRow * partial.width, (midRow + 1) * partial.width)
        assertThat(row.first()).isWithin(0.01f).of(900f)
        assertThat(row.last().isNaN()).isTrue()
        assertThat(source.holdsSquares(edgeTile)).isFalse()

        // Supply the missing squares: transient failure was not cached, so retry succeeds.
        for (sq in eastSquares) {
            remote.remoteSquares[sq] = flatSquareFile(sq, 900)
        }
        assertThat(source.heights(edgeTile, allowNetwork = true))
            .isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
    }

    @Test
    fun wideZoom10TileIsUnshadedAndArchiveRevisionInvalidatesCaches() = runTest {
        val wide = TileAddress(z = 10, x = 548, y = 357)
        val remote = StubElevationSquareDataSource(
            remoteSquares = ReliefHeights.squaresUnder(alpsTile).associateWith { sq -> flatSquareFile(sq, 800) }
                .toMutableMap()
        )
        val archives = FakeArchiveSource()
        val source = createSource(remote = remote, archives = archives)

        assertThat(source.heights(wide, allowNetwork = true)).isEqualTo(ReliefHeightsAnswer.Unshaded)
        assertThat(source.heldHeights(wide)).isEqualTo(ReliefHeightsAnswer.Unshaded)
        assertThat(source.holdsSquares(wide)).isFalse()
        assertThat(remote.fetchedSquares).isEmpty()

        assertThat(source.heights(alpsTile, allowNetwork = true))
            .isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
        val countBeforeBump = remote.fetchedSquares.size
        archives.revision.value = 2L
        assertThat(source.heights(alpsTile, allowNetwork = true))
            .isInstanceOf(ReliefHeightsAnswer.Heights::class.java)
        assertThat(remote.fetchedSquares.size).isGreaterThan(countBeforeBump)
    }

    @Test
    fun uiTestingLaunchNeverIssuesNetworkFetches() = runTest {
        val remote = StubElevationSquareDataSource(
            remoteSquares = ReliefHeights.squaresUnder(alpsTile).associateWith { sq -> flatSquareFile(sq, 800) }
                .toMutableMap()
        )
        val source = createSource(
            remote = remote,
            launchConfig = LaunchConfig(isUiTesting = true)
        )

        val answer = source.heights(alpsTile, allowNetwork = true)
        assertThat(answer).isEqualTo(ReliefHeightsAnswer.Unavailable(partial = null))
        assertThat(remote.fetchedSquares).isEmpty()
    }

    private fun TestScope.createSource(
        downloaded: DownloadedElevationSquares = DownloadedElevationSquares { emptyMap() },
        remote: ElevationSquareDataSource = StubElevationSquareDataSource(),
        archives: FakeArchiveSource = FakeArchiveSource(),
        launchConfig: LaunchConfig = LaunchConfig.Production
    ): DefaultReliefSquaresSource {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return DefaultReliefSquaresSource(
            downloadedSquares = downloaded,
            remoteDataSource = remote,
            offlineTileArchives = archives,
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            applicationScope = backgroundScope
        )
    }

    private fun flatSquareFile(square: ElevationSquare, meters: Int): ElevationSquareFile {
        val rows = ElevationSquareGrid.ROWS_PER_SQUARE
        val cols = ElevationSquareGrid.columnsPerSquare(square.row)
        return ElevationSquareFile(
            rows = rows,
            columns = cols,
            heights = ShortArray(rows * cols) { meters.toDouble().roundToInt().toShort() }
        )
    }

    private class FakeArchiveSource : OfflineTileArchiveSource {
        val revision = MutableStateFlow(1L)
        override val archiveRevision: StateFlow<Long> = revision
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(14)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(14)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }

    private class StubElevationSquareDataSource(
        val cachedSquares: MutableMap<ElevationSquare, ElevationSquareFile?> = HashMap(),
        val remoteSquares: MutableMap<ElevationSquare, ElevationSquareFile?> = HashMap(),
        private val fetchGate: CompletableDeferred<Unit>? = null
    ) : ElevationSquareDataSource {
        val fetchedSquares = CopyOnWriteArrayList<ElevationSquare>()

        override suspend fun readSquares(squares: List<ElevationSquare>): ElevationSquaresBatchAnswer =
            ElevationSquaresBatchAnswer.Loaded(fetchAvailableSquares(squares))

        override suspend fun readCachedSquares(
            squares: List<ElevationSquare>
        ): Map<ElevationSquare, ElevationSquareFile?> =
            squares.filter { it in cachedSquares }.associateWith { cachedSquares[it] }

        override suspend fun fetchAvailableSquares(
            squares: List<ElevationSquare>
        ): Map<ElevationSquare, ElevationSquareFile?> {
            fetchGate?.await()
            val out = LinkedHashMap<ElevationSquare, ElevationSquareFile?>()
            for (square in squares) {
                fetchedSquares.add(square)
                if (square in remoteSquares) {
                    out[square] = remoteSquares[square]
                }
            }
            return out
        }
    }
}
