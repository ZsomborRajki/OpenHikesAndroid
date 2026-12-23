package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.network.PlaceSquareDataSource
import app.openhikes.core.network.PlaceSquaresAnswer
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LocalTrailStopGroundTest {
    private val dispatcher = StandardTestDispatcher()
    private val hut = GeoCoordinate(latitude = 47.7225, longitude = 12.8301)

    @Test
    fun drawingFindsOnlyNamedPlacesOnTheLineEvenWhenOnlyKeptSquaresAnswer() = runTest(dispatcher) {
        val squares = RecordingPlaceSquares(
            PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.OFFLINE),
            kept = listOf(place("Lakeshore Hut", hut), place("", hut), place("Peak", hut.copy(longitude = 12.84)))
        )
        val line = listOf(-0.005, 0.005).map { RouteCoordinate(hut.latitude + it, hut.longitude) }
        val stops = ground(squares).placesAlong(line)
        assertThat(stops.map { it.place.name }).containsExactly("Lakeshore Hut")
        assertThat(stops.single().anchor?.distanceAlongRouteMeters).isWithin(2.0).of(556.0)
        assertThat(squares.squareSearches).isEqualTo(1)
        assertThat(squares.keptSearches).isEqualTo(1)
        assertThat(squares.lastSymbols).containsExactlyElementsIn(TrailPlaceSymbol.entries)
    }

    @Test
    fun aMappedHutBesideTheStopNamesItFromThePlaceSquares() = runTest(dispatcher) {
        val squares = RecordingPlaceSquares(PlaceSquaresAnswer.Places(listOf(place("Lakeshore Hut", hut))))
        val ground = ground(squares = squares)

        assertThat(ground.placeName(GeoCoordinate(hut.latitude + 0.0003, hut.longitude))).isEqualTo("Lakeshore Hut")
        assertThat(squares.squareSearches).isEqualTo(1)
        assertThat(squares.lastSymbols).containsExactlyElementsIn(TrailPlaceSymbol.entries)
    }

    @Test
    fun aSquareTheServerCannotSendFallsBackToTheKeptSquaresAndOtherwiseNamesNothing() = runTest(dispatcher) {
        val unreachable = PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.OFFLINE)
        val kept = RecordingPlaceSquares(unreachable, kept = listOf(place("Lakeshore Hut", hut)))
        assertThat(ground(squares = kept).placeName(hut)).isEqualTo("Lakeshore Hut")

        val missing = RecordingPlaceSquares(PlaceSquaresAnswer.Uncovered)
        assertThat(ground(squares = missing).placeName(hut)).isNull()
        assertThat(missing.keptSearches).isEqualTo(1)
    }

    @Test
    fun thePathUnderTheStopIsReadFromTheGraphOnTheDeviceAlone() = runTest(dispatcher) {
        val graph = FakeTrailGraphProvider(graph = shorePath(), cachedGraph = shorePath())
        assertThat(ground(graph = graph).trail(hut)).isEqualTo(TrailStopTrail.Named("Thumsee Shore Path"))
        assertThat(graph.cachedGraphOnlyCalls).isEqualTo(1)
        // Never the network: no assembled graph and no prefetch.
        assertThat(graph.assembledGraphCalls).isEqualTo(0)
        assertThat(graph.prefetchCalls).isEmpty()

        val faraway = GeoCoordinate(hut.latitude + 0.01, hut.longitude)
        assertThat(ground(graph = graph).trail(faraway)).isEqualTo(TrailStopTrail.Unnamed)
    }

    @Test
    fun thePathUnderTheStopIsLookedForOnTheDefaultDispatcher() = runTest(dispatcher) {
        val defaultDispatcher = WatchedDispatcher(StandardTestDispatcher(testScheduler))
        val searchedOnDefault = mutableListOf<Boolean>()
        val path = shorePath().watched { searchedOnDefault += defaultDispatcher.isRunning }
        val ground = ground(graph = FakeTrailGraphProvider(graph = path), defaultDispatcher = defaultDispatcher)

        assertThat(ground.trail(hut)).isEqualTo(TrailStopTrail.Named("Thumsee Shore Path"))
        assertThat(searchedOnDefault.toSet()).containsExactly(true)
    }

    @Test
    fun aGraphNotYetOnTheDeviceIsUnreadAndNoGraphAtAllIsUnnamed() = runTest(dispatcher) {
        val notYet = FakeTrailGraphProvider(graph = null, cachedGraph = null)
        assertThat(ground(graph = notYet).trail(hut)).isEqualTo(TrailStopTrail.Unread)

        val none = FakeTrailGraphProvider(isAvailable = false)
        assertThat(ground(graph = none).trail(hut)).isEqualTo(TrailStopTrail.Unnamed)
        assertThat(none.cachedGraphOnlyCalls).isEqualTo(0)
    }

    @Test
    fun anUnnamedPassStillHasItsHeightAndAWithheldHeightIsNone() = runTest(dispatcher) {
        val elevation = FakeRouteElevationSource(cannedHeights = listOf(2_104.4))
        val ground = ground(elevation = elevation)

        assertThat(ground.height(hut)).isEqualTo(2_104.4)
        assertThat(elevation.askedRequests).containsExactly(listOf(hut))

        elevation.cannedHeights = listOf(Double.NaN)
        assertThat(ground.height(hut)).isNull()
        elevation.failure = app.openhikes.core.model.ElevationFailure.UNREACHABLE
        assertThat(ground.height(hut)).isNull()
    }

    @Test
    fun aUiTestLeavesPlacesAndGraphDormantUnlessItRunsTheNoSignalArea() = runTest(dispatcher) {
        val squares = RecordingPlaceSquares(PlaceSquaresAnswer.Places(listOf(place("Lakeshore Hut", hut))))
        val graph = FakeTrailGraphProvider(graph = shorePath(), cachedGraph = shorePath())
        val elevation = FakeRouteElevationSource(isAvailable = false)
        val dormant = ground(squares, graph, elevation, LaunchConfig(isUiTesting = true))

        assertThat(dormant.isAvailable).isFalse()
        assertThat(dormant.placeName(hut)).isNull()
        assertThat(dormant.trail(hut)).isEqualTo(TrailStopTrail.Unnamed)
        assertThat(squares.squareSearches + squares.keptSearches).isEqualTo(0)
        assertThat(graph.cachedGraphOnlyCalls).isEqualTo(0)

        val noSignal = LaunchConfig(
            isUiTesting = true,
            offlineCountriesScenarioName = OfflineCountriesLaunchScenarios.NO_SIGNAL
        )
        val downloaded = ground(squares, graph, elevation, noSignal)
        assertThat(downloaded.isAvailable).isTrue()
        assertThat(downloaded.placeName(hut)).isEqualTo("Lakeshore Hut")
        assertThat(downloaded.trail(hut)).isEqualTo(TrailStopTrail.Named("Thumsee Shore Path"))
    }

    private fun TestScope.ground(
        squares: PlaceSquareDataSource = RecordingPlaceSquares(PlaceSquaresAnswer.Uncovered),
        graph: FakeTrailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        elevation: FakeRouteElevationSource = FakeRouteElevationSource(isAvailable = false),
        config: LaunchConfig = LaunchConfig.Production,
        defaultDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
    ) = LocalTrailStopGround(
        placeSquares = squares,
        trailGraphProvider = graph,
        elevationSource = elevation,
        launchConfigHolder = LaunchConfigHolder(config),
        ioDispatcher = StandardTestDispatcher(testScheduler),
        defaultDispatcher = defaultDispatcher
    )

    private fun place(name: String, at: GeoCoordinate) =
        TrailPoint(id = name, hikeId = HikeId("none"), coordinate = at, name = name)

    /** A path running north–south about 7 m east of the hut. */
    private fun shorePath() = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1, hut.latitude - 0.002, hut.longitude + 0.0001),
            TrailGraphNode(2, hut.latitude + 0.002, hut.longitude + 0.0001)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(wayId = 42, segmentIndex = 0),
                fromNodeId = 1,
                toNodeId = 2,
                lengthMeters = 444.0,
                name = "Thumsee Shore Path"
            )
        )
    )

    private class RecordingPlaceSquares(
        private val answer: PlaceSquaresAnswer,
        private val kept: List<TrailPoint> = emptyList()
    ) : PlaceSquareDataSource {
        var squareSearches = 0
        var keptSearches = 0
        var lastSymbols: Set<TrailPlaceSymbol> = emptySet()

        override suspend fun placesInBoxes(
            boxes: List<PlaceSearchBox>,
            symbols: Set<TrailPlaceSymbol>
        ): PlaceSquaresAnswer {
            squareSearches += 1
            lastSymbols = symbols
            return answer
        }

        override suspend fun cachedPlacesNear(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            keptSearches += 1
            return kept
        }
    }
}
