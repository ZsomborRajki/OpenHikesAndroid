package app.openhikes.core.data

import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailGraphRouteStretchRouterTest {
    private val from = GeoCoordinate(47.7000, 12.8000)
    private val through = GeoCoordinate(47.7040, 12.8030)
    private val to = GeoCoordinate(47.7080, 12.8000)

    private fun TestScope.stretchRouter(
        legRouter: FakeTrailLegRouter,
        graphProvider: FakeTrailGraphProvider = FakeTrailGraphProvider()
    ) = TrailGraphRouteStretchRouter(legRouter, graphProvider, StandardTestDispatcher(testScheduler))

    private fun routerSnapping(snapFor: (start: GeoCoordinate) -> TrailLegSnap) = FakeTrailLegRouter(
        handler = { ends, _ -> TrailLegRoute.straight(ends, snapFor(ends.start)) }
    )

    @Test
    fun pullThroughSpotIsMappedOnlyWhenBothLegsSnap() = runTest {
        val legRouter = routerSnapping { TrailLegSnap.Snapped }
        val router = stretchRouter(legRouter)

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isTrue()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
        assertThat(legRouter.requestedLegs.map { it.first.start to it.first.end })
            .containsExactly(from to through, through to to)
            .inOrder()
    }

    @Test
    fun pullWhoseSecondLegCannotSnapIsNotMapped() = runTest {
        val router = stretchRouter(
            routerSnapping { start ->
                if (start == from) TrailLegSnap.Snapped else TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
            }
        )

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
    }

    @Test
    fun pullWhoseFirstLegIsRefusedIsNotMapped() = runTest {
        val router = stretchRouter(
            routerSnapping { start ->
                if (start == from) TrailLegSnap.Refused(TrailLegOutage.OFFLINE) else TrailLegSnap.Snapped
            }
        )

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
    }

    @Test
    fun singleLegWayIsMappedOnlyWhenItSnaps() = runTest {
        val snapped = stretchRouter(routerSnapping { TrailLegSnap.Snapped })
        val unmapped = stretchRouter(
            routerSnapping { TrailLegSnap.Unmapped(TrailLegGap.TOO_FAR_APART) }
        )

        assertThat(requireNotNull(snapped.routeWay(from, to)).isMapped).isTrue()
        assertThat(requireNotNull(unmapped.routeWay(from, to)).isMapped).isFalse()
    }

    @Test
    fun wayWithoutHikingRoutingIsStraightAndNotMapped() = runTest {
        val router = stretchRouter(FakeTrailLegRouter(supportedModes = setOf(TrailTravelMode.CYCLING)))

        val way = requireNotNull(router.routeWay(from, to, through = through))

        assertThat(way.isMapped).isFalse()
        assertThat(way.coordinates).containsExactly(from, through, to).inOrder()
    }

    /** A straight trail north through node 1, where a second trail leaves west. */
    private val fork = TrailGraph(
        nodes = listOf(
            TrailGraphNode(0L, 47.7000, 12.8000),
            TrailGraphNode(1L, 47.7040, 12.8000),
            TrailGraphNode(2L, 47.7080, 12.8000),
            TrailGraphNode(3L, 47.7040, 12.7950)
        ),
        edges = listOf(
            TrailGraphEdge(TrailGraphEdgeId(1L, 0), 0L, 1L, 445.0, highway = "path"),
            TrailGraphEdge(TrailGraphEdgeId(1L, 1), 1L, 2L, 445.0, highway = "path"),
            TrailGraphEdge(TrailGraphEdgeId(2L, 0), 1L, 3L, 380.0, highway = "path")
        )
    )

    private val straightNorth = RouteProfile.from(
        listOf(
            RouteCoordinate(latitude = 47.7000, longitude = 12.8000),
            RouteCoordinate(latitude = 47.7080, longitude = 12.8000)
        )
    )

    @Test
    fun forksAreReadOffTheGraphAlongTheLine() = runTest {
        val router = stretchRouter(routerSnapping { TrailLegSnap.Snapped }, FakeTrailGraphProvider(graph = fork))

        val forks = requireNotNull(router.forksAlong(straightNorth))

        assertThat(forks.forkMeters.single()).isWithin(1.0).of(straightNorth.totalDistanceMeters / 2.0)
        assertThat(forks.uncoveredMeters).isEmpty()
    }

    @Test
    fun theLinesGraphIsAssembledOffTheCallersThread() = runTest {
        val defaultDispatcher = StandardTestDispatcher(testScheduler, name = "default")
        var assembledOn: ContinuationInterceptor? = null
        val provider = FakeTrailGraphProvider(
            assembledOverride = {
                assembledOn = currentCoroutineContext()[ContinuationInterceptor]
                AssembledTrailGraph(graph = fork)
            }
        )
        val router = TrailGraphRouteStretchRouter(routerSnapping { TrailLegSnap.Snapped }, provider, defaultDispatcher)

        assertThat(router.forksAlong(straightNorth)).isNotNull()
        assertThat(assembledOn).isSameInstanceAs(defaultDispatcher)
    }

    @Test
    fun noGraphOrAGraphMissingUnnamedGroundGivesNoForks() = runTest {
        val legRouter = routerSnapping { TrailLegSnap.Snapped }

        assertThat(
            stretchRouter(
                legRouter,
                FakeTrailGraphProvider(graph = fork, isAvailable = false)
            ).forksAlong(straightNorth)
        )
            .isNull()
        assertThat(
            stretchRouter(legRouter, FakeTrailGraphProvider(outage = TrailLegOutage.OFFLINE)).forksAlong(straightNorth)
        ).isNull()
        assertThat(
            stretchRouter(legRouter, FakeTrailGraphProvider(graph = fork, isComplete = false)).forksAlong(straightNorth)
        ).isNull()
    }

    @Test
    fun groundTheGraphCouldNotBeReadForIsUncovered() = runTest {
        val missing = TrailGraphSquareGrid.regionContaining(straightNorth.coordinates.first())
        val provider = FakeTrailGraphProvider(
            assembledOverride = {
                AssembledTrailGraph(
                    graph = fork,
                    outage = TrailLegOutage.OFFLINE,
                    isComplete = false,
                    missingRegions = setOf(missing)
                )
            }
        )

        val forks =
            requireNotNull(stretchRouter(routerSnapping { TrailLegSnap.Snapped }, provider).forksAlong(straightNorth))

        assertThat(forks.forkMeters).hasSize(1)
        assertThat(forks.uncoveredMeters).containsExactly(0.0..straightNorth.totalDistanceMeters)
    }
}
