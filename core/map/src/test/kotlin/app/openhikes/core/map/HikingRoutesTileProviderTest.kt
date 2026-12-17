package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.HikingRouteSquareDataSource
import app.openhikes.core.network.HikingRouteSquaresAnswer
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The hiking-routes tile provider: a tile drawn whole from its squares or drawn empty and asked for
 * again when a square arrives, when the network comes back, or a minute on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikingRoutesTileProviderTest {
    private val tile = TileAddress(z = 13, x = 4388, y = 2856)

    @Test
    fun aTileWithEveryItsSquareIsDrawnFromThemAndAsksTheNetworkTheMapMayUse() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Squares(it.map { DrawnRouteSquare.from(thumsee) }) }
        val provider = provider(source, networkAllowed = MutableStateFlow(false))

        val features = provider.loadTile(tile)

        assertThat(features.features).isNotEmpty()
        assertThat(source.asked.single().second).isFalse()
        assertThat(source.asked.single().first).isEqualTo(HikingRoutesTileFeatures.neededSquares(tile))
    }

    @Test
    fun aTileShallowerThanTheLayerDrawsAsksForNothing() = runTest {
        val source = FakeSquares { error("asked for squares at zoom 5") }

        assertThat(provider(source).loadTile(TileAddress(z = 5, x = 17, y = 11)).features).isEmpty()
        assertThat(source.asked).isEmpty()
    }

    @Test
    fun aTileDrawnEmptyIsAskedForAgainWhenOneOfItsSquaresArrives() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Unavailable }
        val provider = provider(source)
        val invalidated = collect(provider)

        assertThat(provider.loadTile(tile).features).isEmpty()
        source.arrivalEvents.emit(setOf(HikingRoutesTileFeatures.neededSquares(tile).first()))
        runCurrent()

        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aTileDrawnEmptyOfflineIsAskedForAgainWhenTheNetworkComesBack() = runTest {
        val network = MutableStateFlow(false)
        val provider = provider(FakeSquares { HikingRouteSquaresAnswer.Unavailable }, network)
        val invalidated = collect(provider)

        provider.loadTile(tile)
        advanceTimeBy(HikingRoutesTileRetries.RETRY_AFTER_MILLIS + 1)
        assertThat(invalidated).isEmpty()

        network.value = true
        runCurrent()
        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aTileWhoseSquareFailedIsAskedForAgainAMinuteLaterAndNotBefore() = runTest {
        val provider = provider(FakeSquares { HikingRouteSquaresAnswer.Unavailable }, MutableStateFlow(true))
        val invalidated = collect(provider)

        provider.loadTile(tile)
        advanceTimeBy(HikingRoutesTileRetries.RETRY_AFTER_MILLIS - 1)
        assertThat(invalidated).isEmpty()
        advanceTimeBy(2)

        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aTileDrawnWholeIsNotAskedForAgain() = runTest {
        var available = false
        val source = FakeSquares {
            if (available) {
                HikingRouteSquaresAnswer.Squares(
                    it.map {
                        DrawnRouteSquare.EMPTY
                    }
                )
            } else {
                HikingRouteSquaresAnswer.Unavailable
            }
        }
        val provider = provider(source, MutableStateFlow(true))
        val invalidated = collect(provider)

        provider.loadTile(tile)
        available = true
        provider.loadTile(tile)
        advanceTimeBy(HikingRoutesTileRetries.RETRY_AFTER_MILLIS + 1)

        assertThat(invalidated).isEmpty()
    }

    private fun TestScope.provider(
        source: FakeSquares,
        networkAllowed: MutableStateFlow<Boolean> = MutableStateFlow(true)
    ): HikingRoutesTileProvider = HikingRoutesTileProvider(
        squares = source,
        tileNetworkPolicy = FakePolicy(networkAllowed),
        defaultDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun TestScope.collect(provider: HikingRoutesTileProvider): List<TileAddress> {
        val invalidated = ArrayList<TileAddress>()
        backgroundScope.launch { provider.collectInvalidations(invalidated::add) }
        runCurrent()
        return invalidated
    }

    private class FakeSquares(private val answer: (List<RouteSquare>) -> HikingRouteSquaresAnswer) :
        HikingRouteSquareDataSource {
        val asked = ArrayList<Pair<List<RouteSquare>, Boolean>>()
        val arrivalEvents = MutableSharedFlow<Set<RouteSquare>>()

        override val arrivals: Flow<Set<RouteSquare>> = arrivalEvents

        override suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer {
            asked.add(squares to allowNetwork)
            return answer(squares)
        }
    }

    private class FakePolicy(override val allowsInteractiveRequests: StateFlow<Boolean>) : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = true))

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkPolicyEvaluator.evaluate(
            purpose,
            conditions.value,
            simulatesOffline = !allowsInteractiveRequests.value
        )
    }

    private companion object {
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
