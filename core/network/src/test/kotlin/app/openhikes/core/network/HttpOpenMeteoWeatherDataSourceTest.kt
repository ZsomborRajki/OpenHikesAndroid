package app.openhikes.core.network

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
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
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpOpenMeteoWeatherDataSourceTest {
    private lateinit var server: MockWebServer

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
    fun sendsExpectedOpenMeteoParametersAndDecodesForecastResponse() = runTest {
        server.enqueue(MockResponse(code = 200, body = sampleForecastBody()))

        val source = HttpOpenMeteoWeatherDataSource(
            httpClient = OkHttpClient(),
            tileNetworkPolicy = FakePolicy(online = true),
            endpointUrl = server.url("/v1/forecast").toString(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val snapshot = source.fetchReading(GeoCoordinate(47.674, 13.019))
        val request = server.takeRequest()

        assertThat(request.url.encodedPath).isEqualTo("/v1/forecast")
        assertThat(request.url.queryParameter("latitude")).isEqualTo("47.6740")
        assertThat(request.url.queryParameter("longitude")).isEqualTo("13.0190")
        assertThat(request.url.queryParameter("wind_speed_unit")).isEqualTo("ms")
        assertThat(request.url.queryParameter("timeformat")).isEqualTo("unixtime")
        assertThat(request.url.queryParameter("timezone")).isEqualTo("auto")
        assertThat(request.url.queryParameter("forecast_days")).isEqualTo("7")

        assertThat(snapshot.temperatureCelsius).isWithin(1e-6).of(15.0)
        assertThat(snapshot.conditionCode).isEqualTo(WeatherConditionCode.MAINLY_CLEAR)
        assertThat(snapshot.forecastTimeZoneId).isEqualTo("Europe/Berlin")
        assertThat(snapshot.alerts).isEqualTo(WeatherAlerts.Unavailable)
    }

    private fun sampleForecastBody(): String = """
        {
          "latitude": 47.674,
          "longitude": 13.019,
          "timezone": "Europe/Berlin",
          "current": {
            "time": 1750000000,
            "interval": 900,
            "temperature_2m": 15.0,
            "relative_humidity_2m": 64.0,
            "apparent_temperature": 14.0,
            "is_day": 1,
            "precipitation": 0.0,
            "weather_code": 1,
            "cloud_cover": 25.0,
            "pressure_msl": 1018.0,
            "wind_speed_10m": 3.5,
            "wind_direction_10m": 225.0,
            "wind_gusts_10m": 5.5
          },
          "hourly": {
            "time": [1750000000],
            "temperature_2m": [15.0],
            "dew_point_2m": [8.0],
            "precipitation_probability": [10.0],
            "weather_code": [1],
            "visibility": [12000.0],
            "uv_index": [5.0],
            "is_day": [1]
          },
          "daily": {
            "time": [1749938400],
            "weather_code": [1],
            "temperature_2m_max": [20.0],
            "temperature_2m_min": [10.0],
            "sunrise": [1749957000],
            "sunset": [1750014600],
            "precipitation_probability_max": [15.0]
          }
        }
    """.trimIndent()

    @Test
    fun refusesRequestWhenInteractiveNetworkPolicyBlocksOffline() = runTest {
        val source = HttpOpenMeteoWeatherDataSource(
            httpClient = OkHttpClient(),
            tileNetworkPolicy = FakePolicy(online = false),
            endpointUrl = server.url("/v1/forecast").toString(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                source.fetchReading(GeoCoordinate(47.674, 13.019))
            }
        }
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun rejectsUnusableCorePayloadWithIoExceptionAndDecodesMinimalTemperatureReading() = runTest {
        server.enqueue(MockResponse(code = 200, body = """{"current":{"time":1750000000,"temperature_2m":null}}"""))
        server.enqueue(MockResponse(code = 200, body = """{"current":{"time":1750000000,"temperature_2m":12.4}}"""))

        val source = HttpOpenMeteoWeatherDataSource(
            httpClient = OkHttpClient(),
            tileNetworkPolicy = FakePolicy(online = true),
            endpointUrl = server.url("/v1/forecast").toString(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        var failure: Throwable? = null
        try {
            source.fetchReading(GeoCoordinate(47.674, 13.019))
        } catch (error: Throwable) {
            failure = error
        }
        assertThat(failure).isInstanceOf(IOException::class.java)

        val minimal = source.fetchReading(GeoCoordinate(47.674, 13.019))
        assertThat(minimal.temperatureCelsius).isWithin(1e-6).of(12.4)
        assertThat(minimal.conditionCode).isNull()
        assertThat(minimal.icon).isNull()
    }

    @Test
    fun cancellingForecastRequestBeforeHeadersAndMidBodyCancelsOkHttpCall() = runBlocking {
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            for (stalled in listOf(
                StalledHttpServer.stallBeforeHeaders(),
                StalledHttpServer.stallMidBody("{\"current\":{".encodeToByteArray(), totalLength = 256)
            )) {
                stalled.use {
                    val canceled = AtomicBoolean(false)
                    val source = HttpOpenMeteoWeatherDataSource(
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
                        endpointUrl = stalled.url("/v1/forecast"),
                        ioDispatcher = ioDispatcher
                    )
                    val job = async(ioDispatcher) { source.fetchReading(GeoCoordinate(47.674, 13.019)) }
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

    private class FakePolicy(private val online: Boolean) : TileNetworkPolicy {
        private val currentConditions = TileNetworkConditions(isOnline = online)
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(currentConditions)
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(online)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, currentConditions, simulatesOffline = !online)
    }
}
