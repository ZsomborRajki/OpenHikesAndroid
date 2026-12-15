package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherRefreshState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf

private val IdleRefreshState: StateFlow<WeatherRefreshState> =
    MutableStateFlow(WeatherRefreshState()).asStateFlow()

/**
 * Single source of truth for the floating weather badge, cached forecasts, reverse-geocoded
 * forecast locations, and active severe-weather alert deduplication.
 */
@Suppress("TooManyFunctions")
interface WeatherRepository {
    val badgeState: StateFlow<WeatherBadgeState>

    /** The badge forecast's refresh status, keyed by the subject it belongs to. */
    val refreshState: StateFlow<WeatherRefreshState>
        get() = IdleRefreshState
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

    fun daylightForWalk(hikeId: HikeId, coordinate: GeoCoordinate?): WalkDaylight?

    /**
     * The forecast for [place] alone, for a forecast sheet opened from that place. It never moves
     * the badge, which keeps its own subject (an active recording keeps it on the hiker). Emits a
     * cached reading at once when there is one while refreshing, then emits the fresh reading on
     * success, or keeps the cached reading (or reports the place unavailable) with
     * [WeatherRefreshStatus.FAILED] on failure.
     */
    fun placeForecast(place: WeatherSubject.Place): Flow<PlaceForecastState> = flowOf(
        PlaceForecastState(
            badgeState = WeatherBadgeState.Unavailable(place),
            refreshStatus = WeatherRefreshStatus.FAILED
        )
    )

    /** The time zone (and any description) of [place], for its forecast sheet's clock. */
    suspend fun describePlace(place: WeatherSubject.Place): WeatherPlaceDescription? = null
}
