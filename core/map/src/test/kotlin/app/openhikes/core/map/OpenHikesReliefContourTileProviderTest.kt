package app.openhikes.core.map

import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate

@OptIn(ExperimentalCoroutinesApi::class)
class OpenHikesReliefContourTileProviderTest {
    @Test
    fun emitsPlainAndIndexLineStringsAtZoom14AndEmptyAtZoom11() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tile = TileAddress(z = 14, x = 8780, y = 5714)
        val hillside = syntheticHeights(tile)
        val source = object : ReliefSquaresSource {
            override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer =
                if (tile.z < 11) ReliefHeightsAnswer.Unshaded else ReliefHeightsAnswer.Heights(hillside)

            override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer =
                ReliefHeightsAnswer.Heights(hillside)

            override suspend fun holdsSquares(tile: TileAddress): Boolean = true
        }
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> =
                MutableStateFlow(TileNetworkConditions(isOnline = true))
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value, simulatesOffline = false)
        }
        val metricProvider = OpenHikesReliefContourTileProvider(
            reliefSquaresSource = source,
            tileNetworkPolicy = policy,
            unit = ReliefContours.Unit.METERS,
            defaultDispatcher = dispatcher
        )

        val z11 = metricProvider.loadTile(TileCoordinate(zoomLevel = 11, x = 1097, y = 714))
        assertThat(z11.features).isEmpty()

        val z14 = metricProvider.loadTile(TileCoordinate(zoomLevel = 14, x = 8780, y = 5714))
        assertThat(z14.features).isNotEmpty()
        val kinds = z14.features.map {
            it.properties[OpenHikesReliefContourTileProvider.CONTOUR_KIND_PROPERTY]?.jsonPrimitive?.content
        }.toSet()
        assertThat(kinds).containsExactly(
            OpenHikesReliefContourTileProvider.KIND_PLAIN,
            OpenHikesReliefContourTileProvider.KIND_INDEX
        )
        assertThat(z14.features.all { it.geometry.coordinates.size >= 2 }).isTrue()
    }

    private fun syntheticHeights(tile: TileAddress): ReliefHeights {
        val side = 32
        val margin = 4
        val width = side + 2 * margin
        val values = FloatArray(width * width) { index ->
            val row = index / width
            1200f - row * 12f
        }
        return ReliefHeights(
            tile = tile,
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 10f }
        )
    }
}
