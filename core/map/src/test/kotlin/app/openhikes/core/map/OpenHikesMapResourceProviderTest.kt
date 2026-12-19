package app.openhikes.core.map

import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.OpenHikesUserAgent
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.di.NetworkProvidesModule
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant as JavaInstant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad

/**
 * The seam MapLibre loads everything through: every request the map makes of a third-party host,
 * of every kind, goes out through the app's own client and says it comes from OpenHikes.
 */
class OpenHikesMapResourceProviderTest {
    private lateinit var server: MockWebServer
    private val responses = ArrayDeque<MockResponse>()
    private val buildInfo = AppBuildInfo(versionName = "1.4.0", versionCode = 14)
    private val keys = MapProviderKeys(stadiaApiKey = "demo-key", thunderforestApiKey = "demo-key")

    @Before
    fun startServer() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    responses.removeFirstOrNull() ?: MockResponse.Builder().code(500).build()
            }
            start()
        }
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun everyRequestTheMapMakesOfAThirdPartyHostSaysItComesFromOpenHikes() = runTest {
        val userAgent = OpenHikesUserAgent.build(buildInfo)
        // With Auto-Save Tiles off and on: the keyed maps' tiles then go through the kept-tiles path.
        for (keepingSwitchOn in listOf(false, true)) {
            val provider = provider(keepingSwitchOn = keepingSwitchOn)
            for ((url, kind) in MAP_REQUESTS) {
                responses += okResponse()

                assertWithMessage(url).that(provider.accepts(url)).isTrue()
                val load = provider.loadFromWeb(MapHttpRequest(url, kind)).toMapResourceLoad()

                assertWithMessage(url).that(load).isInstanceOf(MapResourceLoad.Bytes::class.java)
                val sent = server.takeRequest()
                assertWithMessage(url).that(sent.url.encodedPath).isEqualTo(url.toHttpUrl().encodedPath)
                assertWithMessage(url).that(sent.headers[OpenHikesUserAgent.HEADER_NAME]).isEqualTo(userAgent)
            }
        }
        assertThat(server.requestCount).isEqualTo(2 * MAP_REQUESTS.size)
    }

    @Test
    fun aRefusedTileReachesTheMapAsARefusalAndNotAsALostConnection() = runTest {
        for (keepingSwitchOn in listOf(false, true)) {
            val provider = provider(keepingSwitchOn = keepingSwitchOn)
            for (url in listOf(OSM_TILE, THUNDERFOREST_TILE)) {
                responses += MockResponse.Builder().code(403).build()
                responses += MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()

                val refused = provider.loadFromWeb(MapHttpRequest(url)).toMapResourceLoad()
                val limited = provider.loadFromWeb(MapHttpRequest(url)).toMapResourceLoad()

                refused as MapResourceLoad.Failed
                limited as MapResourceLoad.Failed
                assertWithMessage(url).that(refused.reason).isEqualTo(MapResourceError.Other)
                assertWithMessage(url).that(limited.reason).isEqualTo(MapResourceError.RateLimit)
                assertWithMessage(url).that(limited.retryAfter).isNotNull()
            }
        }
    }

    @Test
    fun theAppsOwnSchemesAreAnsweredOnThePhone() = runTest {
        val provider = provider(keepingSwitchOn = false)

        for (url in listOf(RELIEF_TILE, GLYPHS)) {
            assertThat(provider.accepts(url)).isTrue()
            assertThat(provider.acceptsUrl(url)).isTrue()
        }
        assertThat(provider.acceptsUrl(OSM_TILE)).isFalse()
        assertThat(server.requestCount).isEqualTo(0)
    }

    private fun TestScope.provider(keepingSwitchOn: Boolean): OpenHikesMapResourceProvider {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(JavaInstant.parse("2026-12-18T10:00:00Z"))
        val policy = OnlinePolicy()
        // The client the map's requests go through in the app, its answers coming from the local
        // server whatever the host: nothing leaves the machine.
        val httpClient = NetworkProvidesModule.provideTileOkHttpClient(buildInfo).newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val local = server.url(request.url.encodedPath).newBuilder()
                    .encodedQuery(request.url.encodedQuery)
                    .build()
                chain.proceed(request.newBuilder().url(local).build())
            }
            .build()
        val fetcher = MapHttpFetcher(httpClient = httpClient, clock = clock, ioDispatcher = dispatcher)
        val entitlement = { ProEntitlement.ENTITLED }
        return OpenHikesMapResourceProvider(
            relief = OpenHikesReliefResourceProvider(
                reliefSquaresSource = NoReliefSquares,
                renderer = OpenHikesReliefTileRenderer(),
                tileNetworkPolicy = policy,
                defaultDispatcher = dispatcher
            ),
            glyphs = OpenHikesGlyphResourceProvider(rasterizer = { _, _ -> null }, defaultDispatcher = dispatcher),
            web = MapHttpResources(
                fetcher = fetcher,
                tileNetworkPolicy = policy,
                mapProviderKeys = keys,
                entitlement = entitlement
            ),
            rasterTiles = KeptRasterTiles(
                keeper = SwitchOnlyKeeper(keepingSwitchOn),
                fetcher = fetcher,
                tileNetworkPolicy = policy,
                mapProviderKeys = keys,
                entitlement = entitlement
            )
        )
    }

    private fun okResponse(): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader("Cache-Control", "max-age=3600")
        .body(Buffer().write("map-resource".encodeToByteArray()))
        .build()

    private class OnlinePolicy : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = true))
        override val allowsInteractiveRequests = MutableStateFlow(true)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    /** Auto-Save Tiles on or off, with no hike selected and nothing kept. */
    private class SwitchOnlyKeeper(private val switchOn: Boolean) : KeptRasterTileKeeper {
        override fun isSwitchOn(): Boolean = switchOn

        override fun holds(source: KeptTileSource): Boolean = false

        override fun claimingHike(key: KeptTileKey): HikeId? = null

        override fun isKept(key: KeptTileKey): Boolean = false

        override fun offerKeep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?) = Unit

        override fun offerFreshCopy(key: KeptTileKey, bytes: ByteArray) = Unit

        override suspend fun read(key: KeptTileKey): ByteArray? = null
    }

    private object NoReliefSquares : ReliefSquaresSource {
        override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer =
            ReliefHeightsAnswer.Unshaded

        override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer = ReliefHeightsAnswer.Unshaded

        override suspend fun holdsSquares(tile: TileAddress): Boolean = false
    }

    private companion object {
        const val OSM_TILE = "https://tile.openstreetmap.org/15/17000/11000.png"
        const val THUNDERFOREST_TILE = "https://tile.thunderforest.com/outdoors/15/17000/11000.png?apikey=demo-key"
        const val RELIEF_TILE = "openhikes-relief://shade/light/r1_g0/14/8780/5714.png"
        const val GLYPHS = "openhikes-glyphs://v1/OpenHikes%20Sans/0-255.pbf"

        /** Every kind of request each map not drawn on the phone makes, by the URLs its style names. */
        val MAP_REQUESTS: List<Pair<String, MapResourceKind>> = listOf(
            OSM_TILE to MapResourceKind.Tile,
            "https://tiles.openfreemap.org/styles/liberty" to MapResourceKind.Style,
            "https://tiles.openfreemap.org/planet" to MapResourceKind.Source,
            "https://tiles.openfreemap.org/planet/20261214_190122_pt/14/8780/5714.pbf" to MapResourceKind.Tile,
            "https://tiles.openfreemap.org/natural_earth/ne2sr/5/16/11.png" to MapResourceKind.Tile,
            "https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.json" to MapResourceKind.SpriteJson,
            "https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.png" to MapResourceKind.SpriteImage,
            "https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf" to MapResourceKind.Glyphs,
            "https://tiles.stadiamaps.com/tiles/outdoors/15/17000/11000.png?api_key=demo-key" to MapResourceKind.Tile,
            "https://tiles.stadiamaps.com/tiles/stamen_terrain/15/17000/11000.png?api_key=demo-key" to
                MapResourceKind.Tile,
            THUNDERFOREST_TILE to MapResourceKind.Tile
        )
    }
}
