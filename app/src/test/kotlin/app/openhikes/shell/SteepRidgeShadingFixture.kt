package app.openhikes.shell

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.testing.FakeTrailGraphProvider

internal fun steepRidgeShadingFixture(): Triple<Hike, Hike, FakeTrailGraphProvider> {
    val route = List(25) { index ->
        RouteCoordinate(
            latitude = 47.70 + (index * 25.0) / 111_320.0,
            longitude = 12.83,
            elevationMeters = 500.0 + index * 25.0 * 0.25
        )
    }
    val gradedHike = Hike(
        id = HikeId("h-shade"),
        title = "Steep Ridge",
        distanceMeters = 600.0,
        dateEpochMillis = 10_000L,
        route = route
    )
    val ungradedHike = gradedHike.copy(
        id = HikeId("h-ungraded"),
        title = "Ungraded Path",
        difficultyMetersByGrade = mapOf("unmapped" to 600.0)
    )
    val graph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1L, route.first().latitude, route.first().longitude),
            TrailGraphNode(2L, route.last().latitude, route.last().longitude)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(50L, 0),
                fromNodeId = 1L,
                toNodeId = 2L,
                lengthMeters = 600.0,
                highway = "path",
                sacScale = "alpine_hiking"
            )
        )
    )
    return Triple(gradedHike, ungradedHike, FakeTrailGraphProvider(graph = graph, cachedGraph = graph))
}
