package app.openhikes.core.map

import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Instant as JavaInstant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.junit.Test
import org.maplibre.compose.resource.MapResourceKind

class MapHttpResourcesTest {
    private lateinit var server: MockWebServer
    private val responses = ArrayDeque<MockResponse>()
    private val clock = TestClock(JavaInstant.parse("2026-12-18T10:00:00Z"))
    private val keys = MapProviderKeys(stadiaApiKey = "demo-key", thunderforestApiKey = "demo-key")

    /** Calls that fail before reaching the server, as with a connection lost on the way. */
    private val connectionsToLose = AtomicInteger(0)

    /** When set, the server holds each request until it is let go. */
    private var heldRequests: CountDownLatch? = null
    private val requestArrived = CompletableDeferred<Unit>()

    @Before
    fun startServer() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requestArrived.complete(Unit)
                    heldRequests?.await()
                    return responses.removeFirstOrNull() ?: MockResponse.Builder().code(500).build()
                }
            }
            start()
        }
    }

    @After
    fun stopServer() {
        heldRequests?.countDown()
        server.close()
    }

    @Test
    fun aResourceComesWithTheCacheHeadersMapLibreKeepsItBy() = runTest {
        responses += okResponse(etag = "\"v1\"", maxAgeSeconds = 3_600)

        val load = resources().load(MapHttpRequest(OSM_TILE))

        load as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 3_600.seconds)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aCopyMapLibreDrewWhileStillFreshIsAnsweredWithoutTheNetwork() = runTest {
        val fresh = MapHttpRequest(OSM_TILE, priorEtag = "\"v1\"", priorExpires = now() + 1.days)

        val load = resources().load(fresh)

        assertThat(load).isInstanceOf(MapHttpLoad.NotModified::class.java)
        assertThat((load as MapHttpLoad.NotModified).expires).isEqualTo(now() + 1.days)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun anExpiredCopyIsRevalidatedWithItsValidators() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val expired = MapHttpRequest(OSM_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = resources().load(expired)

        assertThat((load as MapHttpLoad.NotModified).expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
    }

    @Test
    fun aCopyMapLibreCouldNotDrawComesBackWithItsBytesWhenUnchanged() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val stale = MapHttpRequest(
            url = OSM_TILE,
            priorEtag = "\"v1\"",
            priorExpires = now() - 1.days,
            priorData = BODY
        )

        val load = resources().load(stale)

        load as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
    }

    @Test
    fun aTileTheServerHasNoneOfIsDrawnEmptyButAMissingStyleIsAnError() = runTest {
        responses += MockResponse.Builder().code(404).build()
        responses += MockResponse.Builder().code(404).build()

        val tile = resources().load(MapHttpRequest(OSM_TILE))
        val style = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat(tile).isInstanceOf(MapHttpLoad.NoContent::class.java)
        assertThat((style as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.NOT_FOUND)
    }

    @Test
    fun aRefusalIsReportedOnceAndNeverTakenForALostConnection() = runTest {
        responses += MockResponse.Builder().code(403).build()
        responses += MockResponse.Builder().code(401).build()

        val tile = resources().load(MapHttpRequest(THUNDERFOREST_TILE))
        val style = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat((tile as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat((style as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        // A refusal stands: neither is asked again.
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aRateLimitedTileSaysWhenToAskAgain() = runTest {
        responses += MockResponse.Builder().code(429).addHeader("Retry-After", "120").build()

        val load = resources().load(MapHttpRequest(OSM_TILE))

        load as MapHttpLoad.Failed
        assertThat(load.reason).isEqualTo(MapHttpLoad.Reason.RATE_LIMIT)
        assertThat(load.retryAfter).isEqualTo(now() + 120.seconds)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aTileWhoseConnectionIsLostFailsAsALostConnectionAndIsAskedOnce() = runTest {
        connectionsToLose.set(Int.MAX_VALUE)

        val load = resources().load(MapHttpRequest(OSM_TILE))

        assertThat((load as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.CONNECTION)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aStyleIsAskedAgainAfterServerErrorsUntilItLoads() = runTest {
        responses += MockResponse.Builder().code(503).build()
        responses += MockResponse.Builder().code(503).build()
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun glyphsWhoseConnectionWasLostAreAskedAgain() = runTest {
        connectionsToLose.set(2)
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs))

        assertThat((load as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun withRequestsNotAllowedARequestWaitsAndGoesOutOnceTheyAre() = runTest {
        val policy = MutablePolicy(allowed = false)
        responses += okResponse()
        val resources = resources(policy = policy)

        val load = async { resources.load(MapHttpRequest(OSM_TILE)) }
        runCurrent()

        assertThat(load.isCompleted).isFalse()
        assertThat(server.requestCount).isEqualTo(0)

        policy.allow()
        runCurrent()

        assertThat((load.await() as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aRequestMapLibreDropsStopsDownloading() = runTest {
        val held = CountDownLatch(1).also { heldRequests = it }
        // The download blocks a thread of its own, as in the app, so only cancelling the call can end it.
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { pool ->
            val resources = resources(ioDispatcher = pool)

            val loading = launch(pool) { resources.load(MapHttpRequest(OSM_TILE)) }
            requestArrived.await()
            loading.cancelAndJoin()

            // The server still holds its answer: the request ended because the call was cancelled.
            assertThat(loading.isCancelled).isTrue()
            assertThat(held.count).isEqualTo(1)
        }
    }

    @Test
    fun aKeyedHostIsAskedNothingWithoutPro() = runTest {
        responses += okResponse()
        val locked = resources(entitlement = ProEntitlement.NOT_ENTITLED)

        val stadia = locked.load(MapHttpRequest(STADIA_TILE))
        val thunderforest = locked.load(MapHttpRequest(THUNDERFOREST_TILE))
        val openStreetMap = locked.load(MapHttpRequest(OSM_TILE))

        assertThat((stadia as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat((thunderforest as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat(openStreetMap).isInstanceOf(MapHttpLoad.Bytes::class.java)
        // Only OpenStreetMap was asked: the free map draws, and no keyed host hears of the hiker.
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aBuildWithoutKeysAsksKeyedHostsNothing() = runTest {
        val keyless = resources(keys = MapProviderKeys.Empty)

        assertThat(keyless.accepts(STADIA_TILE)).isTrue()
        assertThat(keyless.load(MapHttpRequest(STADIA_TILE))).isInstanceOf(MapHttpLoad.Failed::class.java)
        assertThat(keyless.load(MapHttpRequest(THUNDERFOREST_TILE))).isInstanceOf(MapHttpLoad.Failed::class.java)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun noFailureNamesTheKeyItsRequestCarried() = runTest {
        responses += MockResponse.Builder().code(403).build()
        responses += MockResponse.Builder().code(429).build()
        responses += MockResponse.Builder().code(503).build()
        val resources = resources()
        val failures = buildList {
            repeat(3) { add(resources.load(MapHttpRequest(THUNDERFOREST_TILE))) }
            connectionsToLose.set(1)
            add(resources.load(MapHttpRequest(THUNDERFOREST_TILE)))
            add(resources(entitlement = ProEntitlement.NOT_ENTITLED).load(MapHttpRequest(THUNDERFOREST_TILE)))
        }

        assertThat(failures).hasSize(5)
        failures.forEach { failure ->
            assertThat((failure as MapHttpLoad.Failed).message).doesNotContain("demo-key")
        }
    }

    @Test
    fun onlyWebAddressesAreTaken() = runTest {
        val resources = resources()

        assertThat(resources.accepts(OSM_TILE)).isTrue()
        assertThat(resources.accepts("http://tile.example.org/1/2/3.png")).isTrue()
        assertThat(resources.accepts("openhikes-glyphs://v1/OpenHikes%20Sans/0-255.pbf")).isFalse()
        assertThat(resources.accepts("asset://style.json")).isFalse()
    }

    private fun TestScope.resources(
        policy: TileNetworkPolicy = MutablePolicy(allowed = true),
        keys: MapProviderKeys = this@MapHttpResourcesTest.keys,
        entitlement: ProEntitlement = ProEntitlement.ENTITLED,
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
    ) = MapHttpResources(
        fetcher = MapHttpFetcher(
            httpClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (connectionsToLose.getAndUpdate { (it - 1).coerceAtLeast(0) } > 0) {
                        throw IOException("Connection lost")
                    }
                    // Every provider host is answered by the local server; nothing leaves the machine.
                    val request = chain.request()
                    val local = server.url(request.url.encodedPath).newBuilder()
                        .encodedQuery(request.url.encodedQuery)
                        .build()
                    chain.proceed(request.newBuilder().url(local).build())
                }
                .build(),
            clock = clock,
            ioDispatcher = ioDispatcher
        ),
        tileNetworkPolicy = policy,
        mapProviderKeys = keys,
        entitlement = { entitlement }
    )

    private fun okResponse(etag: String = "\"v1\"", maxAgeSeconds: Int = 86_400): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader("ETag", etag)
        .addHeader("Cache-Control", "max-age=$maxAgeSeconds")
        .body(Buffer().write(BODY))
        .build()

    private fun now(): Instant = Instant.fromEpochMilliseconds(clock.nowEpochMillis())

    /** Network conditions a test turns on, as Android's would when a connection comes back. */
    private class MutablePolicy(allowed: Boolean) : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = allowed))
        override val allowsInteractiveRequests = MutableStateFlow(allowed)

        fun allow() {
            conditions.value = TileNetworkConditions(isOnline = true)
            allowsInteractiveRequests.value = true
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    private companion object {
        val BODY = "map-resource".encodeToByteArray()
        const val OSM_TILE = "https://tile.openstreetmap.org/15/17000/11000.png"
        const val OPENFREEMAP_STYLE = "https://tiles.openfreemap.org/styles/liberty"
        const val OPENFREEMAP_GLYPHS = "https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf"
        const val STADIA_TILE = "https://tiles.stadiamaps.com/tiles/outdoors/15/17000/11000.png?api_key=demo-key"
        const val THUNDERFOREST_TILE = "https://tile.thunderforest.com/outdoors/15/17000/11000.png?apikey=demo-key"
    }
}
