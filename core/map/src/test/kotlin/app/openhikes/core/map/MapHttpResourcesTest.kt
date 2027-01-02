package app.openhikes.core.map

import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant as JavaInstant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.maplibre.compose.resource.MapResourceKind

@OptIn(ExperimentalCoroutinesApi::class)
class MapHttpResourcesTest {
    private lateinit var server: MockWebServer
    private val responses = ArrayDeque<MockResponse>()
    private val clock = TestClock(JavaInstant.parse("2026-12-18T10:00:00Z"))

    /** Calls that fail before reaching the server, as with a connection lost on the way. */
    private val connectionsToLose = AtomicInteger(0)

    /** When set, the server holds each request until it is let go. */
    private var heldRequests: CountDownLatch? = null
    private val requestArrived = CompletableDeferred<Unit>()

    /** The path of each request the server answered, in the order they came. */
    private val arrivedPaths = CopyOnWriteArrayList<String>()

    /** The virtual time, in milliseconds, at which each call left the client, sent or lost. */
    private val callTimes = mutableListOf<Long>()

    /** What the map hears of refused tiles from every answer the server gives. */
    private val refusalScope = TestScope()
    private val refusals = MapTileRefusalWatch(clock, refusalScope)

    @Before
    fun startServer() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    arrivedPaths += request.url.encodedPath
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
    fun openStreetMapTilesRequireRevalidationAtMaxAge() = runTest {
        responses += okResponse(etag = "\"v1\"", cacheControl = "max-age=3600, stale-if-error=604800")

        val load = resources().load(MapHttpRequest(OSM_TILE))

        load as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 3_600.seconds)
        assertThat(load.mustRevalidate).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun anUpstreamCachedOpenStreetMapTileKeepsItsRemainingFreshness() = runTest {
        val upstreamCopy = MockResponse.Builder()
            .code(200)
            .addHeader("Cache-Control", "max-age=3600")
            .addHeader("Date", "Fri, 18 Dec 2026 09:59:50 GMT")
            .addHeader("Age", "3500")
            .body(Buffer().write(BODY))
            .build()
        responses += upstreamCopy
        responses += upstreamCopy
        val resources = resources()

        val osm = resources.load(MapHttpRequest(OSM_TILE)) as MapHttpLoad.Bytes
        val openFreeMap = resources.load(MapHttpRequest(OPENFREEMAP_TILE)) as MapHttpLoad.Bytes

        assertThat(osm.expires).isEqualTo(now() + 100.seconds)
        assertThat(osm.mustRevalidate).isTrue()
        assertThat(openFreeMap.expires).isEqualTo(now() + 3_600.seconds)
    }

    @Test
    fun theExpiryOverrideAppliesOnlyToTilesFromTheExactOpenStreetMapHost() = runTest {
        val requests = listOf(
            MapHttpRequest(OPENFREEMAP_TILE),
            MapHttpRequest("https://a.tile.openstreetmap.org/15/17000/11000.png"),
            MapHttpRequest("https://tile.openstreetmap.org.example.com/15/17000/11000.png"),
            MapHttpRequest(OSM_TILE, kind = MapResourceKind.Image)
        )
        val resources = resources()

        for (request in requests) {
            responses += okResponse(cacheControl = "max-age=60")

            val load = resources.load(request) as MapHttpLoad.Bytes

            assertThat(load.mustRevalidate).isFalse()
            assertThat(load.expires).isEqualTo(now() + 60.seconds)
        }
    }

    @Test
    fun aCopyMapLibreDrewWhileStillFreshIsAskedAboutOnlyOnceItExpires() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val fresh = MapHttpRequest(OPENFREEMAP_TILE, priorEtag = "\"v1\"", priorExpires = now() + 1.days)

        val load = async { resources().load(fresh) }
        advanceTimeBy(1.days - 1.seconds)

        // As MapLibre's own loader: nothing is asked, and nothing answered, before the copy expires.
        assertThat(load.isCompleted).isFalse()
        assertThat(server.requestCount).isEqualTo(0)

        advanceTimeBy(2.seconds)

        assertThat(load.await()).isInstanceOf(MapHttpLoad.NotModified::class.java)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
    }

    @Test
    fun aDrawnCopyWhoseServerSaysItMustBeRevalidatedComesBackWholeWithTheFlag() = runTest {
        // "Not modified" cannot carry must-revalidate to MapLibre's cache, which would store the copy
        // as drawable offline past its expiry; the copy is asked for whole instead.
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60, must-revalidate").build()
        responses += okResponse(cacheControl = "max-age=60, must-revalidate")
        val drawn = MapHttpRequest(OPENFREEMAP_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = resources().load(drawn)

        load as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.mustRevalidate).isTrue()
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(server.takeRequest().headers["If-None-Match"]).isNull()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun anOpenStreetMap304WithoutCachedBytesComesBackWholeWithTheFlag() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        responses += okResponse(cacheControl = "max-age=60")
        val drawn = MapHttpRequest(OSM_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = resources().load(drawn) as MapHttpLoad.Bytes

        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.mustRevalidate).isTrue()
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(server.takeRequest().headers["If-None-Match"]).isNull()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun anUnexpected304OnTheFullRetryCannotMakeAnOpenStreetMapCopyUsable() = runTest {
        val unexpected = MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        responses += unexpected
        responses += unexpected
        val drawn = MapHttpRequest(OSM_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = resources().load(drawn)

        assertThat((load as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun noCacheIsNotReadAsMustRevalidateAsMapLibreNeverReadIt() = runTest {
        responses += okResponse(cacheControl = "no-cache, max-age=60")

        val load = resources().load(MapHttpRequest(OPENFREEMAP_TILE))

        assertThat((load as MapHttpLoad.Bytes).mustRevalidate).isFalse()
    }

    @Test
    fun anExpiredCopyIsRevalidatedWithItsValidators() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val expired = MapHttpRequest(OPENFREEMAP_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days)

        val load = resources().load(expired)

        assertThat((load as MapHttpLoad.NotModified).expires).isEqualTo(now() + 60.seconds)
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
    }

    @Test
    fun aRevalidationCarriesOneValidatorAsMapLibresOwnTransportSent() = runTest {
        responses += MockResponse.Builder().code(304).build()
        responses += MockResponse.Builder().code(304).build()
        val modified = Instant.parse("2026-12-01T08:00:00Z")
        val resources = resources()

        resources.load(
            MapHttpRequest(OPENFREEMAP_TILE, priorEtag = "\"v1\"", priorModified = modified, priorExpires = now())
        )
        resources.load(MapHttpRequest(OPENFREEMAP_TILE, priorModified = modified, priorExpires = now()))

        // The ETag when there is one, else the date: never both.
        val withEtag = server.takeRequest().headers
        assertThat(withEtag["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(withEtag["If-Modified-Since"]).isNull()
        assertThat(server.takeRequest().headers["If-Modified-Since"]).isEqualTo("Tue, 1 Dec 2026 08:00:00 GMT")
    }

    @Test
    fun aTileCutOffMidDownloadFailsAsALostConnectionAndIsAskedOnce() = runTest {
        responses += MockResponse.Builder()
            .code(200)
            .body(Buffer().write(ByteArray(64 * 1024)))
            .onResponseBody(SocketEffect.CloseSocket())
            .build()

        val load = resources().load(MapHttpRequest(OSM_TILE))

        assertThat((load as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.CONNECTION)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aTileAnsweredWithNoContentIsDrawnEmpty() = runTest {
        responses += MockResponse.Builder().code(204).addHeader("Cache-Control", "max-age=60").build()

        val load = resources().load(MapHttpRequest(OSM_TILE))

        assertThat((load as MapHttpLoad.NoContent).expires).isEqualTo(now() + 60.seconds)
    }

    @Test
    fun anExpiredOpenStreetMapCopyWaitsForRevalidationAndComesBackWithItsBytesWhenUnchanged() = runTest {
        responses += MockResponse.Builder().code(304).addHeader("Cache-Control", "max-age=60").build()
        val policy = MutablePolicy(allowed = false)
        val stale = MapHttpRequest(
            url = OSM_TILE,
            priorEtag = "\"v1\"",
            priorExpires = now() - 1.days,
            priorData = BODY
        )

        val pending = async { resources(policy).load(stale) }
        runCurrent()
        assertThat(pending.isCompleted).isFalse()
        assertThat(server.requestCount).isEqualTo(0)

        policy.set(allowed = true)
        val load = pending.await() as MapHttpLoad.Bytes
        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.etag).isEqualTo("\"v1\"")
        assertThat(load.expires).isEqualTo(now() + 60.seconds)
        assertThat(load.mustRevalidate).isTrue()
        assertThat(server.takeRequest().headers["If-None-Match"]).isEqualTo("\"v1\"")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun anAlreadyStaleOpenStreetMap304DoesNotRestartTheFreshnessWindow() = runTest {
        responses += MockResponse.Builder()
            .code(304)
            .addHeader("Cache-Control", "max-age=60")
            .addHeader("Date", "Fri, 18 Dec 2026 09:58:00 GMT")
            .build()
        val stale = MapHttpRequest(OSM_TILE, priorEtag = "\"v1\"", priorExpires = now() - 1.days, priorData = BODY)

        val load = resources().load(stale) as MapHttpLoad.Bytes

        assertThat(load.bytes).isEqualTo(BODY)
        assertThat(load.expires).isEqualTo(now() - 60.seconds)
        assertThat(load.mustRevalidate).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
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
    fun anAnswerTooLongIsAFailureThatIsNotAskedAgain() = runTest {
        responses += spaces(MapHttpResponse.MAX_BODY_BYTES + 1)
        responses += spaces(MapHttpResponse.MAX_BODY_BYTES + 1)
        responses += spaces(MapHttpResponse.MAX_BODY_BYTES)

        val tile = resources().load(MapHttpRequest(OPENFREEMAP_TILE))
        val style = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat((tile as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat((style as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.OTHER)
        assertThat(server.requestCount).isEqualTo(2)

        val atTheLimit = resources().load(MapHttpRequest(OPENFREEMAP_TILE)) as MapHttpLoad.Bytes
        assertThat(atTheLimit.bytes.size.toLong()).isEqualTo(MapHttpResponse.MAX_BODY_BYTES)
    }

    @Test
    fun aRefusalIsReportedOnceAndNeverTakenForALostConnection() = runTest {
        responses += MockResponse.Builder().code(403).build()
        responses += MockResponse.Builder().code(401).build()

        val tile = resources().load(MapHttpRequest(OSM_TILE))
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

    @Test
    fun withRequestsNotAllowedARequestWaitsAndGoesOutOnceTheyAre() = runTest {
        val policy = MutablePolicy(allowed = false)
        responses += okResponse()
        val resources = resources(policy = policy)

        val load = async { resources.load(MapHttpRequest(OSM_TILE)) }
        runCurrent()

        assertThat(load.isCompleted).isFalse()
        assertThat(server.requestCount).isEqualTo(0)

        policy.set(allowed = true)
        runCurrent()

        assertThat((load.await() as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun dataSaverHoldsEveryRequestEvenWhenNothingElseWatchesTheNetwork() = runTest {
        // Built while on Wi-Fi; then Data Saver on a metered network, with no one collecting the flow.
        val policy = AndroidLikePolicy(backgroundScope, TileNetworkConditions(isOnline = true))
        policy.change(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))
        assertThat(policy.allowsInteractiveRequests.value).isTrue()
        responses += okResponse()
        val resources = resources(policy = policy)

        val load = async { resources.load(MapHttpRequest(OSM_TILE)) }
        advanceTimeBy(1.hours)

        assertThat(load.isCompleted).isFalse()
        assertThat(server.requestCount).isEqualTo(0)

        // Data Saver off: the parked request goes out by itself, with no new request from the map.
        policy.change(TileNetworkConditions(isOnline = true, isMetered = true))
        runCurrent()

        assertThat((load.await() as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun noConnectionHoldsEveryRequestEvenWhenNothingElseWatchesTheNetwork() = runTest {
        val policy = AndroidLikePolicy(backgroundScope, TileNetworkConditions(isOnline = true))
        policy.change(TileNetworkConditions(isOnline = false))
        responses += okResponse()
        val resources = resources(policy = policy)

        val load = async { resources.load(MapHttpRequest(OSM_TILE)) }
        advanceTimeBy(1.hours)

        // Nothing went out to fail as a lost connection, which would leave the tile blank.
        assertThat(load.isCompleted).isFalse()
        assertThat(callTimes).isEmpty()

        policy.change(TileNetworkConditions(isOnline = true))
        runCurrent()

        assertThat((load.await() as MapHttpLoad.Bytes).bytes).isEqualTo(BODY)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aRequestWaitingForTheNetworkEndsWithNothingSentWhenMapLibreDropsIt() = runTest {
        val policy = MutablePolicy(allowed = false)
        val resources = resources(policy = policy)

        val load = launch { resources.load(MapHttpRequest(OSM_TILE)) }
        runCurrent()
        // The hiker switched to another map: MapLibre drops the request.
        load.cancelAndJoin()
        policy.set(allowed = true)
        runCurrent()

        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun serverErrorsAreAskedAgainOnMapLibresOwnSchedule() = runTest {
        repeat(10) { responses += MockResponse.Builder().code(503).build() }
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        // After a second three times, then 2, 4, 8 … seconds, with no cap short of MapLibre's.
        assertThat(callTimes).containsExactlyElementsIn(
            listOf(0L, 1, 2, 3, 5, 9, 17, 33, 65, 129, 257).map { it * 1_000 }
        ).inOrder()
    }

    @Test
    fun aServerCanExtendTheWaitForAStyleButCannotShortenItsBackoff() = runTest {
        responses += MockResponse.Builder().code(503).addHeader("Retry-After", "3600").build()
        responses += MockResponse.Builder().code(503).addHeader("Retry-After", "invalid").build()
        val resetAt = (now() + 1.hours).epochSeconds
        responses += MockResponse.Builder().code(503).addHeader("x-rate-limit-reset", resetAt.toString()).build()
        responses += MockResponse.Builder().code(503).addHeader("Retry-After", "1").build()
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat(callTimes).containsExactly(0L, 3_600_000L, 3_601_000L, 3_602_000L, 3_604_000L).inOrder()
    }

    @Test
    fun droppingGlyphsCancelsTheWaitUntilTheServersRetryDate() = runTest {
        val retryDate = MapHttpFetcher.httpDate(now() + 1.hours)
        responses += MockResponse.Builder().code(503).addHeader("Retry-After", retryDate).build()
        responses += okResponse()

        val load = launch { resources().load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs)) }
        advanceTimeBy(1.hours - 1.milliseconds)
        assertThat(load.isActive).isTrue()
        load.cancelAndJoin()
        advanceTimeBy(1.hours)

        assertThat(callTimes).containsExactly(0L)
    }

    @Test
    fun aTileIsAskedOnlyOnceEvenWhenTheServerSuggestsARetry() = runTest {
        responses += MockResponse.Builder().code(503).addHeader("Retry-After", "3600").build()
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OSM_TILE))

        assertThat((load as MapHttpLoad.Failed).reason).isEqualTo(MapHttpLoad.Reason.SERVER)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aLostConnectionIsAskedAgainOnMapLibresOwnSchedule() = runTest {
        connectionsToLose.set(8)
        responses += okResponse()

        val load = resources().load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs))

        assertThat(load).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat(callTimes).containsExactlyElementsIn(
            listOf(0L, 1, 3, 7, 15, 31, 63, 127, 255).map { it * 1_000 }
        ).inOrder()
    }

    @Test
    fun aLostConnectionIsAskedAgainAsSoonAsTheNetworkComesBack() = runTest {
        connectionsToLose.set(5)
        responses += okResponse()
        val policy = MutablePolicy(allowed = true)
        val resources = resources(policy = policy)

        val load = async { resources.load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs)) }
        // Lost at 0, 1, 3, 7 and 15 seconds: the next try would wait until 31.
        advanceTimeBy(20.seconds)
        policy.set(allowed = false)
        advanceTimeBy(5.seconds)
        policy.set(allowed = true)
        runCurrent()

        assertThat(load.await()).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat(callTimes).containsExactly(0L, 1_000L, 3_000L, 7_000L, 15_000L, 25_000L).inOrder()
    }

    @Test
    fun aRateLimitIsHonouredForAsLongAsTheServerAsks() = runTest {
        responses += MockResponse.Builder().code(429).addHeader("Retry-After", "3600").build()
        responses += okResponse()

        val load = async { resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style)) }
        advanceTimeBy(1.hours - 1.milliseconds)

        assertThat(server.requestCount).isEqualTo(1)

        assertThat(load.await()).isInstanceOf(MapHttpLoad.Bytes::class.java)
        assertThat(callTimes).containsExactly(0L, 3_600_000L).inOrder()
    }

    @Test
    fun aRateLimitUntilADateIsHonoured() = runTest {
        val twoHoursOn = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            JavaInstant.ofEpochMilli((now() + 2.hours).toEpochMilliseconds()).atZone(ZoneOffset.UTC)
        )
        responses += MockResponse.Builder().code(429).addHeader("Retry-After", twoHoursOn).build()
        responses += okResponse()

        resources().load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs))

        assertThat(callTimes).containsExactly(0L, 7_200_000L).inOrder()
    }

    @Test
    fun aRateLimitResetIsHonouredWhenNoRetryAfterIsGiven() = runTest {
        val resetAt = (now() + 3.hours).epochSeconds
        responses += MockResponse.Builder().code(429).addHeader("x-rate-limit-reset", resetAt.toString()).build()
        responses += okResponse()

        resources().load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style))

        assertThat(callTimes).containsExactly(0L, 10_800_000L).inOrder()
    }

    @Test
    fun aRetryWaitingItsTurnEndsWhenMapLibreDropsTheRequest() = runTest {
        repeat(5) { responses += MockResponse.Builder().code(503).build() }
        val resources = resources()

        val load = launch { resources.load(MapHttpRequest(OPENFREEMAP_STYLE, kind = MapResourceKind.Style)) }
        advanceTimeBy(1_500.milliseconds)
        load.cancelAndJoin()
        advanceTimeBy(1.hours)

        assertThat(server.requestCount).isEqualTo(2)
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
    fun aTileOfANewAreaGoesBeforeARevalidationMapLibreMarkedLow() = runTest {
        val held = CountDownLatch(1).also { heldRequests = it }
        repeat(3) { responses += okResponse() }
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { pool ->
            val resources = resources(ioDispatcher = pool, maxConcurrentRequests = 1)

            val first = async { resources.load(MapHttpRequest(OSM_TILE)) }
            requestArrived.await()
            // Queued in this order: the glyphs MapLibre only revalidates, then a tile it needs.
            val revalidation = async {
                resources.load(MapHttpRequest(OPENFREEMAP_GLYPHS, kind = MapResourceKind.Glyphs, lowPriority = true))
            }
            runCurrent()
            val tile = async { resources.load(MapHttpRequest(OPENFREEMAP_TILE)) }
            runCurrent()
            held.countDown()

            listOf(first, revalidation, tile).forEach { it.await() }
            assertThat(arrivedPaths).containsExactly(OSM_PATH, OPENFREEMAP_TILE_PATH, OPENFREEMAP_GLYPHS_PATH).inOrder()
        }
    }

    @Test
    fun aMapWhoseServerRefusesItsTilesIsHeardAsRefusedUntilATileComesThrough() = runTest {
        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { responses += MockResponse.Builder().code(403).build() }
        responses += okResponse()
        val resources = resources()
        refusals.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)

        repeat(MapTileRefusalWatch.REFUSALS_TO_TELL) { resources.load(MapHttpRequest(osmTile(it))) }
        letRefusalsHold(MapTileRefusalWatch.TELL_HOLD_MILLIS)
        assertThat(refusals.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)

        resources.load(MapHttpRequest(OSM_TILE))
        assertThat(refusals.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun noLostConnectionServerErrorMissingTileOrHeldRequestIsEverHeardAsARefusal() = runTest {
        val resources = resources()
        refusals.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        connectionsToLose.set(10)
        repeat(10) { resources.load(MapHttpRequest(osmTile(it))) }
        repeat(10) { responses += MockResponse.Builder().code(503).build() }
        repeat(10) { resources.load(MapHttpRequest(osmTile(it))) }
        repeat(10) { responses += MockResponse.Builder().code(404).build() }
        repeat(10) { resources.load(MapHttpRequest(osmTile(it))) }
        // With no connection, or Data Saver, nothing is sent, so nothing is answered.
        val offline = resources(policy = MutablePolicy(allowed = false))
        val held = List(10) { async { offline.load(MapHttpRequest(osmTile(it))) } }
        advanceTimeBy(1.hours)

        assertThat(held.none { it.isCompleted }).isTrue()
        held.forEach { it.cancel() }
        letRefusalsHold(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(server.requestCount).isEqualTo(20)
        assertThat(refusals.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun aBurstOfRateLimitsIsNoRefusedMapButRateLimitsThatGoOnAre() = runTest {
        responses += okResponse()
        repeat(20) { responses += MockResponse.Builder().code(429).addHeader("Retry-After", "1").build() }
        val resources = resources()
        refusals.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)
        resources.load(MapHttpRequest(OSM_TILE))

        // Panning fast over a map that drew: tile after tile limited within seconds of each other.
        repeat(10) {
            resources.load(MapHttpRequest(osmTile(it)))
            letRefusalsHold(1_000)
        }
        assertThat(refusals.refusedStyleIds.value).isEmpty()

        // Still limited, with nothing let through, once the hold has passed since the first.
        letRefusalsHold(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        resources.load(MapHttpRequest(osmTile(11)))
        letRefusalsHold(MapTileRefusalWatch.TELL_HOLD_MILLIS)

        assertThat(refusals.refusedStyleIds.value).containsExactly(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aRefusedRevalidationOfATileMapLibreAlreadyDrewIsNotHeard() = runTest {
        repeat(10) { responses += MockResponse.Builder().code(403).build() }
        val resources = resources()
        refusals.onMapShown(MapStyleId.OSM_RASTER, requestsAllowed = true)

        // A map drawing from MapLibre's own cache: it only asks whether each copy changed.
        repeat(10) {
            resources.load(MapHttpRequest(osmTile(it), priorEtag = "\"v1\"", priorExpires = now() - 1.days))
        }

        letRefusalsHold(MapTileRefusalWatch.RATE_LIMIT_HOLD_MILLIS)
        assertThat(server.requestCount).isEqualTo(10)
        assertThat(refusals.refusedStyleIds.value).isEmpty()
    }

    @Test
    fun onlyWebAddressesAreTaken() = runTest {
        val resources = resources()

        assertThat(resources.accepts(OSM_TILE)).isTrue()
        assertThat(resources.accepts("http://tile.example.org/1/2/3.png")).isTrue()
        assertThat(resources.accepts("openhikes-glyphs://v1/OpenHikes%20Sans/0-255.pbf")).isFalse()
        assertThat(resources.accepts("asset://style.json")).isFalse()
    }

    /** Time passes for the refusal watch: on the clock it reads and the one its check waits on. */
    private fun letRefusalsHold(millis: Long) {
        clock.advanceBy(Duration.ofMillis(millis))
        refusalScope.advanceTimeBy(millis)
        refusalScope.runCurrent()
    }

    private fun TestScope.resources(
        policy: TileNetworkPolicy = MutablePolicy(allowed = true),
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        maxConcurrentRequests: Int = MapHttpFetcher.MAX_CONCURRENT_REQUESTS
    ) = MapHttpResources(
        fetcher = MapHttpFetcher(
            tileClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    synchronized(callTimes) { callTimes += testScheduler.currentTime }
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
            ioDispatcher = ioDispatcher,
            maxConcurrentRequests = maxConcurrentRequests,
            refusalWatch = refusals
        ),
        tileNetworkPolicy = policy
    )

    private fun okResponse(etag: String = "\"v1\"", cacheControl: String = "max-age=86400"): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("ETag", etag)
            .addHeader("Cache-Control", cacheControl)
            .body(Buffer().write(BODY))
            .build()

    /** [count] spaces, a few KB until OkHttp unpacks them: the limit counts what it is given then. */
    private fun spaces(count: Long): MockResponse {
        val packed = Buffer()
        val block = ByteArray(1024) { ' '.code.toByte() }
        GzipSink(packed).buffer().use { sink ->
            repeat((count / block.size).toInt()) { sink.write(block) }
            sink.write(block, 0, (count % block.size).toInt())
        }
        return MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(packed).build()
    }

    private fun now(): Instant = Instant.fromEpochMilliseconds(clock.nowEpochMillis())

    private fun osmTile(index: Int): String = "https://tile.openstreetmap.org/15/17000/$index.png"

    /** Network conditions a test changes, as Android's would, with the flow following them at once. */
    private class MutablePolicy(allowed: Boolean) : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = allowed))
        override val allowsInteractiveRequests = MutableStateFlow(allowed)

        fun set(allowed: Boolean) {
            conditions.value = TileNetworkConditions(isOnline = allowed)
            allowsInteractiveRequests.value = allowed
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    /**
     * Built as the app's policy is: [decide] reads Android's answer now, while the flows are
     * `WhileSubscribed`, so with no one collecting them they hold what they last saw, and catch up
     * only once collected again.
     */
    private class AndroidLikePolicy(scope: CoroutineScope, initial: TileNetworkConditions) : TileNetworkPolicy {
        private val android = MutableStateFlow(initial)

        override val conditions: StateFlow<TileNetworkConditions> =
            android.stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), initial)

        override val allowsInteractiveRequests: StateFlow<Boolean> = android
            .map { TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, it).isAllowed }
            .stateIn(
                scope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, initial).isAllowed
            )

        fun change(now: TileNetworkConditions) {
            android.value = now
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, android.value)

        private companion object {
            const val STOP_TIMEOUT_MILLIS = 5_000L
        }
    }

    private companion object {
        val BODY = "map-resource".encodeToByteArray()
        const val OSM_TILE = "https://tile.openstreetmap.org/15/17000/11000.png"
        const val OPENFREEMAP_STYLE = "https://tiles.openfreemap.org/styles/liberty"
        const val OPENFREEMAP_GLYPHS = "https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf"
        const val OPENFREEMAP_TILE = "https://tiles.openfreemap.org/planet/20261214_190122_pt/14/8780/5714.pbf"
        const val OSM_PATH = "/15/17000/11000.png"
        const val OPENFREEMAP_TILE_PATH = "/planet/20261214_190122_pt/14/8780/5714.pbf"
        const val OPENFREEMAP_GLYPHS_PATH = "/fonts/Noto%20Sans%20Regular/0-255.pbf"
    }
}
