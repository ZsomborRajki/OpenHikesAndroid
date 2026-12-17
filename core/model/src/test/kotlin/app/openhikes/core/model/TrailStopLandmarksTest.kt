package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailStopLandmarksTest {
    private val stop = GeoCoordinate(latitude = 47.7225, longitude = 12.8301)

    @Test
    fun nearestNamedPlaceWithinReachNamesTheStop() {
        val places = listOf(
            place("far", "Thumsee Kopf", metersNorth = 400.0),
            place("hut", "Lakeshore Hut", metersNorth = 40.0),
            place("spring", "Lake Spring", metersNorth = 90.0)
        )

        assertThat(TrailStopLandmarks.nearestPlaceName(places, stop)).isEqualTo("Lakeshore Hut")
    }

    @Test
    fun twoPlacesEquallyNearNameTheStopTheSameWhicheverOrderTheSquareListsThem() {
        val spring = place("spring", "Lake Spring", metersNorth = 60.0)
        val hut = place("hut", "Lakeshore Hut", metersNorth = 60.0)

        assertThat(TrailStopLandmarks.nearestPlaceName(listOf(spring, hut), stop)).isEqualTo("Lake Spring")
        assertThat(TrailStopLandmarks.nearestPlaceName(listOf(hut, spring), stop)).isEqualTo("Lake Spring")
    }

    @Test
    fun aPlaceWithNoNameOfItsOwnOrOutOfReachNamesNothing() {
        val places = listOf(
            place("spring", "  ", metersNorth = 5.0),
            place("peak", "Thumsee Kopf", metersNorth = TrailStopLandmarks.PLACE_REACH_METERS + 20.0)
        )

        assertThat(TrailStopLandmarks.nearestPlaceName(places, stop)).isNull()
    }

    @Test
    fun trailNamePrefersTheHikingRouteOfTheNearestNamedWayWithinReach() {
        val graph = TrailGraph(
            nodes = listOf(
                TrailGraphNode(1, stop.latitude - 0.001, stop.longitude + 0.0001),
                TrailGraphNode(2, stop.latitude + 0.001, stop.longitude + 0.0001),
                TrailGraphNode(3, stop.latitude - 0.001, stop.longitude - 0.0002),
                TrailGraphNode(4, stop.latitude + 0.001, stop.longitude - 0.0002)
            ),
            edges = listOf(
                // About 7.5 m east of the stop, with a route over it.
                edge(1, 2, name = "Shore Path", route = "Thumsee Round"),
                // About 15 m west, nearer the press than the reach but farther than the first.
                edge(3, 4, name = "Upper Path", route = null)
            )
        )

        assertThat(TrailStopLandmarks.trailName(graph, stop)).isEqualTo("Thumsee Round")
    }

    @Test
    fun aWayBeyondReachOrWithoutANameIsNotTheStopsTrail() {
        val graph = TrailGraph(
            nodes = listOf(
                TrailGraphNode(1, stop.latitude - 0.001, stop.longitude),
                TrailGraphNode(2, stop.latitude + 0.001, stop.longitude),
                TrailGraphNode(3, stop.latitude - 0.001, stop.longitude + 0.001),
                TrailGraphNode(4, stop.latitude + 0.001, stop.longitude + 0.001)
            ),
            edges = listOf(
                edge(1, 2, name = null, route = null),
                // About 75 m east.
                edge(3, 4, name = "Far Path", route = null)
            )
        )

        assertThat(TrailStopLandmarks.trailName(graph, stop)).isNull()
    }

    private fun place(id: String, name: String, metersNorth: Double) = TrailPoint(
        id = id,
        hikeId = HikeId("none"),
        coordinate = GeoCoordinate(stop.latitude + metersNorth / METERS_PER_DEGREE, stop.longitude),
        name = name
    )

    private fun edge(from: Long, to: Long, name: String?, route: String?) = TrailGraphEdge(
        id = TrailGraphEdgeId(wayId = from * 10 + to, segmentIndex = 0),
        fromNodeId = from,
        toNodeId = to,
        lengthMeters = 222.0,
        name = name,
        hikingRouteName = route
    )

    private companion object {
        const val METERS_PER_DEGREE = 111_195.0
    }
}
