package app.openhikes.core.map

import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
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
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate

@OptIn(ExperimentalCoroutinesApi::class)
class OpenHikesReliefContourTileProviderTest {
    private val liveMap = LiveMapTileRetries(TestClock())
    private val tileAddress = TileAddress(z = 14, x = 8780, y = 5714)
    private val tileCoordinate = TileCoordinate(zoomLevel = 14, x = 8780, y = 5714)

    @Test
    fun emitsPlainAndIndexLineStringsAtZoom14AndEmptyAtZoom11() = runTest {
        val hillside = syntheticHeights(tileAddress)
        val source = FakeReliefSquaresSource { tile ->
            if (tile.z < 11) ReliefHeightsAnswer.Unshaded else ReliefHeightsAnswer.Heights(hillside)
        }
        val provider = createProvider(source = source)

        val z11 = provider.loadTile(TileCoordinate(zoomLevel = 11, x = 1097, y = 714))
        assertThat(z11.features).isEmpty()

        val z14 = provider.loadTile(tileCoordinate)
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

    @Test
    fun aTileWithoutItsHeightsIsAskedForAgainSecondsLaterAndThenEveryMinuteUntilTheyAreRead() = runTest {
        var attempts = 0
        val provider = createProvider(
            FakeReliefSquaresSource {
                attempts += 1
                if (attempts <= 3) UNREADABLE else ReliefHeightsAnswer.Heights(syntheticHeights(tileAddress))
            }
        )
        val invalidations = collect(provider)

        val waits = listOf(
            OpenHikesReliefContourTileProvider.FIRST_RETRY_MILLIS,
            MissingSquareTileRetries.RETRY_AFTER_MILLIS,
            MissingSquareTileRetries.RETRY_AFTER_MILLIS
        )
        waits.forEachIndexed { failures, wait ->
            assertThat(provider.loadTile(tileCoordinate).features).isEmpty()
            advanceTimeBy(wait - 1)
            assertThat(invalidations).hasSize(failures)
            advanceTimeBy(2)
            assertThat(invalidations).hasSize(failures + 1)
        }
        assertThat(provider.loadTile(tileCoordinate).features).isNotEmpty()
        advanceTimeBy(2 * MissingSquareTileRetries.RETRY_AFTER_MILLIS)

        assertThat(invalidations).hasSize(3)
    }

    @Test
    fun severalTilesFailingTogetherAreAllAskedForAgain() = runTest {
        val provider = createProvider(FakeReliefSquaresSource { UNREADABLE })
        val invalidations = collect(provider)

        repeat(3) { offset -> provider.loadTile(TileCoordinate(zoomLevel = 14, x = 8780L + offset, y = 5714L)) }
        advanceTimeBy(OpenHikesReliefContourTileProvider.FIRST_RETRY_MILLIS + 1)

        assertThat(invalidations).containsExactlyElementsIn(List(3) { tileAddress.copy(x = tileAddress.x + it) })
    }

    @Test
    fun aTileTurnedAwayByAPausedServerIsAskedForAgainOnceThePauseIsOver() = runTest {
        val provider = createProvider(
            FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = null, pausedForMillis = PAUSE_MILLIS) }
        )
        val invalidations = collect(provider)

        provider.loadTile(tileCoordinate)
        advanceTimeBy(PAUSE_MILLIS)
        assertThat(invalidations).isEmpty()
        advanceTimeBy(TileBackoff.PAUSE_MARGIN_MS + 1)

        assertThat(invalidations).containsExactly(tileAddress)
    }

    @Test
    fun missingSquareArrivalImmediatelyInvalidatesIncompleteTile() = runTest {
        val source =
            FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = syntheticHeights(tileAddress)) }
        val provider = createProvider(source)
        val invalidations = collect(provider)

        assertThat(provider.loadTile(tileCoordinate).features).isNotEmpty()
        runCurrent()
        assertThat(invalidations).isEmpty()

        source.emitAvailableSquares(setOf(ReliefHeights.squaresUnder(tileAddress).first()))
        runCurrent()
        assertThat(invalidations).containsExactly(tileAddress)
    }

    @Test
    fun aTileWhoseSquareArrivedAndWhoseTimeCameWhileTheMapWasCoveredIsAskedForOnReturn() = runTest {
        val source = FakeReliefSquaresSource { UNREADABLE }
        val provider = createProvider(source)
        val invalidations = collect(provider, isMapSeen = false)
        val other = TileCoordinate(zoomLevel = 14, x = 2000, y = 5714)

        provider.loadTile(tileCoordinate)
        source.emitAvailableSquares(setOf(ReliefHeights.squaresUnder(tileAddress).first()))
        provider.loadTile(other)
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS + 1)
        assertThat(invalidations).isEmpty()

        backgroundScope.launch { liveMap.keepInSight() }
        runCurrent()
        assertThat(invalidations).containsExactly(tileAddress, other.toTileAddress())
    }

    @Test
    fun aTileLoadedOfflineIsNotedForTheNewSourceAndNotInvalidated() = runTest {
        val policy = FakeTileNetworkPolicy(allowInteractive = true)
        val missingTiles = MissingReliefTiles()
        val provider = createProvider(FakeReliefSquaresSource { UNREADABLE }, policy, missingTiles)
        val invalidations = collect(provider)

        policy.allowed.value = false
        missingTiles.takeNoted()
        provider.loadTile(tileCoordinate)
        assertThat(missingTiles.takeNoted()).isTrue()
        advanceTimeBy(MissingSquareTileRetries.RETRY_AFTER_MILLIS + 1)

        assertThat(invalidations).isEmpty()
    }

    private fun TestScope.collect(
        provider: OpenHikesReliefContourTileProvider,
        isMapSeen: Boolean = true
    ): List<TileAddress> {
        val invalidations = ArrayList<TileAddress>()
        if (isMapSeen) backgroundScope.launch { liveMap.keepInSight() }
        backgroundScope.launch { provider.collectInvalidations(liveMap, invalidations::add) }
        runCurrent()
        return invalidations
    }

    private fun TestScope.createProvider(
        source: ReliefSquaresSource,
        policy: TileNetworkPolicy = FakeTileNetworkPolicy(allowInteractive = true),
        missingTiles: MissingReliefTiles = MissingReliefTiles()
    ): OpenHikesReliefContourTileProvider = OpenHikesReliefContourTileProvider(
        reliefSquaresSource = source,
        tileNetworkPolicy = policy,
        missingTiles = missingTiles,
        unit = ReliefContours.Unit.METERS,
        defaultDispatcher = StandardTestDispatcher(testScheduler)
    )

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

    private class FakeReliefSquaresSource(private val answerFor: (TileAddress) -> ReliefHeightsAnswer) :
        ReliefSquaresSource {
        private val _availableSquares = MutableSharedFlow<Set<ElevationSquare>>(extraBufferCapacity = 16)
        override val availableSquares: Flow<Set<ElevationSquare>> = _availableSquares

        fun emitAvailableSquares(squares: Set<ElevationSquare>) {
            _availableSquares.tryEmit(squares)
        }

        override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer = answerFor(tile)
    }

    private class FakeTileNetworkPolicy(allowInteractive: Boolean) : TileNetworkPolicy {
        val allowed = MutableStateFlow(allowInteractive)
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = allowInteractive))
        override val allowsInteractiveRequests: StateFlow<Boolean> = allowed
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value, simulatesOffline = !allowed.value)
    }

    private companion object {
        val UNREADABLE = ReliefHeightsAnswer.Unavailable(partial = null)
        const val PAUSE_MILLIS = 600_000L
    }
}
