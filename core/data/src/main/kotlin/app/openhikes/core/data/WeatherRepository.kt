package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherDaylight
import kotlinx.coroutines.flow.StateFlow

/**
 * Single source of truth for the floating weather badge, cached forecasts, reverse-geocoded
 * forecast locations, and active severe-weather alert deduplication.
 */
@Suppress("TooManyFunctions")
interface WeatherRepository {
    val badgeState: StateFlow<WeatherBadgeState>
    val resolvedCityName: StateFlow<String?>
    val forecastTimeZoneId: StateFlow<String?>

    fun start()

    fun pinToHiker(coordinate: GeoCoordinate?)

    fun unpinFromHiker()

    fun focusOnTrail(hikeId: HikeId, name: String, coordinates: List<GeoCoordinate>)

    fun focusOnPlace(coordinate: GeoCoordinate, name: String)

    fun defaultToHiker(coordinate: GeoCoordinate)

    fun hikerMoved(coordinate: GeoCoordinate)

    fun focusOnHiker(coordinate: GeoCoordinate)

    fun updateAlertSession(session: WeatherAlertSession)

    fun refreshNow()

    suspend fun resolvePlaceForCurrentSubject()

    fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WeatherDaylight?
}
