package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailGraphIndexAndRouterTest {
    @Test
    fun snapsEndpointsWithinRadiusAndRoutesAlongConnectedTrail() {
        val graph = linearTrailGraph()
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.WALKING)
        val ends = TrailLegEnds(
            start = GeoCoordinate(47.71836, 12.83172),
            end = GeoCoordinate(47.71950, 12.83172)
        )

        val route = TrailGraphLegRouter.route(ends, index)

        assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(route.coordinates.first()).isEqualTo(ends.start)
        assertThat(route.coordinates.last()).isEqualTo(ends.end)
        assertThat(route.coordinates.size).isGreaterThan(2)
        assertThat(route.distanceMeters).isGreaterThan(0.0)
    }

    @Test
    fun rejectsEndpointsOutsideSnapRadiusAsNoPathBetween() {
        val graph = linearTrailGraph()
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.WALKING)
        val ends = TrailLegEnds(
            start = GeoCoordinate(47.71836, 12.83172),
            end = GeoCoordinate(47.75000, 12.88000)
        )

        val route = TrailGraphLegRouter.route(ends, index)

        assertThat(route.snap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        assertThat(route.coordinates).containsExactly(ends.start, ends.end).inOrder()
    }

    @Test
    fun rejectsLegsLongerThanMaximumLegMeters() {
        val graph = linearTrailGraph()
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.WALKING)
        val ends = TrailLegEnds(
            start = GeoCoordinate(47.71836, 12.83172),
            end = GeoCoordinate(48.00000, 12.83172)
        )

        val route = TrailGraphLegRouter.route(ends, index)

        assertThat(route.snap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.TOO_FAR_APART))
    }

    @Test
    fun walkingNetworkPrefersTrailOverSlightlyShorterMainRoad() {
        val n1 = TrailGraphNode(1, 47.7180, 12.8300)
        val n2 = TrailGraphNode(2, 47.7190, 12.8300)
        val nTrailMid = TrailGraphNode(3, 47.7185, 12.8306)
        val index = TrailGraphIndex(
            TrailGraph(
                nodes = listOf(n1, n2, nTrailMid),
                edges = listOf(
                    edge(1, 0, n1, n2).copy(highway = "primary"),
                    edge(2, 0, n1, nTrailMid),
                    edge(2, 1, nTrailMid, n2)
                )
            ),
            TrailGraphIndex.Network.WALKING
        )

        val junctions = TrailLegEnds(n1.coordinate, n2.coordinate)
        val route = TrailGraphLegRouter.route(junctions, index)
        assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(route.coordinates).containsExactly(n1.coordinate, nTrailMid.coordinate, n2.coordinate).inOrder()

        // Five percent in from either end, the trail still wins, in either direction.
        val south = GeoCoordinate(47.71805, 12.8300)
        val north = GeoCoordinate(47.71895, 12.8300)
        val expected = listOf(south, n1.coordinate, nTrailMid.coordinate, n2.coordinate, north)
        val forward = TrailGraphLegRouter.route(TrailLegEnds(south, north), index)
        val reverse = TrailGraphLegRouter.route(TrailLegEnds(north, south), index)
        assertThat(forward.coordinates).containsExactlyElementsIn(expected).inOrder()
        assertThat(reverse.coordinates).containsExactlyElementsIn(expected.reversed()).inOrder()

        // At twenty percent, the trail would win only if either weighted approach were omitted.
        val closer = TrailLegEnds(GeoCoordinate(47.7182, 12.8300), GeoCoordinate(47.7188, 12.8300))
        val direct = TrailGraphLegRouter.route(closer, index)
        assertThat(direct.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(direct.coordinates).containsExactly(closer.start, closer.end).inOrder()
    }

    @Test
    fun findsDistinctAlternativePathAcrossParallelValley() {
        val start = TrailGraphNode(1, 47.7180, 12.8300)
        val end = TrailGraphNode(2, 47.7200, 12.8300)
        val west = TrailGraphNode(3, 47.7190, 12.8294)
        val east = TrailGraphNode(4, 47.7190, 12.8310)
        val graph = TrailGraph(
            nodes = listOf(start, end, west, east),
            edges = listOf(
                edge(10, 0, start, west),
                edge(10, 1, west, end),
                edge(20, 0, start, east),
                edge(20, 1, east, end)
            )
        )
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.WALKING)
        val route = TrailGraphLegRouter.route(TrailLegEnds(start.coordinate, end.coordinate), index)

        assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(route.coordinates).contains(west.coordinate)
        assertThat(route.alternatives).hasSize(1)
        assertThat(route.alternatives.first().coordinates).contains(east.coordinate)
    }

    @Test
    fun handlesBothEndsSnappingOntoSameEdge() {
        val n1 = TrailGraphNode(1, 47.7180, 12.8317)
        val n2 = TrailGraphNode(2, 47.7190, 12.8317)
        val graph = TrailGraph(nodes = listOf(n1, n2), edges = listOf(edge(10, 0, n1, n2)))
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.WALKING)
        val ends = TrailLegEnds(GeoCoordinate(47.7182, 12.8317), GeoCoordinate(47.7188, 12.8317))

        val route = TrailGraphLegRouter.route(ends, index)

        assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(route.alternatives).isEmpty()
        assertThat(route.distanceMeters).isWithin(1.0).of(ends.straightDistanceMeters)
    }

    @Test
    fun squareGridRoundTripsRoutingSquareNamesAndAntimeridianTurn() {
        val region = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.7184, 12.8317))
        val name = TrailGraphSquareGrid.squareName(region)
        assertThat(TrailGraphSquareGrid.regionFromSquareName(name)).isEqualTo(region)
        assertThat(TrailGraphSquareGrid.regionFromSquareName("invalid_name")).isNull()
        assertThat(TrailGraphSquareGrid.turn(179.9, -179.9)).isEqualTo(360.0)
        assertThat(TrailGraphSquareGrid.turn(-179.9, 179.9)).isEqualTo(-360.0)
        assertThat(TrailGraphSquareGrid.turn(12.0, 13.0)).isEqualTo(0.0)
    }

    @Test
    fun corridorEnumeratesIntermediateCornerTileForShortDiagonalLeg() {
        val ends = TrailLegEnds(
            start = GeoCoordinate(0.003, -0.007),
            end = GeoCoordinate(-0.004, 0.003)
        )
        val nw = TrailGraphRegion(zoom = 12, x = 2047, y = 2047)
        val sw = TrailGraphRegion(zoom = 12, x = 2047, y = 2048)
        val se = TrailGraphRegion(zoom = 12, x = 2048, y = 2048)

        val regions = TrailGraphCorridor.regionsAlong(ends)
        val corridorRegions = TrailGraphCorridor.corridorAlong(ends).map { TrailGraphSquareGrid.regionContaining(it) }

        assertThat(regions).containsExactly(nw, sw, se).inOrder()
        assertThat(corridorRegions).containsExactly(nw, sw, se).inOrder()
        assertThat(TrailGraphCorridor.regionsAlong(ends, maxRegions = 2)).containsExactly(nw, sw).inOrder()
    }

    @Test
    fun corridorWrapsAcrossAntimeridianWithoutSpanningTheGlobe() {
        val ends = TrailLegEnds(
            start = GeoCoordinate(0.0, 179.98),
            end = GeoCoordinate(0.0, -179.98)
        )
        val regions = TrailGraphCorridor.regionsAlong(ends)

        assertThat(regions).containsExactly(
            TrailGraphRegion(zoom = 12, x = 4095, y = 2048),
            TrailGraphRegion(zoom = 12, x = 0, y = 2048)
        ).inOrder()
    }

    @Test
    fun walkedRunsAndGapBridgingRunsSplitAtResumedBreaksAndKeepGapsSeparate() {
        val t0 = 1_780_000_000_000L
        val westA = RecordingPoint(47.000, 12.01, t0, 5.0)
        val westB = RecordingPoint(47.001, 12.01, t0 + 10_000L, 5.0)
        val eastA = RecordingPoint(47.000, 15.01, t0 + 3_600_000L, 5.0, flags = RecordingPointFlags.RESUMED)
        val eastB = RecordingPoint(47.001, 15.01, t0 + 3_610_000L, 5.0)

        val twoLegPoints = listOf(westA, westB, eastA, eastB)
        val walkedRuns = TrailGraphCorridor.walkedRuns(twoLegPoints)
        assertThat(walkedRuns).containsExactly(
            listOf(westA.coordinate, westB.coordinate),
            listOf(eastA.coordinate, eastB.coordinate)
        ).inOrder()
        val westTile = TrailGraphSquareGrid.regionContaining(westA.coordinate)
        val eastTile = TrailGraphSquareGrid.regionContaining(eastA.coordinate)
        assertThat(TrailGraphCorridor.regionsCoveringRuns(walkedRuns, maxRegions = 24))
            .containsExactly(westTile, eastTile)
            .inOrder()
        assertThat(TrailGraphCorridor.gapBridgingRuns(twoLegPoints)).isEmpty()

        // A run of one fix, before or after a pause, is kept: the matcher still snaps it.
        assertThat(TrailGraphCorridor.walkedRuns(listOf(westA, eastA)))
            .containsExactly(listOf(westA.coordinate), listOf(eastA.coordinate))
            .inOrder()
        assertThat(TrailGraphCorridor.walkedRuns(listOf(westA, westB, eastA)))
            .containsExactly(listOf(westA.coordinate, westB.coordinate), listOf(eastA.coordinate))
            .inOrder()
        assertThat(TrailGraphCorridor.walkedRuns(listOf(westA, eastA, eastB)))
            .containsExactly(listOf(westA.coordinate), listOf(eastA.coordinate, eastB.coordinate))
            .inOrder()
        // A resume flag on the very first fix opens no pause.
        assertThat(TrailGraphCorridor.walkedRuns(listOf(eastA, eastB)))
            .containsExactly(listOf(eastA.coordinate, eastB.coordinate))
        assertThat(TrailGraphCorridor.walkedRuns(emptyList())).isEmpty()

        // Two sparse gaps separated by a pause stay separate so no transfer squares are swept.
        val westGapEnd = RecordingPoint(47.045, 12.01, t0 + 1_800_000L, 5.0)
        val eastGapEnd = RecordingPoint(47.045, 15.01, t0 + 5_400_000L, 5.0)
        val pausedGaps = listOf(westA, westGapEnd, eastA, eastGapEnd)
        val gapRuns = TrailGraphCorridor.gapBridgingRuns(pausedGaps)
        assertThat(gapRuns).containsExactly(
            listOf(westA.coordinate, westGapEnd.coordinate),
            listOf(eastA.coordinate, eastGapEnd.coordinate)
        ).inOrder()
        val gapRegions = TrailGraphCorridor.regionsCoveringRuns(
            gapRuns,
            maxRegions = TrailGraphCorridor.MAXIMUM_GAP_REGIONS
        )
        assertThat(gapRegions).containsExactly(
            TrailGraphRegion(12, westTile.x, westTile.y),
            TrailGraphRegion(12, westTile.x, westTile.y - 1),
            TrailGraphRegion(12, eastTile.x, eastTile.y),
            TrailGraphRegion(12, eastTile.x, eastTile.y - 1)
        ).inOrder()

        // Two gaps separated by dense walking also keep separate corridors.
        val denseMid = RecordingPoint(47.0455, 12.01, t0 + 1_810_000L, 5.0)
        val denseMidNext = RecordingPoint(47.0460, 12.01, t0 + 1_820_000L, 5.0)
        val secondGapEnd = RecordingPoint(47.0750, 12.01, t0 + 3_600_000L, 5.0)
        assertThat(TrailGraphCorridor.gapBridgingRuns(listOf(westA, westGapEnd, denseMid, denseMidNext, secondGapEnd)))
            .containsExactly(
                listOf(westA.coordinate, westGapEnd.coordinate),
                listOf(denseMidNext.coordinate, secondGapEnd.coordinate)
            )
            .inOrder()
    }

    @Test
    fun mergeDeduplicatesSharedNodesAndEdges() {
        val shared = TrailGraphNode(2L, 47.7185, 12.8318)
        val n1 = TrailGraphNode(1L, 47.7180, 12.8318)
        val n3 = TrailGraphNode(3L, 47.7190, 12.8318)
        val n4 = TrailGraphNode(4L, 47.7195, 12.8318)
        val graphs = listOf(
            TrailGraph(
                nodes = listOf(shared, n1),
                edges = listOf(edge(20L, 0, n1, shared).copy(name = "First"))
            ),
            TrailGraph.Empty,
            TrailGraph(
                nodes = listOf(n3, shared.copy(latitude = 47.7186)),
                edges = listOf(
                    edge(20L, 0, n1, shared).copy(name = "Second"),
                    edge(10L, 0, shared, n3)
                )
            ),
            TrailGraph(
                nodes = listOf(n4, n3),
                edges = listOf(edge(10L, 1, n3, n4))
            )
        )

        val merged = TrailGraph.merge(graphs)

        assertThat(merged.nodes.map { it.id }).containsExactly(1L, 2L, 3L, 4L).inOrder()
        assertThat(merged.edges.first { it.id.wayId == 20L }.name).isEqualTo("Second")
        assertThat(TrailGraph.merge(listOf(TrailGraph.Empty))).isEqualTo(TrailGraph.Empty)
    }

    private fun linearTrailGraph(): TrailGraph {
        val n1 = TrailGraphNode(1, 47.71835, 12.8317)
        val n2 = TrailGraphNode(2, 47.71890, 12.8319)
        val n3 = TrailGraphNode(3, 47.71950, 12.8317)
        return TrailGraph(
            nodes = listOf(n1, n2, n3),
            edges = listOf(edge(10, 0, n1, n2), edge(10, 1, n2, n3))
        )
    }

    private fun edge(wayId: Long, seg: Int, from: TrailGraphNode, to: TrailGraphNode): TrailGraphEdge = TrailGraphEdge(
        id = TrailGraphEdgeId(wayId, seg),
        fromNodeId = from.id,
        toNodeId = to.id,
        lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
        highway = "path"
    )
}
