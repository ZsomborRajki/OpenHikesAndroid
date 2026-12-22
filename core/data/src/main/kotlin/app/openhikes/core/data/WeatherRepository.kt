package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.PlacedWeatherBadge
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceQuestion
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

private val NoPlaceQuestion: StateFlow<WeatherPlaceQuestion?> = MutableStateFlow(null).asStateFlow()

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

    /**
     * [badgeState] with the town and time zone of the place its reading was fetched, in one value,
     * for the forecast sheet: a reading is never paired with another place's town.
     */
    val placedBadge: StateFlow<PlacedWeatherBadge>

    /**
     * What the badge's town answers; an open forecast sheet calls [resolvePlaceForCurrentSubject]
     * again whenever it moves. `null` while the badge is idle or about the hiker, who has no town.
     */
    val placeQuestion: StateFlow<WeatherPlaceQuestion?>
        get() = NoPlaceQuestion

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

    /**
     * The hiker opened the notification of [warning]. Brings the badge, and with it the forecast
     * sheet, to a forecast that still holds the warning or an update of it, and answers whether
     * there is one: not once the warning has ended, or a later check no longer lists it. During a
     * recording the badge stays on the hiker, and only their own forecast is asked.
     *
     * A warning checked too far from where the hiker is now still counts, though the sheet says it
     * could not check there until a refresh does. Either way the warning is not announced again
     * unless it is upgraded.
     */
    suspend fun openWarning(warning: OpenedWeatherWarning): Boolean

    /**
     * Looks up the town of the place the badge's reading was fetched, for an open forecast sheet.
     * Cheap to repeat: a known town is published without a round trip, and a call made while the
     * same place is being looked up waits for that answer instead of asking again.
     */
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
