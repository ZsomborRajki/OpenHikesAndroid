package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.network.RoutingGraphSquareDataSource
import app.openhikes.core.network.RoutingSquareReadResult
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

/** Where [ArchiveTrailGraphProvider] merges the squares it reads, and what a caller that leaves meanwhile gets. */
@OptIn(ExperimentalCoroutinesApi::class)
class ArchiveTrailGraphProviderMergeTest {
    @Test
    fun everySquareIsMergedOnTheDefaultDispatcherWhicheverWayItWasRead() = runTest {
        // Two squares more than the network may be asked for, so the first call reads both ways.
        val line = SquareLine(TrailGraphProvider.MAX_NETWORK_REGIONS + 2)
        val defaultDispatcher = WatchedDispatcher(StandardTestDispatcher(testScheduler))
        val mergedOnDefault = mutableListOf<Boolean>()
        val source = SquareSource(
            line.squares.mapValues { (_, graph) -> graph.watched { mergedOnDefault += defaultDispatcher.isRunning } }
        )
        val provider = provider(source, defaultDispatcher)

        val assembled = provider.assembledGraph(line.route)
        assertThat(assembled.graph?.edges).hasSize(line.regions.size)
        assertThat(assembled.isComplete).isTrue()
        assertThat(source.askedOfNetwork).hasSize(TrailGraphProvider.MAX_NETWORK_REGIONS)
        assertThat(source.askedOfDevice).hasSize(2)
        assertThat(mergedOnDefault.toSet()).containsExactly(true)

        mergedOnDefault.clear()
        assertThat(provider.cachedGraphOnly(line.route)?.edges).hasSize(line.regions.size)
        assertThat(mergedOnDefault.toSet()).containsExactly(true)
    }

    @Test
    fun aCallerThatLeavesDuringAMergeEndsItAndGetsNoGraph() = runTest {
        val line = SquareLine(4)
        val calls = mapOf<String, suspend (TrailGraphProvider) -> Any?>(
            "assembled" to { it.assembledGraph(line.route) },
            "cached only" to { it.cachedGraphOnly(line.route) }
        )
        for ((name, call) in calls) {
            for (leavesAt in listOf(1, line.regions.lastIndex)) {
                lateinit var caller: Job
                val source = SquareSource(line.leaving(at = leavesAt) { caller.cancel() })
                val provider = provider(source)
                var answered = false
                caller = launch {
                    call(provider)
                    answered = true
                }
                advanceUntilIdle()

                assertWithMessage("$name, leaving at $leavesAt").that(answered).isFalse()
                assertWithMessage("$name, leaving at $leavesAt")
                    .that(source.askedOfNetwork + source.askedOfDevice)
                    .containsExactlyElementsIn(line.regions.take(leavesAt + 1)).inOrder()
            }
        }
    }

    @Test
    fun aLegDroppedDuringAMergeIsRoutedWhenItIsAskedAgain() = runTest {
        val line = SquareLine(3)
        val ends = TrailLegEnds(line.route.first(), line.route.last())
        lateinit var dropped: Job
        val source = SquareSource(line.leaving(at = 2) { dropped.cancel() })
        val router = OsmTrailLegRouter(provider(source), StandardTestDispatcher(testScheduler))
        dropped = launch { router.route(ends, TrailTravelMode.HIKING) }
        advanceUntilIdle()
        assertThat(dropped.isCancelled).isTrue()

        // Never kept as a leg with no path between its stops, which would be this answer.
        assertThat(router.route(ends, TrailTravelMode.HIKING)?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(source.askedOfNetwork).hasSize(2 * line.regions.size)
    }

    @Test
    fun callsMergingAtTheSameTimeEachKeepTheirOwnGround() = runTest {
        val line = SquareLine(6)
        val source = SquareSource(line.squares, StandardTestDispatcher(testScheduler))
        val provider = provider(source)

        val west = async { provider.assembledGraph(line.route.take(3)) }
        val east = async { provider.assembledGraph(line.route.drop(3)) }

        assertThat(west.await().graph?.edges?.map { it.id.wayId }).containsExactly(0L, 1L, 2L).inOrder()
        assertThat(east.await().graph?.edges?.map { it.id.wayId }).containsExactly(3L, 4L, 5L).inOrder()
        // They took turns, square by square, rather than one after the other.
        assertThat(source.askedOfNetwork.take(2)).containsExactly(line.regions[0], line.regions[3]).inOrder()
    }

    private fun TestScope.provider(
        source: SquareSource,
        defaultDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
    ) = ArchiveTrailGraphProvider(
        routingSquareDataSource = source,
        bundledFixtureSource = object : BundledTrailGraphFixtureSource {
            override suspend fun loadFixture(fixtureName: String): TrailGraph? = null
        },
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        offlineArchives = OfflineCountryArchives(),
        defaultDispatcher = defaultDispatcher
    )

    /** One path running east through the middle of [count] neighboring squares, one way in each. */
    private class SquareLine(count: Int) {
        val regions: List<TrailGraphRegion> = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.70, 8.00))
            .let { first -> List(count) { step -> first.copy(x = first.x + step) } }
        val route: List<GeoCoordinate> = regions.map { it.toTileAddress().centerCoordinate() }

        /** Each square's way runs from its middle to the next one's, as a way crossing a border is in both. */
        val squares: Map<TrailGraphRegion, TrailGraph> = regions.withIndex().associate { (index, region) ->
            val from = node(index)
            val to = node(index + 1)
            region to TrailGraph(
                nodes = listOf(from, to),
                edges = listOf(
                    TrailGraphEdge(
                        id = TrailGraphEdgeId(wayId = index.toLong(), segmentIndex = 0),
                        fromNodeId = from.id,
                        toNodeId = to.id,
                        lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
                        highway = "path"
                    )
                )
            )
        }

        /** The squares, with [leave] called the first time the one [at] is merged. */
        fun leaving(at: Int, leave: () -> Unit): Map<TrailGraphRegion, TrailGraph> {
            var hasLeft = false
            val watched = squares.getValue(regions[at]).watched {
                if (!hasLeft) leave()
                hasLeft = true
            }
            return squares + (regions[at] to watched)
        }

        private fun node(index: Int): TrailGraphNode {
            val region = regions.first().let { it.copy(x = it.x + index) }
            val center = region.toTileAddress().centerCoordinate()
            return TrailGraphNode(index.toLong(), center.latitude, center.longitude)
        }
    }

    /** Serves [squares], reading them on [readsOn] where a test wants a read to leave the caller. */
    private class SquareSource(
        private val squares: Map<TrailGraphRegion, TrailGraph>,
        private val readsOn: CoroutineDispatcher? = null
    ) : RoutingGraphSquareDataSource {
        val askedOfNetwork = mutableListOf<TrailGraphRegion>()
        val askedOfDevice = mutableListOf<TrailGraphRegion>()

        override suspend fun readRegion(
            region: TrailGraphRegion,
            purpose: TileNetworkPurpose
        ): RoutingSquareReadResult {
            askedOfNetwork += region
            return RoutingSquareReadResult.Graph(read(region) ?: TrailGraph.Empty)
        }

        override suspend fun readCachedRegion(region: TrailGraphRegion): TrailGraph? {
            askedOfDevice += region
            return read(region)
        }

        private suspend fun read(region: TrailGraphRegion): TrailGraph? =
            if (readsOn == null) squares[region] else withContext(readsOn) { squares[region] }
    }
}
