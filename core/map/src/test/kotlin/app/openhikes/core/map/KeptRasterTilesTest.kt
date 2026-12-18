package app.openhikes.core.map

import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant as JavaInstant
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

class KeptRasterTilesTest {
    private lateinit var server: MockWebServer
    private val responses = ArrayDeque<MockResponse>()
    private val hike = HikeId("hike")
    private val clock = TestClock(JavaInstant.parse("2026-12-18T10:00:00Z"))
    private val nearKey = KeptTileKey(KeptTileSource.THUNDERFOREST_OUTDOORS, z = 15, x = 17_000, y = 11_000)
    private val nearUrl = "https://tile.thunderforest.com/outdoors/15/17000/11000.png?apikey=demo-key"
    private val farUrl = "https://tile.thunderforest.com/outdoors/15/1/1.png?apikey=demo-key"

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
    fun aTileFetchedNearTheHikeIsKeptAndAnsweredWithItsCacheHeaders() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += tileResponse(etag = "\"v1\"", maxAgeSeconds = 3_600)

        val load = tiles(keeper).load(RasterTileRequest(nearUrl))

        assertThat(load).isInstanceOf(RasterTileLoad.Bytes::class.java)
        load as RasterTileLoad.Bytes
        assertThat(load.bytes).isEqualTo(TILE_BYTES)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 3_600.seconds)
        assertThat(keeper.kept[nearKey]).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aTileFarFromTheHikeIsDrawnButNotKept() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += tileResponse()

        val load = tiles(keeper).load(RasterTileRequest(farUrl))

        assertThat(load).isInstanceOf(RasterTileLoad.Bytes::class.java)
        assertThat(keeper.kept).isEmpty()
    }

    @Test
    fun aFreshCachedTileAsksNothingOfTheNetworkAndIsKeptFromTheCache() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        val cache = AmbientTileLookup { template, z, x, y ->
            TILE_BYTES.takeIf {
                template == "https://tile.thunderforest.com/outdoors/{z}/{x}/{y}.png?apikey=demo-key" &&
                    z == nearKey.z &&
                    x == nearKey.x &&
                    y == nearKey.y
            }
        }
        val fresh = RasterTileRequest(nearUrl, priorEtag = "\"v1\"", priorExpires = now() + 1.days)

        val load = tiles(keeper, cache = cache).load(fresh)

        assertThat(load).isInstanceOf(RasterTileLoad.NotModified::class.java)
        assertThat(server.requestCount).isEqualTo(0)
        assertThat(keeper.kept[nearKey]).isEqualTo(TILE_BYTES)
    }

    @Test
    fun withNoSignalAKeptTileAnswersAndNothingIsAsked() = runTest {
        val keeper = FakeKeeper(claimable = emptySet(), kept = mutableMapOf(nearKey to TILE_BYTES))

        val load = tiles(keeper, online = false).load(RasterTileRequest(nearUrl))

        assertThat(load).isInstanceOf(RasterTileLoad.Bytes::class.java)
        assertThat((load as RasterTileLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun withNoSignalAndNothingKeptTheTileFails() = runTest {
        val load = tiles(FakeKeeper(claimable = emptySet()), online = false).load(RasterTileRequest(nearUrl))

        assertThat(load).isInstanceOf(RasterTileLoad.Failed::class.java)
        assertThat((load as RasterTileLoad.Failed).reason).isEqualTo(RasterTileLoad.Reason.CONNECTION)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aServerErrorFallsBackToTheKeptTile() = runTest {
        val keeper = FakeKeeper(claimable = emptySet(), kept = mutableMapOf(nearKey to TILE_BYTES))
        responses += MockResponse.Builder().code(503).build()

        val load = tiles(keeper).load(RasterTileRequest(nearUrl))

        assertThat((load as RasterTileLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aRevalidatedTileComesBackWithTheBytesMapLibreCouldNotDrawAndIsKept() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val stale = RasterTileRequest(
            url = nearUrl,
            priorEtag = "\"v1\"",
            priorExpires = now() - 1.days,
            priorData = TILE_BYTES
        )

        val load = tiles(keeper).load(stale)

        assertThat((load as RasterTileLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(keeper.kept[nearKey]).isEqualTo(TILE_BYTES)
    }

    @Test
    fun itTakesOverOnlyKeepingMapsAndOnlyWithSomethingToDo() = runTest {
        val idle = tiles(FakeKeeper(claimable = emptySet(), switchOn = false))
        val switchedOn = tiles(FakeKeeper(claimable = emptySet(), switchOn = true))
        val holding = tiles(
            FakeKeeper(claimable = emptySet(), switchOn = false, kept = mutableMapOf(nearKey to TILE_BYTES))
        )
        val osm = "https://tile.openstreetmap.org/15/17000/11000.png"

        assertThat(idle.accepts(nearUrl)).isFalse()
        assertThat(switchedOn.accepts(nearUrl)).isTrue()
        assertThat(holding.accepts(nearUrl)).isTrue()
        assertThat(switchedOn.accepts(osm)).isFalse()
        assertThat(switchedOn.accepts("https://tile.thunderforest.com/outdoors/15/1/1.png?apikey=other")).isFalse()
    }

    private fun TestScope.tiles(
        keeper: FakeKeeper,
        online: Boolean = true,
        cache: AmbientTileLookup = AmbientTileLookup { _, _, _, _ -> null }
    ) = KeptRasterTiles(
        keeper = keeper,
        httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                // Every provider host is answered by the local server; nothing leaves the machine.
                val request = chain.request()
                val local = server.url(request.url.encodedPath).newBuilder()
                    .encodedQuery(request.url.encodedQuery)
                    .build()
                chain.proceed(request.newBuilder().url(local).build())
            }
            .build(),
        tileNetworkPolicy = stubPolicy(online),
        mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key", thunderforestApiKey = "demo-key"),
        ambientCache = cache,
        clock = clock,
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    private fun tileResponse(etag: String = "\"v1\"", maxAgeSeconds: Int = 86_400): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("ETag", etag)
            .addHeader("Cache-Control", "max-age=$maxAgeSeconds")
            .body(Buffer().write(TILE_BYTES))
            .build()

    private fun now(): Instant = Instant.fromEpochMilliseconds(clock.nowEpochMillis())

    private fun stubPolicy(isOnline: Boolean): TileNetworkPolicy = object : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = isOnline))
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(isOnline)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    private inner class FakeKeeper(
        private val claimable: Set<KeptTileKey>,
        private val switchOn: Boolean = true,
        val kept: MutableMap<KeptTileKey, ByteArray> = mutableMapOf()
    ) : KeptRasterTileKeeper {
        override fun isSwitchOn(): Boolean = switchOn

        override fun holds(source: KeptTileSource): Boolean = kept.keys.any { it.source == source }

        override fun claimingHike(key: KeptTileKey): HikeId? = hike.takeIf { key in claimable }

        override suspend fun keep(
            hikeId: HikeId,
            key: KeptTileKey,
            bytes: ByteArray?,
            replacesStoredBytes: Boolean
        ): KeepTileOutcome = when {
            key in kept && !replacesStoredBytes -> KeepTileOutcome.ALREADY_KEPT
            bytes == null -> KeepTileOutcome.NEEDS_BYTES
            else -> {
                kept[key] = bytes
                KeepTileOutcome.KEPT
            }
        }

        override suspend fun read(key: KeptTileKey): ByteArray? = kept[key]
    }

    private companion object {
        val TILE_BYTES = "png-tile".encodeToByteArray()
    }
}
