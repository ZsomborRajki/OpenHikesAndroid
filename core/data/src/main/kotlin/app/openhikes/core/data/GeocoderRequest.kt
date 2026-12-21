package app.openhikes.core.data

import android.location.Address
import android.location.Geocoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal const val GEOCODER_REQUEST_TIMEOUT_MILLIS = 8_000L

internal sealed interface GeocoderAnswer {
    data class Addresses(val values: List<Address>) : GeocoderAnswer

    data class Error(val message: String?, val cause: RuntimeException? = null) : GeocoderAnswer

    data object NetworkDenied : GeocoderAnswer
}

internal fun TileNetworkPolicy.allowsGeocoderLookup(): Boolean = decide(TileNetworkPurpose.INTERACTIVE).isAllowed

/**
 * Awaits one Android geocoder request on the caller's IO dispatcher. Check the live policy at
 * dispatch, including on retries and fallback passes. Android exposes no cancellation handle for
 * a submitted lookup, so only the first callback while the caller is still waiting can count.
 */
internal suspend fun TileNetworkPolicy.requestGeocoder(
    timeoutMillis: Long = GEOCODER_REQUEST_TIMEOUT_MILLIS,
    lookup: (Geocoder.GeocodeListener) -> Unit
): GeocoderAnswer = withTimeoutOrNull(timeoutMillis) {
    suspendCancellableCoroutine { continuation ->
        if (!continuation.isActive) return@suspendCancellableCoroutine

        val answered = AtomicBoolean()
        fun complete(answer: GeocoderAnswer) {
            if (continuation.isActive && answered.compareAndSet(false, true)) continuation.resume(answer)
        }

        val listener = object : Geocoder.GeocodeListener {
            override fun onGeocode(addresses: MutableList<Address>) = complete(GeocoderAnswer.Addresses(addresses))

            override fun onError(errorMessage: String?) = complete(GeocoderAnswer.Error(errorMessage))
        }
        if (!allowsGeocoderLookup()) {
            complete(GeocoderAnswer.NetworkDenied)
        } else if (continuation.isActive) {
            try {
                lookup(listener)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") failure: RuntimeException) {
                // Android can report failures synchronously when submitting to its geocoding service.
                complete(GeocoderAnswer.Error(failure.message, failure))
            }
        }
    }
} ?: GeocoderAnswer.Error(message = null)

/** Android's address fields can be set even when their values are outside WGS-84. */
internal fun Address.coordinateOrNull(): GeoCoordinate? {
    if (!hasLatitude() || !hasLongitude()) return null
    return try {
        GeoCoordinate(latitude = latitude, longitude = longitude)
    } catch (_: IllegalArgumentException) {
        null
    }
}
