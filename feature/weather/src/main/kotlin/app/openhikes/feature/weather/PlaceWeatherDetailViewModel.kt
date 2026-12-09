package app.openhikes.feature.weather

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The forecast sheet for one given [place], such as a place the hiker looked up. Unlike
 * [WeatherDetailViewModel], which shows whatever the map's weather badge is about, it asks the
 * repository for [place] itself, so the badge keeps its own subject (an active recording keeps it
 * on the hiker) and the sheet still shows the place after the process is recreated.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = PlaceWeatherDetailViewModel.Factory::class)
class PlaceWeatherDetailViewModel @AssistedInject constructor(
    @Assisted private val place: WeatherSubject.Place,
    private val weatherRepository: WeatherRepository,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock
) : ViewModel() {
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

    val uiState: StateFlow<WeatherDetailUiState> = combine(
        retryCount.flatMapLatest { weatherRepository.placeForecast(place) },
        description,
        userSettingsRepository.userSettings.map { it.distanceUnit }.catch { emit(DistanceUnit.METRIC) },
        merge(clockTicks, manualClockRefresh)
    ) { badgeState, placeDescription, distanceUnit, _ ->
        WeatherDetailUiState(
            badgeState = badgeState,
            // Named like the badge's forecast: the town as the heading, the asked name above it.
            resolvedCityName = placeDescription?.cityName,
            forecastTimeZoneId = placeDescription?.timeZoneId?.takeIf { it.isNotBlank() }
                ?: badgeState.snapshot?.forecastTimeZoneId?.takeIf { it.isNotBlank() },
            distanceUnit = distanceUnit,
            nowEpochMillis = clock.nowEpochMillis()
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(WeatherDetailViewModel.STOP_TIMEOUT_MILLIS),
        initialValue = WeatherDetailUiState(
            badgeState = WeatherBadgeState.Loading(place),
            nowEpochMillis = clock.nowEpochMillis()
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

    private fun fetchDescriptionIfNeeded() {
        if (description.value != null || descriptionJob?.isActive == true) return
        descriptionJob = viewModelScope.launch {
            description.value = weatherRepository.describePlace(place)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(place: WeatherSubject.Place): PlaceWeatherDetailViewModel
    }
}
