package app.openhikes.core.data

import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * Hiking and Walking route over the trail graph, each its own way and with its own answers;
 * Cycling and Driving, which the graph cannot carry, come back straight and say why.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OsmTrailLegRouterTravelModeTest {
    private val graph = Json { ignoreUnknownKeys = true }
        .decodeFromString(TrailGraph.serializer(), fixtureJson(TestFixtures.THUMSEE_SHORE_OR_LANE_GRAPH_NAME))
    private val start = GeoCoordinate(47.7184, 12.83)
    private val end = GeoCoordinate(47.722, 12.83)
    private val shorePathBend = GeoCoordinate(47.7202, 12.8322)
    private val laneMiddle = GeoCoordinate(47.7202, 12.83)
    private val ends = TrailLegEnds(start, end)

    private fun fixtureJson(name: String): String =
        requireNotNull(TestFixtures::class.java.getResourceAsStream("/fixtures/$name.json")) {
            "Missing bundled graph fixture: $name"
        }.use { it.readBytes().decodeToString() }

    private class CountingProvider(private val graph: TrailGraph, override val isAvailable: Boolean = true) :
        TrailGraphProvider {
        var calls = 0

        override suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph {
            calls += 1
            return AssembledTrailGraph(graph = graph, outage = null)
        }
    }

    @Test
    fun hikingTakesTheShorePathWhileWalkingTakesTheShorterLane() = runTest {
        val router = OsmTrailLegRouter(CountingProvider(graph), UnconfinedTestDispatcher(testScheduler))

        val hike = requireNotNull(router.route(ends, TrailTravelMode.HIKING))
        val walk = requireNotNull(router.route(ends, TrailTravelMode.WALKING))

        assertThat(hike.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(hike.coordinates).contains(shorePathBend)
        assertThat(walk.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(walk.coordinates).contains(laneMiddle)
        assertThat(walk.coordinates).doesNotContain(shorePathBend)
        assertThat(walk.distanceMeters).isLessThan(hike.distanceMeters)
        // The way the other mode prefers stays on offer as an alternative.
        assertThat(walk.alternatives.map { it.coordinates }.any { it.contains(shorePathBend) }).isTrue()
    }

    @Test
    fun answersAreKeptPerModeSoOneModeNeverServesAnother() = runTest {
        val provider = CountingProvider(graph)
        val router = OsmTrailLegRouter(provider, UnconfinedTestDispatcher(testScheduler))

        val hike = router.route(ends, TrailTravelMode.HIKING)
        val walk = router.route(ends, TrailTravelMode.WALKING)
        assertThat(provider.calls).isEqualTo(2)
        assertThat(walk).isNotEqualTo(hike)

        assertThat(router.route(ends, TrailTravelMode.HIKING)).isEqualTo(hike)
        assertThat(router.route(ends, TrailTravelMode.WALKING)).isEqualTo(walk)
        assertThat(provider.calls).isEqualTo(2)
    }

    @Test
    fun cyclingAndDrivingAreUnsupportedAndNeverReadTheGraph() = runTest {
        val provider = CountingProvider(graph)
        val router = OsmTrailLegRouter(provider, UnconfinedTestDispatcher(testScheduler))

        for (mode in listOf(TrailTravelMode.CYCLING, TrailTravelMode.DRIVING)) {
            assertThat(router.supportsMode(mode)).isFalse()
            val answer = requireNotNull(router.route(ends, mode))
            assertThat(answer.snap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.UNSUPPORTED_MODE))
            assertThat(answer.coordinates).containsExactly(start, end).inOrder()
        }
        assertThat(provider.calls).isEqualTo(0)
        assertThat(router.supportsMode(TrailTravelMode.HIKING)).isTrue()
        assertThat(router.supportsMode(TrailTravelMode.WALKING)).isTrue()
    }

    @Test
    fun walkingIsNotOfferedWhileTheTrailGraphIsDormant() = runTest {
        val router = OsmTrailLegRouter(
            CountingProvider(graph, isAvailable = false),
            UnconfinedTestDispatcher(testScheduler)
        )

        assertThat(router.supportsMode(TrailTravelMode.WALKING)).isFalse()
        assertThat(router.route(ends, TrailTravelMode.WALKING)).isNull()
    }
}
