package app.openhikes.core.map

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.common.vectortile.OpenHikesPathTileComposer
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

class OpenHikesPathTileProviderTest {
    private val tile = TileCoordinate(zoomLevel = 14, x = 8551, y = 5789)

    private val extras = tileBytes("paths", "kind" to MvtValue.Text("track"), "tracktype" to MvtValue.Text("grade1"))
    private val basemap = tileBytes("roads", "kind" to MvtValue.Text("path"), "kind_detail" to MvtValue.Text("track"))

    private fun tileBytes(layer: String, vararg properties: Pair<String, MvtValue>): ByteArray =
        MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    layer to MvtLayer(
                        name = layer,
                        features = listOf(
                            MvtFeature(
                                type = MvtGeometryType.LINE_STRING,
                                properties = properties.toMap(),
                                geometry = MvtGeometryCodec.encodeLines(
                                    listOf(listOf(MvtPoint(0, 0), MvtPoint(99, 99)))
                                )
                            )
                        )
                    )
                )
            )
        )

    private fun dashes(bytes: ByteArray): List<String?> = MapboxVectorTile.decode(bytes)
        .layers[OpenHikesPathTileComposer.OUTPUT_PATHS]?.features.orEmpty()
        .map { it.string(OpenHikesPathTileComposer.PROP_DASH) }

    private fun TestScope.provider(
        extrasProvider: VectorTileProvider,
        basemapProvider: VectorTileProvider,
        policy: TileNetworkPolicy,
        nowMs: () -> Long = { 0L }
    ) = OpenHikesPathTileProviderFactory(policy, StandardTestDispatcher(testScheduler)).create(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMaxZoom = 14,
        nowMs = nowMs
    )

    @Test
    fun drawsTheExtrasPathsWithoutReadingTheBasemap() = runTest {
        var basemapReads = 0
        val paths = provider(
            extrasProvider = { extras },
            basemapProvider = {
                basemapReads++
                basemap
            },
            policy = FakePolicy(startsOnline = true)
        )

        assertThat(dashes(paths.loadTile(tile))).containsExactly("solid")
        assertThat(basemapReads).isEqualTo(0)
    }

    @Test
    fun fallsBackToTheBasemapPathsOfflineAndAsksAgainWhenTheNetworkReturns() = runTest {
        val policy = FakePolicy(startsOnline = false)
        var extrasUp = false
        val paths = provider(
            extrasProvider = { if (extrasUp) extras else throw TileUnavailableException("offline") },
            basemapProvider = { basemap },
            policy = policy
        )

        // The basemap keeps no grade: the track is drawn in the neutral pattern.
        assertThat(dashes(paths.loadTile(tile))).containsExactly("dash_dot")

        val invalidated = mutableListOf<TileCoordinate>()
        val collecting = backgroundScope.launchCollect(paths, invalidated)
        testScheduler.runCurrent()
        assertThat(invalidated).isEmpty()
        extrasUp = true
        policy.online.value = true
        testScheduler.runCurrent()
        assertThat(invalidated).containsExactly(tile)
        assertThat(dashes(paths.loadTile(tile))).containsExactly("solid")
        collecting.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun retriesATileWhoseExtrasFailedOnlineAfterTheRetryInterval() = runTest {
        var now = 0L
        val paths = provider(
            extrasProvider = { throw TileUnavailableException("server busy") },
            basemapProvider = { basemap },
            policy = FakePolicy(startsOnline = true),
            nowMs = { now }
        )
        val invalidated = mutableListOf<TileCoordinate>()
        val collecting = backgroundScope.launchCollect(paths, invalidated)
        testScheduler.runCurrent()
        paths.loadTile(tile)

        testScheduler.advanceTimeBy(10_000L)
        assertThat(invalidated).isEmpty()
        now = ExtrasTileRetryTracker.RETRY_INTERVAL_MS + 1
        testScheduler.advanceTimeBy(10_000L)
        assertThat(invalidated).containsExactly(tile)
        collecting.cancel()
    }

    private fun CoroutineScope.launchCollect(paths: OpenHikesPathTileProvider, into: MutableList<TileCoordinate>) =
        launch { paths.collectInvalidations(isTileVisible = { true }, onInvalidate = { into += it }) }

    private class FakePolicy(startsOnline: Boolean) : TileNetworkPolicy {
        val online = MutableStateFlow(startsOnline)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(TileNetworkConditions())
        override val allowsInteractiveRequests: StateFlow<Boolean> = online
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            app.openhikes.core.model.TileNetworkPolicyEvaluator.evaluate(
                purpose = purpose,
                conditions = TileNetworkConditions(isOnline = online.value)
            )
    }
}
