package app.openhikes.core.network

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpNwsWeatherAlertSourceTest {
    private lateinit var server: MockWebServer
    private val denver = GeoCoordinate(latitude = 39.739236, longitude = -104.990251)
    private val salzburg = GeoCoordinate(latitude = 47.674, longitude = 13.019)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun asksForThePointRoundedToFourDecimalsAndDecodesTheWarnings() = runTest {
        server.enqueue(
            MockResponse(
                code = 200,
                body = """
                    {"features":[{"properties":{"id":"urn:oid:1","status":"Actual","messageType":"Alert",
                     "severity":"Extreme","event":"Blizzard Warning","senderName":"NWS Boulder CO"}}]}
                """.trimIndent()
            )
        )

        val alerts = source(online = true).fetchAlerts(denver)
        val request = server.takeRequest()

        assertThat(request.url.encodedPath).isEqualTo("/alerts/active")
        assertThat(request.url.queryParameter("point")).isEqualTo("39.7392,-104.9903")
        assertThat(request.headers["Accept"]).isEqualTo("application/geo+json")
        val warning = (alerts as WeatherAlerts.Active).alerts.single()
        assertThat(warning.summary).isEqualTo("Blizzard Warning")
        assertThat(warning.severity).isEqualTo(WeatherAlertSeverity.EXTREME)
        assertThat(warning.source).isEqualTo("NWS Boulder CO")
    }

    @Test
    fun aPlaceNoAuthorityCoversIsUnavailableWithoutSendingItAnywhere() = runTest {
        assertThat(source(online = true).fetchAlerts(salzburg)).isEqualTo(WeatherAlerts.Unavailable)
        // Even offline, an uncovered place is simply not watched.
        assertThat(source(online = false).fetchAlerts(salzburg)).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aPointNwsCallsOutOfBoundsIsUnavailable() = runTest {
        server.enqueue(
            MockResponse(
                code = 400,
                body = """
                    {"title":"Invalid Parameter","status":400,
                     "detail":"Parameter \"point\" is invalid: out of bounds"}
                """.trimIndent()
            )
        )

        assertThat(source(online = true).fetchAlerts(GeoCoordinate(45.5, -73.6))).isEqualTo(WeatherAlerts.Unavailable)
    }

    @Test
    fun offlineOrDataSaverAndServerFailuresThrowInsteadOfReadingAsClear() = runTest {
        val offline = runCatching { source(online = false).fetchAlerts(denver) }
        assertThat(offline.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(server.requestCount).isEqualTo(0)

        server.enqueue(MockResponse(code = 503, body = "busy"))
        val busy = runCatching { source(online = true).fetchAlerts(denver) }
        assertThat(busy.exceptionOrNull()).isInstanceOf(IOException::class.java)

        server.enqueue(MockResponse(code = 400, body = """{"detail":"Parameter \"limit\" is invalid"}"""))
        val rejected = runCatching { source(online = true).fetchAlerts(denver) }
        assertThat(rejected.exceptionOrNull()).isInstanceOf(IOException::class.java)

        server.enqueue(MockResponse(code = 200, body = "<html>maintenance</html>"))
        val garbled = runCatching { source(online = true).fetchAlerts(denver) }
        assertThat(garbled.exceptionOrNull()).isInstanceOf(IOException::class.java)
    }

    @Test
    fun cancellingAlertRequestBeforeHeadersAndMidBodyCancelsOkHttpCall() = runBlocking {
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            for (stalled in listOf(
                StalledHttpServer.stallBeforeHeaders(),
                StalledHttpServer.stallMidBody("{\"features\":[".encodeToByteArray(), totalLength = 256)
            )) {
                stalled.use {
                    val canceled = AtomicBoolean(false)
                    val alertSource = HttpNwsWeatherAlertSource(
                        httpClient = OkHttpClient.Builder()
                            .readTimeout(60, TimeUnit.SECONDS)
                            .eventListener(
                                object : EventListener() {
                                    override fun canceled(call: Call) {
                                        canceled.set(true)
                                    }
                                }
                            )
                            .build(),
                        tileNetworkPolicy = FakePolicy(online = true),
                        endpointUrl = stalled.url("/alerts/active"),
                        ioDispatcher = ioDispatcher
                    )
                    val job = async(ioDispatcher) { alertSource.fetchAlerts(denver) }
                    assertThat(stalled.started.await(5, TimeUnit.SECONDS)).isTrue()
                    job.cancel()
                    val failure = withTimeout(5_000L) {
                        runCatching { job.await() }.exceptionOrNull()
                    }
                    assertThat(failure).isInstanceOf(CancellationException::class.java)
                    assertThat(canceled.get()).isTrue()
                }
            }
        }
    }

    private fun kotlinx.coroutines.test.TestScope.source(online: Boolean) = HttpNwsWeatherAlertSource(
        httpClient = OkHttpClient(),
        tileNetworkPolicy = FakePolicy(online = online),
        endpointUrl = server.url("/alerts/active").toString(),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
    )

    private class FakePolicy(private val online: Boolean) : TileNetworkPolicy {
        private val currentConditions = TileNetworkConditions(isOnline = online)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(currentConditions)
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(online)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, currentConditions, simulatesOffline = !online)
    }
}
