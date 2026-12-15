package app.openhikes.core.data

import android.content.Context
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceNameSource
import app.openhikes.core.network.TileNetworkPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Reverse geocodes a forecast coordinate to its settlement / city name using Android [Geocoder].
 *
 * Deliberately returns `null` on open hillside where no locality exists so the weather sheet keeps
 * the trail's own title rather than falling back to a street name or postal code. It returns `null`
 * without asking, too, whenever the interactive network policy denies a request (offline, or a
 * metered network under Data Saver), because the platform geocoder answers from a network service.
 */
@Singleton
internal class AndroidWeatherPlaceNameSource internal constructor(
    private val context: Context,
    private val launchConfigHolder: LaunchConfigHolder,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val ioDispatcher: CoroutineDispatcher,
    private val geocoder: ReverseGeocoderBackend = PlatformReverseGeocoderBackend
) : WeatherPlaceNameSource {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        tileNetworkPolicy: TileNetworkPolicy,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        launchConfigHolder = launchConfigHolder,
        tileNetworkPolicy = tileNetworkPolicy,
        ioDispatcher = ioDispatcher,
        geocoder = PlatformReverseGeocoderBackend
    )

    override suspend fun resolvePlace(coordinate: GeoCoordinate): WeatherPlaceDescription? {
        if (launchConfigHolder.current.value.isUiTesting || !geocoder.isPresent() || !networkAllows()) return null
        return withContext(ioDispatcher) {
            // The network may have changed while this waited for an IO thread.
            if (!networkAllows()) return@withContext null
            val address = runCatching { geocoder.firstAddress(context, coordinate) }
                .getOrNull()
                ?: return@withContext null
            val city = HikeTitle.bounded(address.locality?.takeIf { it.isNotBlank() })
                ?: HikeTitle.bounded(address.subAdminArea?.takeIf { it.isNotBlank() })
            if (city == null) null else WeatherPlaceDescription(cityName = city, timeZoneId = null)
        }
    }

    private fun networkAllows(): Boolean = tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed
}
