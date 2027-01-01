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
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    private val liveMap = LiveMapTileRetries(TestClock())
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
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS + 1)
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
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS - 1)
        assertThat(invalidated).isEmpty()
        advanceTimeBy(2)

        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aTimerAlreadyRunningWhenCoveredWaitsForTheMapAndInvalidatesEvenScrolledAwayTiles() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Unavailable }
        val provider = provider(source)
        val visible = backgroundScope.launch { liveMap.keepInSight() }
        val invalidated = collect(provider, visible = false)
        val other = tile.copy(x = tile.x + 10)
        provider.loadTile(tile)
        provider.loadTile(other)
        runCurrent()

        visible.cancel()
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS + 1)
        assertThat(invalidated).isEmpty()
        assertThat(source.asked).hasSize(2)

        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidated).containsExactly(tile, other)
        assertThat(source.asked).hasSize(2)
    }

    @Test
    fun anArrivalWhileStoppedStillInvalidatesJustItsTileOnReturnEvenOffline() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Unavailable }
        val provider = provider(source, MutableStateFlow(false))
        val invalidated = collect(provider, visible = false)
        provider.loadTile(tile)
        provider.loadTile(tile.copy(x = tile.x + 100))
        source.arrivalEvents.emit(setOf(HikingRoutesTileFeatures.neededSquares(tile).first()))
        runCurrent()
        assertThat(invalidated).isEmpty()

        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aQueuedReconnectCannotInvalidateOnceTheLastMapIsHidden() = runTest {
        val network = MutableStateFlow(false)
        val provider = provider(FakeSquares { HikingRouteSquaresAnswer.Unavailable }, network)
        val visible = backgroundScope.launch { liveMap.keepInSight() }
        val invalidated = collect(provider, visible = false)
        provider.loadTile(tile)

        network.value = true
        visible.cancel()
        runCurrent()
        assertThat(invalidated).isEmpty()

        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun aReconnectWhileStoppedIsRememberedUntilTheMapReturns() = runTest {
        val network = MutableStateFlow(false)
        val provider = provider(FakeSquares { HikingRouteSquaresAnswer.Unavailable }, network)
        val invalidated = collect(provider, visible = false)
        provider.loadTile(tile)
        network.value = true
        runCurrent()
        assertThat(invalidated).isEmpty()

        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidated).containsExactly(tile)
    }

    @Test
    fun reconnectingUnderCoverWaitsUntilTheMapIsSeenAndTheNetworkStillAllowed() = runTest {
        val network = MutableStateFlow(false)
        val provider = provider(FakeSquares { HikingRouteSquaresAnswer.Unavailable }, network)
        val invalidated = collect(provider, visible = false)
        provider.loadTile(tile)
        network.value = true
        runCurrent()
        assertThat(invalidated).isEmpty()

        network.value = false
        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidated).isEmpty()

        network.value = true
        runCurrent()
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
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS + 1)

        assertThat(invalidated).isEmpty()
    }

    /**
     * MapLibre Compose writes a tile as text in the coroutine it asked for it in, after it is handed
     * over, so the turn lasts until that ends. A tile that waits has not asked for its squares, which
     * it would keep in memory after the source has let them go.
     */
    @Test
    fun aThirdTileAsksForItsSquaresOnlyOnceOneOfTwoBeforeItIsWritten() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Squares(it.map { DrawnRouteSquare.EMPTY }) }
        val provider = provider(source)
        val written = List(3) { CompletableDeferred<Unit>() }

        for (index in written.indices) {
            backgroundScope.launch {
                provider.loadTile(tile.copy(x = tile.x + index))
                written[index].await()
            }
        }
        runCurrent()
        assertThat(source.asked).hasSize(2)

        written.first().complete(Unit)
        runCurrent()
        assertThat(source.asked).hasSize(3)
    }

    @Test
    fun aTileNoLongerWantedGivesUpItsTurnAndOneThatWaitedForATurnTakesNone() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Squares(it.map { DrawnRouteSquare.EMPTY }) }
        val never = CompletableDeferred<Unit>()
        source.onAsked = { never.await() }
        val provider = provider(source)
        val tiles = List(4) { index ->
            backgroundScope.launch { provider.loadTile(tile.copy(x = tile.x + index)) }.also { runCurrent() }
        }
        assertThat(source.asked).hasSize(2)

        tiles[2].cancel()
        runCurrent()
        assertThat(source.asked).hasSize(2)
        tiles[0].cancel()
        runCurrent()

        assertThat(source.asked.map { it.first }.last())
            .isEqualTo(HikingRoutesTileFeatures.neededSquares(tile.copy(x = tile.x + 3)))
        assertThat(source.asked).hasSize(3)
    }

    @Test
    fun tilesWaitingForTheNetworkHoldUpNoneWhoseSquaresAreOnThePhone() = runTest {
        val source = FakeSquares { HikingRouteSquaresAnswer.Squares(it.map { DrawnRouteSquare.EMPTY }) }
        val network = CompletableDeferred<Unit>()
        source.onFetch = { network.await() }
        val provider = provider(source)
        repeat(3) { index -> backgroundScope.launch { provider.loadTile(tile.copy(x = tile.x + index)) } }
        runCurrent()
        assertThat(source.asked).isEmpty()

        source.onFetch = {}
        val onThePhone = backgroundScope.async { provider.loadTile(tile) }
        runCurrent()
        assertThat(onThePhone.isCompleted).isTrue()

        network.complete(Unit)
        runCurrent()
        assertThat(source.asked).hasSize(4)
    }

    private fun TestScope.provider(
        source: FakeSquares,
        networkAllowed: MutableStateFlow<Boolean> = MutableStateFlow(true)
    ): HikingRoutesTileProvider = HikingRoutesTileProvider(
        squares = source,
        tileNetworkPolicy = FakePolicy(networkAllowed),
        defaultDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun TestScope.collect(provider: HikingRoutesTileProvider, visible: Boolean = true): List<TileAddress> {
        val invalidated = ArrayList<TileAddress>()
        if (visible) backgroundScope.launch { liveMap.keepInSight() }
        backgroundScope.launch { provider.collectInvalidations(liveMap, invalidated::add) }
        runCurrent()
        return invalidated
    }

    private class FakeSquares(private val answer: (List<RouteSquare>) -> HikingRouteSquaresAnswer) :
        HikingRouteSquareDataSource {
        val asked = ArrayList<Pair<List<RouteSquare>, Boolean>>()
        val arrivalEvents = MutableSharedFlow<Set<RouteSquare>>()
        var onFetch: suspend () -> Unit = {}
        var onAsked: suspend () -> Unit = {}

        override val arrivals: Flow<Set<RouteSquare>> = arrivalEvents

        override suspend fun fetchMissing(squares: List<RouteSquare>, allowNetwork: Boolean) = onFetch()

        override suspend fun squares(squares: List<RouteSquare>, allowNetwork: Boolean): HikingRouteSquaresAnswer {
            asked.add(squares to allowNetwork)
            onAsked()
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
