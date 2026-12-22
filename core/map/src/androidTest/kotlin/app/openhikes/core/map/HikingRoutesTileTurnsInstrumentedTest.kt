package app.openhikes.core.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.HikingRouteSquareDataSource
import app.openhikes.core.network.HikingRouteSquaresAnswer
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/**
 * [HikingRoutesTileProvider] draws two tiles at a time, and gives a tile's turn back when the
 * coroutine MapLibre Compose asked for it in ends. Nothing in that library's interface promises a
 * coroutine a tile: a version that asked for them all in one would leave every tile after the first
 * two waiting for good, with no error and no routes on the map. So this draws the layer through the
 * library itself, over a map of more tiles than there are turns.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class HikingRoutesTileTurnsInstrumentedTest {
    @Test
    fun everyTileOfAMapOfManyIsDrawnSinceEachRequestGivesItsTurnBack() {
        val squares = SeededSquares()
        val provider = HikingRoutesTileProvider(squares, OnlinePolicy, UnconfinedTestDispatcher())

        val finished = drawsMapOfManyTiles(provider)

        val drawn = squares.tilesDrawn.get()
        assertWithMessage(
            "The map was not finished: $drawn tiles had a turn, and the others still wait for one. Look at " +
                "HikingRoutesTileProvider.takeTurn: it takes a tile request to be over when the coroutine it " +
                "came in ends (MlnFfiTileRequestCoordinator in MapLibre Compose 0.20.0). Has that changed?"
        ).that(finished).isTrue()
        assertWithMessage("tiles drawn").that(drawn).isAtLeast(FEWEST_TILES)
    }

    /** Whether the hiking-routes layer over [SIZE_DP] dp square was drawn whole within [DRAWN_WITHIN]. */
    private fun drawsMapOfManyTiles(provider: HikingRoutesTileProvider): Boolean = runBlocking(Dispatchers.Main) {
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Json(EMPTY_STYLE)) {
            HikingRoutesLayers(provider = provider, lines = HikingRoutesRenderPlan.linesOver(mapIsDark = false))
        }
        try {
            withTimeoutOrNull(DRAWN_WITHIN) {
                snapshotter.capture(DpSize(SIZE_DP.dp, SIZE_DP.dp)) {
                    cameraPosition =
                        CameraPosition(center = Position(longitude = 12.84, latitude = 47.715), zoom = 12.0)
                }
            } != null
        } finally {
            snapshotter.close()
        }
    }

    /** Answers every tile from memory with one route across Thumsee, and counts the tiles that asked. */
    private class SeededSquares : HikingRouteSquareDataSource {
        val tilesDrawn = AtomicInteger()

        override val arrivals: Flow<Set<RouteSquare>> = emptyFlow()

        override suspend fun fetchMissing(squares: List<RouteSquare>, allowNetwork: Boolean) = Unit

        override suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer {
            tilesDrawn.incrementAndGet()
            return HikingRouteSquaresAnswer.Squares(squares.map { DrawnRouteSquare.from(thumsee) })
        }
    }

    private object OnlinePolicy : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(TileNetworkConditions())
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkDecision.Allowed
    }

    private companion object {
        /** Wider than two of zoom 12's 512 dp tiles, so the map needs three or more each way. */
        const val SIZE_DP = 1_200
        const val FEWEST_TILES = 9

        /** Many times what the map takes, and only waited out when the tiles stop coming. */
        val DRAWN_WITHIN = 2.minutes

        const val EMPTY_STYLE = """{"version":8,"sources":{},"layers":[]}"""

        val thumsee = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(RouteSquareFile.Route(9_001, mapOf("network" to "iwn", "ref" to "E4"))),
            lines = listOf(
                RouteSquareFile.Line(
                    RouteNetwork.INTERNATIONAL,
                    listOf(0),
                    listOf(RouteSquareFile.Point(47_705_000, 12_830_000), RouteSquareFile.Point(47_725_000, 12_850_000))
                )
            )
        )
    }
}
