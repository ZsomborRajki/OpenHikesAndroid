package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.model.GeoCoordinate
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Seam over Android's reverse [Geocoder], so stop names, place-card addresses, and forecast place
 * names can be tested without the platform geocoding service.
 */
internal interface ReverseGeocoderBackend {
    fun isPresent(): Boolean

    fun lookup(
        context: Context,
        locale: Locale,
        coordinate: GeoCoordinate,
        maxResults: Int,
        listener: Geocoder.GeocodeListener
    )
}

internal object PlatformReverseGeocoderBackend : ReverseGeocoderBackend {
    override fun isPresent(): Boolean = Geocoder.isPresent()

    override fun lookup(
        context: Context,
        locale: Locale,
        coordinate: GeoCoordinate,
        maxResults: Int,
        listener: Geocoder.GeocodeListener
    ) {
        Geocoder(context, locale).getFromLocation(coordinate.latitude, coordinate.longitude, maxResults, listener)
    }
}

/** The best address known at [coordinate], or `null` when the lookup found nothing or failed. */
internal suspend fun ReverseGeocoderBackend.firstAddress(context: Context, coordinate: GeoCoordinate): Address? =
    suspendCancellableCoroutine { cont ->
        lookup(
            context = context,
            locale = Locale.getDefault(),
            coordinate = coordinate,
            maxResults = 1,
            listener = object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    if (cont.isActive) cont.resume(addresses.firstOrNull())
                }

                override fun onError(errorMessage: String?) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        )
    }
