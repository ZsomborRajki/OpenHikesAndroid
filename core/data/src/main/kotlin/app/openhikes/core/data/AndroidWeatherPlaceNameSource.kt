package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceNameSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Reverse geocodes a forecast coordinate to its settlement / city name using Android [Geocoder].
 *
 * Deliberately returns `null` on open hillside where no locality exists so the weather sheet keeps
 * the trail's own title rather than falling back to a street name or postal code.
 */
@Singleton
internal class AndroidWeatherPlaceNameSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WeatherPlaceNameSource {
    override suspend fun resolvePlace(coordinate: GeoCoordinate): WeatherPlaceDescription? {
        if (launchConfigHolder.current.value.isUiTesting || !Geocoder.isPresent()) return null
        return withContext(ioDispatcher) {
            val address = runCatching { queryReverse(Geocoder(context, Locale.getDefault()), coordinate) }
                .getOrNull()
                ?: return@withContext null
            val city = HikeTitle.bounded(address.locality?.takeIf { it.isNotBlank() })
                ?: HikeTitle.bounded(address.subAdminArea?.takeIf { it.isNotBlank() })
            if (city == null) null else WeatherPlaceDescription(cityName = city, timeZoneId = null)
        }
    }

    private suspend fun queryReverse(geocoder: Geocoder, coordinate: GeoCoordinate): Address? =
        suspendCancellableCoroutine { cont ->
            geocoder.getFromLocation(
                coordinate.latitude,
                coordinate.longitude,
                1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        if (cont.isActive) cont.resume(addresses.firstOrNull())
                    }

                    override fun onError(errorMessage: String?) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }
}
