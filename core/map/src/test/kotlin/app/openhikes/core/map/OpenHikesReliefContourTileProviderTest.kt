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
    fun temporaryFailureRetriesWithBoundedBackoffAndStopsOnSuccess() = runTest {
        val hillside = syntheticHeights(tileAddress)
        var attempts = 0
        val source = FakeReliefSquaresSource {
            attempts += 1
            if (attempts <= 2) {
                ReliefHeightsAnswer.Unavailable(partial = null)
            } else {
                ReliefHeightsAnswer.Heights(hillside)
            }
        }
        val provider = createProvider(source = source)
        val invalidations = mutableListOf<TileCoordinate>()
        val collector = backgroundScope.launch {
            provider.collectInvalidations(
                isTileVisible = { true },
                onInvalidate = { tile -> invalidations.add(tile) }
            )
        }
        runCurrent()

        assertThat(provider.loadTile(tileCoordinate).features).isEmpty()
        runCurrent()
        assertThat(invalidations).isEmpty()

        // First retry fires at +2 s; tile fails a second time -> next retry scheduled at +4 s.
        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()
        assertThat(invalidations).containsExactly(tileCoordinate)
        assertThat(provider.loadTile(tileCoordinate).features).isEmpty()
        runCurrent()

        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()
        assertThat(invalidations).hasSize(1)

        // Second retry fires at +4 s; server has recovered -> loadTile succeeds and stops retries.
        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()
        assertThat(invalidations).hasSize(2)
        assertThat(provider.loadTile(tileCoordinate).features).isNotEmpty()
        runCurrent()

        advanceTimeBy(60_000L)
        runCurrent()
        assertThat(invalidations).hasSize(2)
        collector.cancel()
    }

    @Test
    fun severalTilesFailingTogetherAreAllRetriedWhenTheirBackoffEnds() = runTest {
        val source = FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = null) }
        val provider = createProvider(source = source)
        val invalidations = mutableListOf<TileCoordinate>()
        val collector = backgroundScope.launch {
            provider.collectInvalidations(
                isTileVisible = { true },
                onInvalidate = { tile -> invalidations.add(tile) }
            )
        }
        runCurrent()
        val tiles = (0 until 3).map { offset -> TileCoordinate(zoomLevel = 14, x = 8780L + offset, y = 5714L) }

        tiles.forEach { tile -> provider.loadTile(tile) }
        runCurrent()
        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()

        assertThat(invalidations).containsExactlyElementsIn(tiles)
        collector.cancel()
    }

    @Test
    fun persistentFailureCapsBackoffRetriesAtMaxAttempts() = runTest {
        val source = FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = null) }
        val provider = createProvider(source = source)
        val invalidations = mutableListOf<TileCoordinate>()
        val collector = backgroundScope.launch {
            provider.collectInvalidations(
                isTileVisible = { true },
                onInvalidate = { tile ->
                    invalidations.add(tile)
                    backgroundScope.launch { provider.loadTile(tile) }
                }
            )
        }
        runCurrent()

        provider.loadTile(tileCoordinate)
        runCurrent()

        // 2s + 4s + 8s + 16s = 30s -> exactly 4 retries, then stops.
        advanceTimeBy(120_000L)
        runCurrent()
        assertThat(invalidations).hasSize(ContourTileRetryTracker.MAX_RETRY_ATTEMPTS)
        collector.cancel()
    }

    @Test
    fun missingSquareArrivalImmediatelyInvalidatesIncompleteTileEvenAfterBackoffCap() = runTest {
        val neededSquare = ReliefHeights.squaresUnder(tileAddress).first()
        val source =
            FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = syntheticHeights(tileAddress)) }
        val provider = createProvider(source = source)
        val invalidations = mutableListOf<TileCoordinate>()
        val collector = backgroundScope.launch {
            provider.collectInvalidations(
                isTileVisible = { true },
                onInvalidate = { tile -> invalidations.add(tile) }
            )
        }
        runCurrent()

        // Partial tile loads immediately and registers for retry + square arrival.
        assertThat(provider.loadTile(tileCoordinate).features).isNotEmpty()
        runCurrent()
        assertThat(invalidations).isEmpty()

        // Missing square arrives from another tile/shading fetch before the 2 s timer.
        source.emitAvailableSquares(setOf(neededSquare))
        runCurrent()
        assertThat(invalidations).containsExactly(tileCoordinate)
        collector.cancel()
    }

    @Test
    fun offscreenOrOfflineIncompleteTilesAreNotInvalidated() = runTest {
        val source = FakeReliefSquaresSource { ReliefHeightsAnswer.Unavailable(partial = null) }
        val policy = FakeTileNetworkPolicy(allowInteractive = true)
        val missingTiles = MissingReliefTiles()
        val provider = createProvider(source = source, policy = policy, missingTiles = missingTiles)
        var visible = false
        val invalidations = mutableListOf<TileCoordinate>()
        val collector = backgroundScope.launch {
            provider.collectInvalidations(
                isTileVisible = { visible },
                onInvalidate = { tile -> invalidations.add(tile) }
            )
        }
        runCurrent()

        // Offscreen tile drops without invalidating when timer fires.
        provider.loadTile(tileCoordinate)
        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()
        assertThat(invalidations).isEmpty()

        // Tile loaded while offline never schedules a retry timer: it is noted for when the map is
        // made anew with a connection.
        visible = true
        policy.allowed.value = false
        missingTiles.takeNoted()
        provider.loadTile(tileCoordinate)
        assertThat(missingTiles.takeNoted()).isTrue()
        advanceTimeBy(ContourTileRetryTracker.INITIAL_BACKOFF_MS)
        runCurrent()
        assertThat(invalidations).isEmpty()
        collector.cancel()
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
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        nowMs = { testScheduler.currentTime }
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

        override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = answerFor(tile)

        override suspend fun holdsSquares(tile: TileAddress): Boolean = true
    }

    private class FakeTileNetworkPolicy(allowInteractive: Boolean) : TileNetworkPolicy {
        val allowed = MutableStateFlow(allowInteractive)
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = allowInteractive))
        override val allowsInteractiveRequests: StateFlow<Boolean> = allowed
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value, simulatesOffline = !allowed.value)
    }
}
