package app.openhikes.core.network

import app.openhikes.core.model.HikeLinkAnswer
import app.openhikes.core.model.HikeLinkKey
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpHikeLinkPublisherTest {
    private lateinit var server: MockWebServer
    private lateinit var elsewhere: MockWebServer
    private val key = checkNotNull(HikeLinkKey.parse("0123456789abcdef".repeat(4)))
    private val document = """{"format":"openhikes.share"}""".toByteArray()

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

    private fun TestScope.publisher(conditions: TileNetworkConditions = TileNetworkConditions(isOnline = true)) =
        HttpHikeLinkPublisher(
            httpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
            tileNetworkPolicy = FixedPolicy(conditions),
            baseUrl = server.url("/").toString(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

    @Test
    fun aSaveSendsTheDocumentAndTheKeyToTheLinksOwnAddress() = runTest {
        server.enqueue(MockResponse(code = 201))

        assertThat(publisher().publish(key, document)).isEqualTo(HikeLinkAnswer.DONE)

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("PUT")
        assertThat(request.url.encodedPath).isEqualTo("/api/hikes/ebNqj4YnC5iVeK4bgJgUgA")
        assertThat(request.url.query).isNull()
        assertThat(request.headers["Authorization"]).isEqualTo("Bearer ${key.value}")
        assertThat(request.headers["Content-Length"]).isEqualTo("${document.size}")
        assertThat(request.body?.utf8()).isEqualTo(document.decodeToString())
    }

    @Test
    fun aStopSendsTheKeyAndNothingElse() = runTest {
        server.enqueue(MockResponse(code = 204))

        assertThat(publisher().stop(key)).isEqualTo(HikeLinkAnswer.DONE)

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("DELETE")
        assertThat(request.url.encodedPath).isEqualTo("/api/hikes/ebNqj4YnC5iVeK4bgJgUgA")
        assertThat(request.headers["Authorization"]).isEqualTo("Bearer ${key.value}")
        assertThat(request.body?.size ?: 0).isEqualTo(0)
    }

    @Test
    fun mixedStopsDistinguishGoneLinksFromRefusalsAndTemporaryFailures() = runTest {
        val site = publisher()
        val answers = mapOf(
            410 to HikeLinkAnswer.GONE,
            403 to HikeLinkAnswer.REFUSED,
            404 to HikeLinkAnswer.UNAVAILABLE,
            405 to HikeLinkAnswer.UNAVAILABLE,
            409 to HikeLinkAnswer.UNAVAILABLE,
            204 to HikeLinkAnswer.DONE,
            408 to HikeLinkAnswer.UNAVAILABLE,
            425 to HikeLinkAnswer.UNAVAILABLE,
            429 to HikeLinkAnswer.BUSY,
            503 to HikeLinkAnswer.UNAVAILABLE
        )
        for ((status, answer) in answers) {
            val stopKey = checkNotNull(HikeLinkKey.parse(status.toString().padStart(64, '0')))
            server.enqueue(MockResponse(code = status))
            assertWithMessage("$status").that(site.stop(stopKey)).isEqualTo(answer)
            val request = server.takeRequest()
            assertThat(request.method).isEqualTo("DELETE")
            assertThat(request.url.encodedPath).isEqualTo("/api/hikes/${stopKey.linkId.value}")
        }
    }

    @Test
    fun everyStatusTheSiteAnswersIsRead() = runTest {
        val answers = mapOf(
            200 to HikeLinkAnswer.DONE,
            403 to HikeLinkAnswer.REFUSED,
            404 to HikeLinkAnswer.UNAVAILABLE,
            405 to HikeLinkAnswer.UNAVAILABLE,
            409 to HikeLinkAnswer.REFUSED,
            411 to HikeLinkAnswer.REFUSED,
            410 to HikeLinkAnswer.GONE,
            413 to HikeLinkAnswer.REFUSED,
            422 to HikeLinkAnswer.REFUSED,
            429 to HikeLinkAnswer.BUSY,
            500 to HikeLinkAnswer.UNAVAILABLE,
            503 to HikeLinkAnswer.UNAVAILABLE
        )
        for ((status, answer) in answers) {
            server.enqueue(MockResponse(code = status))
            assertWithMessage("$status").that(publisher().publish(key, document)).isEqualTo(answer)
        }
    }

    @Test
    fun aRedirectNeverTakesTheKeyAnywhere() = runTest {
        elsewhere.enqueue(MockResponse(code = 201))
        val away = elsewhere.url("/").toString()
        server.enqueue(MockResponse.Builder().code(307).addHeader("Location", away).build())

        assertThat(publisher().publish(key, document)).isEqualTo(HikeLinkAnswer.UNAVAILABLE)
        assertThat(elsewhere.requestCount).isEqualTo(0)
    }

    @Test
    fun aLostAnswerIsUnavailable() = runTest {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        assertThat(publisher().publish(key, document)).isEqualTo(HikeLinkAnswer.UNAVAILABLE)
    }

    @Test
    fun nothingIsSentOfflineOrUnderDataSaver() = runTest {
        val offline = publisher(TileNetworkConditions(isOnline = false))
        val saving = publisher(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))

        assertThat(offline.publish(key, document)).isEqualTo(HikeLinkAnswer.OFFLINE)
        assertThat(offline.stop(key)).isEqualTo(HikeLinkAnswer.OFFLINE)
        assertThat(saving.publish(key, document)).isEqualTo(HikeLinkAnswer.DATA_SAVER)
        assertThat(server.requestCount).isEqualTo(0)
    }

    private class FixedPolicy(private val current: TileNetworkConditions) : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(current)
        override val allowsInteractiveRequests: StateFlow<Boolean> =
            MutableStateFlow(decide(TileNetworkPurpose.INTERACTIVE).isAllowed)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, current)
    }
}
