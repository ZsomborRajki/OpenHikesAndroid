package app.openhikes.core.network

import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.SharedHikeFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpSharedHikeLinkSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var elsewhere: MockWebServer
    private val id = SharedHikeFixtures.MADE_UP_ID

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        elsewhere = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.close()
        elsewhere.close()
    }

    private fun kotlinx.coroutines.test.TestScope.source(
        conditions: TileNetworkConditions = TileNetworkConditions(isOnline = true)
    ) = HttpSharedHikeLinkSource(
        httpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
        tileNetworkPolicy = FixedPolicy(conditions),
        baseUrl = server.url("/").toString(),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
    )

    @Test
    fun asksForTheIdAloneAndReadsTheGoldenDocument() = runTest {
        server.enqueue(MockResponse(code = 200, body = SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK)))

        val load = source().load(id)

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.url.encodedPath).isEqualTo("/api/hikes/${id.value}")
        assertThat(request.url.query).isNull()
        assertThat(load).isInstanceOf(SharedHikeLoad.Loaded::class.java)
        assertThat((load as SharedHikeLoad.Loaded).hike.title).isEqualTo("Thumsee Loop")
    }

    @Test
    fun theProductionAddressIsTheSitesApi() = runTest {
        val production = HttpSharedHikeLinkSource(
            httpClient = OkHttpClient(),
            tileNetworkPolicy = FixedPolicy(TileNetworkConditions(isOnline = true)),
            baseUrl = HttpSharedHikeLinkSource.DEFAULT_BASE_URL,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        assertThat(production.documentUrl(id).toString())
            .isEqualTo("https://openhikes.app/api/hikes/${id.value}")
    }

    @Test
    fun notFoundIsALinkNoHikeHas() = runTest {
        server.enqueue(MockResponse(code = 404, body = """{"problem":"notFound"}"""))
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.NotFound)
    }

    @Test
    fun badGatewayIsADocumentNoOneCanRead() = runTest {
        server.enqueue(MockResponse(code = 502, body = """{"problem":"unreadable"}"""))
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unreadable)
    }

    @Test
    fun anyOtherStatusIsUnavailableForNow() = runTest {
        server.enqueue(MockResponse(code = 503, body = """{"problem":"unavailable"}"""))
        server.enqueue(MockResponse(code = 500))
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unavailable)
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unavailable)
    }

    @Test
    fun aDocumentTheReaderRefusesIsUnreadableAndANewerOneSaysSo() = runTest {
        val golden = SharedHikeFixtures.goldenObject(SharedHikeFixtures.DRAWN_TRAIL)
        server.enqueue(MockResponse(code = 200, body = "<html>not a document</html>"))
        server.enqueue(
            MockResponse(code = 200, body = SharedHikeFixtures.replacing(golden, "version", JsonPrimitive(2)))
        )
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unreadable)
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.NewerVersion)
    }

    @Test
    fun aBodyOverTheLimitIsNotReadWhole() = runTest {
        val tooLong = SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL) +
            " ".repeat(SharedHikeDocument.MAXIMUM_BYTES)
        server.enqueue(MockResponse(code = 200, body = tooLong))
        // A body of no declared length is cut off by the same limit while it is read.
        server.enqueue(MockResponse.Builder().code(200).chunkedBody(tooLong, maxChunkSize = 8_192).build())

        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unreadable)
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unreadable)
    }

    @Test
    fun aRedirectIsNeverFollowedAnywhere() = runTest {
        elsewhere.enqueue(
            MockResponse(code = 200, body = SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL))
        )
        val away = elsewhere.url("/api/hikes/${id.value}").toString()
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", away).build())
        server.enqueue(MockResponse.Builder().code(301).addHeader("Location", "/api/hikes/${id.value}/").build())

        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unavailable)
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unavailable)
        assertThat(elsewhere.requestCount).isEqualTo(0)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aCompressedBodyIsHeldToTheLimitAsItInflates() = runTest {
        // A few kilobytes on the wire that inflate far past 512 KiB.
        val inflated = SharedHikeFixtures.goldenText(SharedHikeFixtures.DRAWN_TRAIL) +
            " ".repeat(SharedHikeDocument.MAXIMUM_BYTES * 8)
        val compressed = Buffer().apply { GzipSink(this).buffer().use { it.writeUtf8(inflated) } }
        assertThat(compressed.size).isLessThan(SharedHikeDocument.MAXIMUM_BYTES / 64L)
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Encoding", "gzip").body(compressed).build()
        )

        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unreadable)
    }

    @Test
    fun offlineAndDataSaverSendNothing() = runTest {
        assertThat(source(TileNetworkConditions(isOnline = false)).load(id)).isEqualTo(SharedHikeLoad.Offline)
        val dataSaver = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        assertThat(source(dataSaver).load(id)).isEqualTo(SharedHikeLoad.DataSaver)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aConnectionCutOffIsUnavailable() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))
                .onResponseBody(SocketEffect.CloseSocket())
                .build()
        )
        assertThat(source().load(id)).isEqualTo(SharedHikeLoad.Unavailable)
    }

    private class FixedPolicy(private val current: TileNetworkConditions) : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(current)
        override val allowsInteractiveRequests: StateFlow<Boolean> =
            MutableStateFlow(decide(TileNetworkPurpose.INTERACTIVE).isAllowed)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, current)
    }
}
