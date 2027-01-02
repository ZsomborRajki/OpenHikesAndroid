package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.weather.NwsAlertCoverage
import app.openhikes.core.common.weather.NwsAlertsDecoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WeatherAlertSource
import app.openhikes.core.model.WeatherAlerts
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Asks the U.S. National Weather Service (`api.weather.gov`, public domain, no key or account) which
 * official watches, warnings and advisories stand over a coordinate.
 *
 * Places outside [NwsAlertCoverage] answer [WeatherAlerts.Unavailable] without a request, so only a
 * coordinate in or near the United States is ever sent. NWS answers a point it does not forecast with
 * HTTP 400 naming the point "out of bounds", which is [WeatherAlerts.Unavailable] as well. Every other failure,
 * and a request [TileNetworkPolicy] forbids (offline, Data Saver), throws so the caller can tell a
 * missed check from a quiet sky. NWS asks clients to identify themselves; the shared client's
 * `User-Agent` names the app and its public repository.
 */
@Singleton
class HttpNwsWeatherAlertSource @Inject constructor(
    @TileOkHttpClient private val httpClient: OkHttpClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    @WeatherAlertsEndpointUrl private val endpointUrl: String,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WeatherAlertSource {
    override suspend fun fetchAlerts(coordinate: GeoCoordinate): WeatherAlerts = withContext(ioDispatcher) {
        if (!NwsAlertCoverage.mayCover(coordinate)) return@withContext WeatherAlerts.Unavailable
        if (!tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
            throw IOException("Interactive network requests are disabled or offline")
        }
        val request = Request.Builder()
            .url(buildRequestUrl(coordinate))
            .header("Accept", "application/geo+json")
            .build()
        httpClient.executeCancellably(request) { response ->
            if (response.code == HTTP_BAD_REQUEST && response.saysOutOfBounds()) {
                return@executeCancellably WeatherAlerts.Unavailable
            }
            if (!response.isSuccessful) {
                throw IOException("NWS alerts HTTP ${response.code}")
            }
            val body = response.body.boundedBytes(MAX_ANSWER_BYTES)?.decodeToString()
                ?: throw IOException("NWS alerts payload too long")
            try {
                NwsAlertsDecoder.decode(rawJson = body, coordinate = coordinate)
            } catch (error: SerializationException) {
                throw IOException("Malformed NWS alerts payload", error)
            } catch (error: IllegalArgumentException) {
                throw IOException("Unusable NWS alerts payload", error)
            }
        }
    }

    private fun Response.saysOutOfBounds(): Boolean =
        body.boundedBytes(MAX_ANSWER_BYTES)?.decodeToString().orEmpty().contains(OUT_OF_BOUNDS)

    internal fun buildRequestUrl(coordinate: GeoCoordinate): String = endpointUrl.toHttpUrl()
        .newBuilder()
        .addQueryParameter(
            "point",
            "${NwsAlertsDecoder.formatCoordinate(coordinate.latitude)}," +
                NwsAlertsDecoder.formatCoordinate(coordinate.longitude)
        )
        .build()
        .toString()

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.weather.gov/alerts/active"

        /** Every alert over the whole United States at once took 3.2 MB, and one place has a handful. */
        internal const val MAX_ANSWER_BYTES = 8L * 1024 * 1024
        private const val HTTP_BAD_REQUEST = 400
        private const val OUT_OF_BOUNDS = "out of bounds"
    }
}
