package app.openhikes.core.map

import app.openhikes.core.data.FileKeptTileStore
import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.RouteCoordinate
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeptRasterTilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val responses = ArrayDeque<MockResponse>()
    private val hike = HikeId("hike")
    private val clock = TestClock(JavaInstant.parse("2026-12-18T10:00:00Z"))
    private val nearKey = KeptTileKey(KeptTileSource.THUNDERFOREST_OUTDOORS, z = 15, x = 17_000, y = 11_000)
    private val nearUrl = "https://tile.thunderforest.com/outdoors/15/17000/11000.png?apikey=demo-key"
    private val farUrl = "https://tile.thunderforest.com/outdoors/15/1/1.png?apikey=demo-key"
    private val refusalScope = TestScope()
    private val refusals = MapTileRefusalWatch(clock, refusalScope).apply {
        onMapShown(MapStyleId.THUNDERFOREST_OUTDOORS, requestsAllowed = true)
    }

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

        val load = tiles(keeper).load(MapHttpRequest(nearUrl))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        load as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(TILE_BYTES)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 3_600.seconds)
        assertThat(keeper.keeps.single().bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aTileFarFromTheHikeIsDrawnButNotKept() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += tileResponse()

        val load = tiles(keeper).load(MapHttpRequest(farUrl))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat(keeper.keeps).isEmpty()
    }

    @Test
    fun aFreshCachedTileAsksNothingOfTheNetworkAndNothingOfMapLibresCache() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        val fresh = MapHttpRequest(nearUrl, priorEtag = "\"v1\"", priorExpires = now() + 1.days)

        val load = tiles(keeper).load(fresh)

        assertThat(load).isInstanceOf(MapHttpLoad.NotModified::class.java)
        assertThat(server.requestCount).isEqualTo(0)
        // MapLibre's cache is its own database: the tile is kept once MapLibre asks for it again.
        assertThat(keeper.keeps).isEmpty()
    }

    @Test
    fun aFreshCachedTileAnotherHikeKeepsIsClaimedWithNoBytes() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey), kept = mutableMapOf(nearKey to TILE_BYTES))
        val fresh = MapHttpRequest(nearUrl, priorEtag = "\"v1\"", priorExpires = now() + 1.days)

        tiles(keeper).load(fresh)

        assertThat(keeper.keeps.single().key).isEqualTo(nearKey)
        assertThat(keeper.keeps.single().bytes).isNull()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun anExpiredTileNearTheHikeNotKeptYetComesBackWholeInTheOneRequest() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += tileResponse(etag = "\"v2\"")
        val expired = MapHttpRequest(nearUrl, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = tiles(keeper).load(expired)

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(server.takeRequest().headers["If-None-Match"]).isNull()
        assertThat(keeper.keeps.single().bytes).isEqualTo(TILE_BYTES)
    }

    @Test
    fun anExpiredTileKeptAlreadyIsRevalidatedWithItsValidators() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey), kept = mutableMapOf(nearKey to TILE_BYTES))
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val expired = MapHttpRequest(nearUrl, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = tiles(keeper).load(expired)

        assertThat(load).isInstanceOf(MapHttpLoad.NotModified::class.java)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(keeper.freshCopies).isEmpty()
    }

    @Test
    fun aFreshDownloadOfAKeptTileReplacesItWithNoHikeSelectedAndTheSwitchOff() = runTest {
        val keeper = FakeKeeper(claimable = emptySet(), switchOn = false, kept = mutableMapOf(nearKey to OLD_BYTES))
        responses += tileResponse()
        val tiles = tiles(keeper)

        assertThat(tiles.accepts(nearUrl)).isTrue()
        tiles.load(MapHttpRequest(nearUrl))

        assertThat(keeper.freshCopies.single().key).isEqualTo(nearKey)
        assertThat(keeper.freshCopies.single().bytes).isEqualTo(TILE_BYTES)
        assertThat(keeper.keeps).isEmpty()
    }

    @Test
    fun withNoSignalAKeptTileAnswersAndNothingIsAsked() = runTest {
        val keeper = FakeKeeper(claimable = emptySet(), kept = mutableMapOf(nearKey to TILE_BYTES))

        val load = tiles(keeper, online = false).load(MapHttpRequest(nearUrl))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun withNoSignalAndNothingKeptTheTileFails() = runTest {
        val load = tiles(FakeKeeper(claimable = emptySet()), online = false).load(MapHttpRequest(nearUrl))

        assertThat(load).isInstanceOf(MapHttpLoad.Failed::class.java)
        assertThat((load as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.CONNECTION)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aServerErrorFallsBackToTheKeptTile() = runTest {
        val keeper = FakeKeeper(claimable = emptySet(), kept = mutableMapOf(nearKey to TILE_BYTES))
        responses += MockResponse.Builder().code(503).build()

        val load = tiles(keeper).load(MapHttpRequest(nearUrl))

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aRevalidatedTileComesBackWithTheBytesMapLibreCouldNotDrawAndIsKept() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey))
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val stale = MapHttpRequest(
            url = nearUrl,
            priorEtag = "\"v1\"",
            priorExpires = now() - 1.days,
            priorData = TILE_BYTES
        )

        val load = tiles(keeper).load(stale)

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(keeper.keeps.single().bytes).isEqualTo(TILE_BYTES)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theMapGetsItsTileWhileTheStoreIsStillBusyWriting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = GatedStore(FileKeptTileStore(root = tempFolder.newFolder("kept"), ioDispatcher = dispatcher))
        val route = listOf(RouteCoordinate(46.0, 7.0), RouteCoordinate(46.001, 7.0))
        val keeper = BrowsedTileKeeper(
            store = store,
            switchSetting = MutableStateFlow(true),
            selectedHikeId = MutableStateFlow(hike),
            routeOf = { MutableStateFlow(route) },
            onKeptStylesChanged = {},
            isLibraryDurable = { true },
            scope = backgroundScope,
            defaultDispatcher = dispatcher
        )
        runCurrent()
        val key = KeptTileKey.containing(KeptTileSource.THUNDERFOREST_OUTDOORS, 15, GeoCoordinate(46.0005, 7.0))
        val url = "https://tile.thunderforest.com/outdoors/15/${key.x}/${key.y}.png?apikey=demo-key"
        assertThat(keeper.claimingHike(key)).isEqualTo(hike)
        responses += tileResponse()

        val load = tiles(KeptRasterTileKeeper.of(keeper)).load(MapHttpRequest(url))
        runCurrent()

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
        assertThat(store.usage.value.tileCount(hike)).isEqualTo(0)

        store.gate.complete(Unit)
        runCurrent()

        assertThat(store.usage.value.tileCount(hike)).isEqualTo(1)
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

    @Test
    fun whileProIsLockedAProStylesTilesAreNeitherKeptNorAnswered() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey), switchOn = true, kept = mutableMapOf(nearKey to TILE_BYTES))
        val locked = tiles(keeper, online = false, entitlement = { ProEntitlement.NOT_ENTITLED })

        assertThat(locked.accepts(nearUrl)).isFalse()
        val load = locked.load(MapHttpRequest(nearUrl))

        assertThat(load).isInstanceOf(MapHttpLoad.Failed::class.java)
        assertThat(keeper.keeps).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)
        // Nothing kept is deleted: the tiles stay for when Pro is back.
        assertThat(keeper.kept).containsKey(nearKey)
    }

    @Test
    fun keptTilesOfALapsedProStyleAnswerAgainWhenProComesBack() = runTest {
        var entitlement = ProEntitlement.ENTITLED
        val keeper = FakeKeeper(claimable = emptySet(), kept = mutableMapOf(nearKey to TILE_BYTES))
        val tiles = tiles(keeper, online = false, entitlement = { entitlement })

        assertThat(tiles.load(MapHttpRequest(nearUrl))).isInstanceOf(MapHttpLoad.Bytes::class.java)

        entitlement = ProEntitlement.NOT_ENTITLED
        assertThat(tiles.accepts(nearUrl)).isFalse()
        assertThat(tiles.load(MapHttpRequest(nearUrl))).isInstanceOf(MapHttpLoad.Failed::class.java)

        entitlement = ProEntitlement.ENTITLED
        val back = tiles.load(MapHttpRequest(nearUrl))
        assertThat((back as MapHttpLoad.Bytes).bytes).isEqualTo(TILE_BYTES)
    }

    @Test
    fun whileProIsStillBeingAskedAChosenProStyleKeepsAsBefore() = runTest {
        // Play has not answered yet: the map draws the chosen style, and so this answers for it.
        val keeper = FakeKeeper(claimable = emptySet(), switchOn = true)

        assertThat(tiles(keeper, entitlement = { ProEntitlement.UNKNOWN }).accepts(nearUrl)).isTrue()
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aKeptMapIsHeardAsRefusedOnlyWhenItsServerRefusesItNeverWhenOffline() = runTest {
        val keeper = FakeKeeper(claimable = setOf(nearKey), kept = mutableMapOf(nearKey to TILE_BYTES))

        // With no signal the kept tiles answer, nothing is asked, and nothing is heard.
        val offline = tiles(keeper, online = false)
        repeat(10) { assertThat(offline.load(MapHttpRequest(nearUrl))).isInstanceOf(MapHttpLoad.Bytes::class.java) }
        assertThat(server.requestCount).isEqualTo(0)
        assertThat(refusals.refusedStyleIds.value).isEmpty()

        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { responses += MockResponse.Builder().code(403).build() }
        val online = tiles(keeper)
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { online.load(MapHttpRequest(nearUrl)) }
        refusalScope.advanceTimeBy(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        refusalScope.runCurrent()

        assertThat(refusals.refusedStyleIds.value).containsExactly(MapStyleId.THUNDERFOREST_OUTDOORS)
    }

    private fun TestScope.tiles(
        keeper: KeptRasterTileKeeper,
        online: Boolean = true,
        entitlement: () -> ProEntitlement = { ProEntitlement.ENTITLED }
    ) = KeptRasterTiles(
        keeper = keeper,
        fetcher = MapHttpFetcher(
            tileClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    // Every provider host is answered by the local server; nothing leaves the machine.
                    val request = chain.request()
                    val local = server.url(request.url.encodedPath).newBuilder()
                        .encodedQuery(request.url.encodedQuery)
                        .build()
                    chain.proceed(request.newBuilder().url(local).build())
                }
                .build(),
            clock = clock,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            refusalWatch = refusals
        ),
        tileNetworkPolicy = stubPolicy(online),
        mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key", thunderforestApiKey = "demo-key"),
        entitlement = entitlement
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

    private class Offered(val key: KeptTileKey, val bytes: ByteArray?)

    /** Records what is queued for keeping, as [BrowsedTileKeeper] queues it, without writing. */
    private inner class FakeKeeper(
        private val claimable: Set<KeptTileKey>,
        private val switchOn: Boolean = true,
        val kept: MutableMap<KeptTileKey, ByteArray> = mutableMapOf()
    ) : KeptRasterTileKeeper {
        val keeps = mutableListOf<Offered>()
        val freshCopies = mutableListOf<Offered>()

        override fun isSwitchOn(): Boolean = switchOn

        override fun holds(source: KeptTileSource): Boolean = kept.keys.any { it.source == source }

        override fun claimingHike(key: KeptTileKey): HikeId? = hike.takeIf { key in claimable }

        override fun isKept(key: KeptTileKey): Boolean = key in kept

        override fun offerKeep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?) {
            keeps += Offered(key, bytes)
        }

        override fun offerFreshCopy(key: KeptTileKey, bytes: ByteArray) {
            if (key in kept) freshCopies += Offered(key, bytes)
        }

        override suspend fun read(key: KeptTileKey): ByteArray? = kept[key]
    }

    /** A store whose every claim waits for [gate], as one behind a slow disk would. */
    private class GatedStore(private val inner: FileKeptTileStore) : KeptTileStore by inner {
        val gate = CompletableDeferred<Unit>()

        override suspend fun keep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?): KeepTileOutcome {
            gate.await()
            return inner.keep(hikeId, key, bytes)
        }
    }

    private companion object {
        val TILE_BYTES = "png-tile".encodeToByteArray()
        val OLD_BYTES = "older-png-tile".encodeToByteArray()
    }
}
