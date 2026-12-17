package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Trail Maker's *Walking* network: the shortest walkable way, never a scramble.
 */
class TrailGraphEasyWalkingTest {
    private val start = TrailGraphNode(1, 47.7180, 12.8300)
    private val end = TrailGraphNode(2, 47.7200, 12.8300)
    private val bend = TrailGraphNode(3, 47.7190, 12.8312)
    private val ends = TrailLegEnds(start.coordinate, end.coordinate)

    /** A direct way tagged by [direct] and a longer plain path around through [bend]. */
    private fun graph(direct: TrailGraphEdge.() -> TrailGraphEdge): TrailGraph = TrailGraph(
        nodes = listOf(start, end, bend),
        edges = listOf(
            edge(wayId = 1, segment = 0, from = start, to = end, highway = "path").direct(),
            edge(wayId = 2, segment = 0, from = start, to = bend, highway = "path"),
            edge(wayId = 2, segment = 1, from = bend, to = end, highway = "path")
        )
    )

    private fun edge(wayId: Long, segment: Int, from: TrailGraphNode, to: TrailGraphNode, highway: String) =
        TrailGraphEdge(
            id = TrailGraphEdgeId(wayId, segment),
            fromNodeId = from.id,
            toNodeId = to.id,
            lengthMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate),
            highway = highway
        )

    private fun walk(graph: TrailGraph): TrailLegRoute =
        TrailGraphLegRouter.route(ends, TrailGraphIndex(graph, TrailGraphIndex.Network.EASY_WALKING))

    @Test
    fun takesAPlainDirectPath() {
        val route = walk(graph { this })

        assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(route.coordinates).doesNotContain(bend.coordinate)
    }

    @Test
    fun goesAroundAScrambleAViaFerrataAndAFaintTrace() {
        val scrambles = listOf<TrailGraphEdge.() -> TrailGraphEdge>(
            { copy(sacScale = "demanding_mountain_hiking") },
            { copy(sacScale = "Alpine_Hiking ") },
            { copy(highway = "via_ferrata") },
            { copy(trailVisibility = "bad") }
        )
        for (scramble in scrambles) {
            val route = walk(graph(scramble))

            assertThat(route.snap).isEqualTo(TrailLegSnap.Snapped)
            assertThat(route.coordinates).contains(bend.coordinate)
        }
    }

    @Test
    fun keepsAnOrdinaryMountainPath() {
        val route = walk(graph { copy(sacScale = "mountain_hiking", trailVisibility = "intermediate") })

        assertThat(route.coordinates).doesNotContain(bend.coordinate)
    }

    @Test
    fun takesTheShorterStreetWhereAHikeTakesTheTrail() {
        val lane = TrailGraph(
            nodes = listOf(start, end, bend),
            edges = listOf(
                edge(wayId = 1, segment = 0, from = start, to = end, highway = "residential"),
                edge(wayId = 2, segment = 0, from = start, to = bend, highway = "path"),
                edge(wayId = 2, segment = 1, from = bend, to = end, highway = "path")
            )
        )

        val walked = walk(lane)
        val hiked = TrailGraphLegRouter.route(ends, TrailGraphIndex(lane, TrailGraphIndex.Network.WALKING))

        assertThat(walked.coordinates).doesNotContain(bend.coordinate)
        assertThat(hiked.coordinates).contains(bend.coordinate)
    }

    @Test
    fun onlyHikingAndWalkingHaveANetwork() {
        assertThat(TrailTravelMode.HIKING.trailGraphNetwork).isEqualTo(TrailGraphIndex.Network.WALKING)
        assertThat(TrailTravelMode.WALKING.trailGraphNetwork).isEqualTo(TrailGraphIndex.Network.EASY_WALKING)
        assertThat(TrailTravelMode.CYCLING.trailGraphNetwork).isNull()
        assertThat(TrailTravelMode.DRIVING.trailGraphNetwork).isNull()
    }
}
