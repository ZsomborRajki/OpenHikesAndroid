package app.openhikes.core.map

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapReliefStyle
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
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceLoad
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OpenHikesReliefResourceProviderTest {
    private val markedTile = TileAddress(z = 14, x = 8780, y = 5714)

    @Test
    fun parsesShadeAndLabelUrlsAndRejectsUnrelatedSchemes() {
        val shadeUrl = OpenHikesReliefResourceProvider.shadingUrlTemplate(MapReliefStyle.LIGHT, "r1_g0")
            .replace("{z}", "14")
            .replace("{x}", "8780")
            .replace("{y}", "5714")
        val labelUrl = OpenHikesReliefResourceProvider.contourLabelsUrlTemplate(
            MapReliefStyle.DARK,
            DistanceUnit.IMPERIAL,
            "r2_g1"
        )
            .replace("{z}", "14")
            .replace("{x}", "8780")
            .replace("{y}", "5714")

        assertThat(OpenHikesReliefResourceProvider.parseUrl(shadeUrl)).isEqualTo(
            OpenHikesReliefResourceProvider.ParsedReliefRequest.Shading(
                tile = markedTile,
                style = MapReliefStyle.LIGHT
            )
        )
        assertThat(OpenHikesReliefResourceProvider.parseUrl(labelUrl)).isEqualTo(
            OpenHikesReliefResourceProvider.ParsedReliefRequest.ContourLabels(
                tile = markedTile,
                style = MapReliefStyle.DARK,
                unit = ReliefContours.Unit.FEET
            )
        )
        assertThat(OpenHikesReliefResourceProvider.parseUrl("https://tile.openstreetmap.org/14/8780/5714.png"))
            .isNull()
        assertThat(OpenHikesReliefResourceProvider.parseUrl("openhikes-relief://shade/bad/r1/14/8780/5714.png"))
            .isNull()
        assertThat(OpenHikesReliefResourceProvider.parseUrl("openhikes-relief://shade/light/r1/14/999999/5714.png"))
            .isNull()
    }

    @Test
    fun mapsWholePartialUnshadedAndUnavailableAnswersToMapResourceLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = FakeTileNetworkPolicy(allowInteractive = false)
        val heights = syntheticHeights(markedTile)
        var nextAnswer: ReliefHeightsAnswer = ReliefHeightsAnswer.Heights(heights)
        var lastAllowNetwork: Boolean? = null
        val source = object : ReliefSquaresSource {
            override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
                lastAllowNetwork = allowNetwork
                return nextAnswer
            }

            override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = nextAnswer

            override suspend fun holdsSquares(tile: TileAddress): Boolean = false
        }
        val missingTiles = MissingReliefTiles()
        val provider = OpenHikesReliefResourceProvider(
            reliefSquaresSource = source,
            renderer = OpenHikesReliefTileRenderer(),
            tileNetworkPolicy = policy,
            missingTiles = missingTiles,
            retries = LiveMapTileRetries(TestClock()),
            defaultDispatcher = dispatcher
        )

        val shadeUrl = "openhikes-relief://shade/light/r1_g0/14/8780/5714.png"
        assertThat(provider.acceptsUrl(shadeUrl)).isTrue()
        assertThat(provider.acceptsUrl("https://example.com/1/0/0.png")).isFalse()

        val wholeLoad = provider.loadUrl(shadeUrl)
        assertThat(wholeLoad).isInstanceOf(MapResourceLoad.Bytes::class.java)
        assertThat((wholeLoad as MapResourceLoad.Bytes).mustRevalidate).isFalse()
        assertThat(wholeLoad.bytes).isNotEmpty()
        assertThat(lastAllowNetwork).isFalse()
        assertThat(missingTiles.takeNoted()).isFalse()

        nextAnswer = ReliefHeightsAnswer.Unavailable(partial = heights)
        val partialLoad = provider.loadUrl(shadeUrl)
        assertThat(partialLoad).isInstanceOf(MapResourceLoad.Bytes::class.java)
        assertThat((partialLoad as MapResourceLoad.Bytes).mustRevalidate).isTrue()
        assertThat(partialLoad.expires).isNotNull()
        assertThat(missingTiles.takeNoted()).isTrue()

        nextAnswer = ReliefHeightsAnswer.Unavailable(partial = null)
        val failedLoad = provider.loadUrl(shadeUrl)
        assertThat(failedLoad).isInstanceOf(MapResourceLoad.Failed::class.java)
        assertThat((failedLoad as MapResourceLoad.Failed).reason).isEqualTo(MapResourceError.Connection)
        assertThat(missingTiles.takeNoted()).isTrue()

        nextAnswer = ReliefHeightsAnswer.Unshaded
        val unshadedLoad = provider.loadUrl(shadeUrl)
        assertThat(unshadedLoad).isInstanceOf(MapResourceLoad.NoContent::class.java)
        assertThat(missingTiles.takeNoted()).isFalse()
    }

    @Test
    fun aTileMissingSomeOfItsSquaresIsAskedForAgainBeforeItIsDrawnWithWhatThereIs() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val retries = LiveMapTileRetries(clock)
        backgroundScope.launch { retries.keepInSight() }
        var reads = 0
        val provider = OpenHikesReliefResourceProvider(
            reliefSquaresSource = object : ReliefSquaresSource {
                override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
                    reads++
                    return ReliefHeightsAnswer.Unavailable(partial = syntheticHeights(tile))
                }

                override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = heights(tile, false)

                override suspend fun holdsSquares(tile: TileAddress): Boolean = false
            },
            renderer = OpenHikesReliefTileRenderer(),
            tileNetworkPolicy = FakeTileNetworkPolicy(allowInteractive = true),
            missingTiles = MissingReliefTiles(),
            retries = retries,
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )

        val load = provider.loadUrl("openhikes-relief://shade/light/r1_g0/14/8780/5714.png")

        assertThat(reads).isEqualTo(2)
        assertThat(testScheduler.currentTime).isEqualTo(TileBackoff.FIRST_DELAY_MS)
        assertThat((load as MapResourceLoad.Bytes).mustRevalidate).isTrue()
    }

    @Test
    fun aPictureHearsAtOnceThatATileFailedAndTheLiveMapDoesNotCountItAsMissing() = runTest {
        var reads = 0
        val missingTiles = MissingReliefTiles()
        val provider = OpenHikesReliefResourceProvider(
            reliefSquaresSource = object : ReliefSquaresSource {
                override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
                    reads++
                    return ReliefHeightsAnswer.Unavailable(partial = syntheticHeights(tile))
                }

                override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = heights(tile, false)

                override suspend fun holdsSquares(tile: TileAddress): Boolean = false
            },
            renderer = OpenHikesReliefTileRenderer(),
            tileNetworkPolicy = FakeTileNetworkPolicy(allowInteractive = true),
            missingTiles = missingTiles,
            retries = LiveMapTileRetries(TestClock()),
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        val revision = OpenHikesVectorSourceSpec(1L, 0L, null, null, 15, 15, isPicture = true).reliefRevision
        val templates = listOf(
            OpenHikesReliefResourceProvider.shadingUrlTemplate(MapReliefStyle.LIGHT, revision),
            OpenHikesReliefResourceProvider.contourLabelsUrlTemplate(
                MapReliefStyle.LIGHT,
                DistanceUnit.METRIC,
                revision
            )
        )

        templates.forEach { template ->
            val url = template.replace("{z}", "14").replace("{x}", "8780").replace("{y}", "5714")
            assertThat(provider.loadUrl(url)).isInstanceOf(MapResourceLoad.Failed::class.java)
        }

        assertThat(reads).isEqualTo(templates.size)
        assertThat(testScheduler.currentTime).isEqualTo(0L)
        assertThat(missingTiles.takeNoted()).isFalse()
    }

    private fun syntheticHeights(tile: TileAddress): ReliefHeights {
        val side = 32
        val margin = 4
        val width = side + 2 * margin
        val values = FloatArray(width * width) { index ->
            val row = index / width
            1100f - row * 12f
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

    private class FakeTileNetworkPolicy(allowInteractive: Boolean) : TileNetworkPolicy {
        private val allowed = MutableStateFlow(allowInteractive)
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = allowInteractive))
        override val allowsInteractiveRequests: StateFlow<Boolean> = allowed
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value, simulatesOffline = !allowed.value)
    }
}

/** Whether relief was noted as missing since the last call, as the live map finds out when a connection returns. */
internal fun MissingReliefTiles.takeNoted(): Boolean {
    val drawn = live
    live = MissingMapTiles()
    drawn.connectionCameBack()
    return drawn.areDue.value
}
