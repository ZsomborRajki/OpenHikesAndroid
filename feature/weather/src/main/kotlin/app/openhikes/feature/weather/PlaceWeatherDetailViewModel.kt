package app.openhikes.feature.weather

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The forecast sheet for one given [place], such as a place the hiker looked up. Unlike
 * [WeatherDetailViewModel], which shows whatever the map's weather badge is about, it asks the
 * repository for [place] itself, so the badge keeps its own subject (an active recording keeps it
 * on the hiker) and the sheet still shows the place after the process is recreated.
 *
 * Opened for a tapped notification's [warning], it shows that warning whether or not there is a
 * forecast, or a newer warning check, to be had, until it ends or a check here no longer lists it.
 * That last is remembered with the screen: recreated without a connection, the sheet would otherwise
 * take the warning it was opened with for a standing one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = PlaceWeatherDetailViewModel.Factory::class)
class PlaceWeatherDetailViewModel @AssistedInject constructor(
    @Assisted private val place: WeatherSubject.Place,
    @Assisted private val warning: OpenedWeatherWarning? = null,
    private val weatherRepository: WeatherRepository,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    private val savedState: SavedStateHandle = SavedStateHandle()
) : ViewModel() {
    private data class ForecastHistory(
        val badgeState: WeatherBadgeState,
        val refreshStatus: WeatherRefreshStatus,
        val hasRefreshFailure: Boolean
    )

    private val retryCount = MutableStateFlow(0)
    private val description = MutableStateFlow<WeatherPlaceDescription?>(null)
    private val manualClockRefresh = MutableStateFlow(clock.nowEpochMillis())
    private var descriptionJob: Job? = null

    private val clockTicks: Flow<Long> = flow {
        while (true) {
            emit(clock.nowEpochMillis())
            delay(WeatherDetailViewModel.CLOCK_TICK_INTERVAL_MILLIS)
        }
    }

    private val forecastHistory: Flow<ForecastHistory> = retryCount
        .flatMapLatest { weatherRepository.placeForecast(place) }
        .runningFold<PlaceForecastState, ForecastHistory?>(null) { previous, next ->
            val previousReading = previous?.badgeState as? WeatherBadgeState.Reading
            val visibleBadgeState = if (next.badgeState is WeatherBadgeState.Reading || previousReading == null) {
                next.badgeState
            } else {
                previousReading
            }
            val hasFailure = when (next.refreshStatus) {
                WeatherRefreshStatus.FAILED -> true
                WeatherRefreshStatus.IDLE -> false
                WeatherRefreshStatus.REFRESHING -> previous?.hasRefreshFailure == true
            }
            ForecastHistory(
                badgeState = visibleBadgeState,
                refreshStatus = next.refreshStatus,
                hasRefreshFailure = hasFailure
            )
        }
        .filterNotNull()

    val uiState: StateFlow<WeatherDetailUiState> = combine(
        forecastHistory,
        description,
        userSettingsRepository.userSettings.map { it.units }.catch { emit(RegionalUnits()) },
        merge(clockTicks, manualClockRefresh)
    ) { forecast, placeDescription, units, _ ->
        val now = clock.nowEpochMillis()
        val carried = standingWarning(forecast.badgeState, now)
        val badgeState = forecast.badgeState.showing(carried, now)
        WeatherDetailUiState(
            badgeState = badgeState,
            // Named like the badge's forecast: the town as the heading, the asked name above it.
            resolvedCityName = placeDescription?.cityName,
            forecastTimeZoneId = placeDescription?.timeZoneId?.takeIf { it.isNotBlank() }
                ?: badgeState.snapshot?.forecastTimeZoneId?.takeIf { it.isNotBlank() },
            units = units,
            nowEpochMillis = now,
            refreshStatus = forecast.refreshStatus,
            hasRefreshFailure = forecast.hasRefreshFailure,
            warningWithoutForecast = carried?.alert?.takeIf { badgeState.snapshot == null }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(WeatherDetailViewModel.STOP_TIMEOUT_MILLIS),
        initialValue = WeatherDetailUiState(
            badgeState = WeatherBadgeState.Loading(place),
            nowEpochMillis = clock.nowEpochMillis(),
            refreshStatus = WeatherRefreshStatus.REFRESHING,
            warningWithoutForecast = standingWarning(WeatherBadgeState.Loading(place), clock.nowEpochMillis())?.alert
        )
    )

    init {
        fetchDescriptionIfNeeded()
    }

    fun onRetry() {
        manualClockRefresh.value = clock.nowEpochMillis()
        retryCount.value += 1
        fetchDescriptionIfNeeded()
    }

    /** The [warning] this sheet is for, while it stands by what [badgeState]'s reading knows. */
    private fun standingWarning(badgeState: WeatherBadgeState, now: Long): OpenedWeatherWarning? {
        if (warning == null || savedState.get<Boolean>(KEY_WARNING_IS_OVER) == true) return null
        val stands = warning.standsAt(now, listOfNotNull(badgeState.storedReading()))
        if (!stands) savedState[KEY_WARNING_IS_OVER] = true
        return warning.takeIf { stands }
    }

    private fun WeatherBadgeState.showing(warning: OpenedWeatherWarning?, now: Long): WeatherBadgeState {
        val reading = storedReading()
        return if (warning == null || reading == null) {
            this
        } else {
            WeatherBadgeState.Reading(warning.shownIn(reading, now), reading.subject)
        }
    }

    private fun WeatherBadgeState.storedReading(): StoredWeatherReading? =
        (this as? WeatherBadgeState.Reading)?.let { StoredWeatherReading(it.snapshot, it.subject) }

    private fun fetchDescriptionIfNeeded() {
        // A warning whose notification named no place was raised over the hiker, who has no town.
        if (place.name.isBlank()) return
        if (description.value != null || descriptionJob?.isActive == true) return
        descriptionJob = viewModelScope.launch {
            description.value = weatherRepository.describePlace(place)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(place: WeatherSubject.Place, warning: OpenedWeatherWarning?): PlaceWeatherDetailViewModel
    }

    private companion object {
        const val KEY_WARNING_IS_OVER = "warning-is-over"
    }
}
