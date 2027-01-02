package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.weather.OpenMeteoResponseDecoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherSnapshot
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches current, 12-hour hourly, and 7-day daily weather forecasts from Open-Meteo's free,
 * keyless public Forecast API (CC BY 4.0) while respecting [TileNetworkPolicy].
 */
@Singleton
class HttpOpenMeteoWeatherDataSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @WeatherEndpointUrl private val endpointUrl: String,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WeatherReadingSource {
    override suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot = withContext(ioDispatcher) {
        if (!tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
            throw IOException("Interactive network requests are disabled or offline")
        }
        val url = buildRequestUrl(coordinate)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .build()
        httpClient.executeCancellably(request) { response ->
            if (!response.isSuccessful) {
                throw IOException("Open-Meteo forecast HTTP ${response.code}")
            }
            val body = response.body.boundedBytes(MAX_ANSWER_BYTES)?.decodeToString()
                ?: throw IOException("Open-Meteo forecast payload too long")
            if (body.isBlank()) {
                throw IOException("Open-Meteo returned an empty forecast body")
            }
            try {
                OpenMeteoResponseDecoder.decode(
                    rawJson = body,
                    fallbackCoordinate = coordinate
                )
            } catch (error: SerializationException) {
                throw IOException("Malformed Open-Meteo forecast payload", error)
            } catch (error: IllegalArgumentException) {
                throw IOException("Unusable Open-Meteo forecast payload", error)
            }
        }
    }

    internal fun buildRequestUrl(coordinate: GeoCoordinate): String = endpointUrl.toHttpUrl()
        .newBuilder()
        .addQueryParameter("latitude", String.format(Locale.US, "%.4f", coordinate.latitude))
        .addQueryParameter("longitude", String.format(Locale.US, "%.4f", coordinate.longitude))
        .addQueryParameter("current", CURRENT_FIELDS)
        .addQueryParameter("hourly", HOURLY_FIELDS)
        .addQueryParameter("daily", DAILY_FIELDS)
        .addQueryParameter("wind_speed_unit", "ms")
        .addQueryParameter("timeformat", "unixtime")
        .addQueryParameter("timezone", "auto")
        .addQueryParameter("forecast_days", WeatherDailyPolicy.HORIZON.toString())
        .build()
        .toString()

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.open-meteo.com/v1/forecast"

        /** Seven days of hourly figures take 9 KB. */
        internal const val MAX_ANSWER_BYTES = 1L * 1024 * 1024

        private const val CURRENT_FIELDS =
            "temperature_2m,relative_humidity_2m,apparent_temperature,is_day," +
                "precipitation,weather_code,cloud_cover,pressure_msl," +
                "wind_speed_10m,wind_direction_10m,wind_gusts_10m"
        private const val HOURLY_FIELDS =
            "temperature_2m,dew_point_2m,precipitation_probability,weather_code,visibility,uv_index,is_day"
        private const val DAILY_FIELDS =
            "weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,precipitation_probability_max"
    }
}
