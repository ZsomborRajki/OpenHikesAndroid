package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.network.TileNetworkPolicy
import java.util.Locale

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

/** The best address known at [coordinate], or `null` when the lookup is blocked, fails or times out. */
internal suspend fun ReverseGeocoderBackend.firstAddress(
    context: Context,
    coordinate: GeoCoordinate,
    tileNetworkPolicy: TileNetworkPolicy
): Address? {
    val locale = Locale.getDefault()
    val answer = tileNetworkPolicy.requestGeocoder { listener ->
        lookup(context, locale, coordinate, maxResults = 1, listener = listener)
    }
    return (answer as? GeocoderAnswer.Addresses)?.values?.firstOrNull()
}
