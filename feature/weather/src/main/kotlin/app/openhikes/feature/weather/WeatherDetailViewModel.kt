package app.openhikes.feature.weather

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherRefreshStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Coordinates weather detail forecast presentation, lazy reverse-geocoded place naming,
 * lifecycle-scoped clock advancement while offline, and manual retry when unreachable.
 */
@HiltViewModel
class WeatherDetailViewModel @Inject constructor(
    private val weatherRepository: WeatherRepository,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock
) : ViewModel() {
    private data class BadgeRefreshRecord(
        val badgeState: WeatherBadgeState,
        val refreshStatus: WeatherRefreshStatus,
        val hasRefreshFailure: Boolean
    )

    private val manualClockRefresh = MutableStateFlow(clock.nowEpochMillis())

    private val periodicClockTicks: Flow<Long> = flow {
        emit(clock.nowEpochMillis())
        while (true) {
            delay(CLOCK_TICK_INTERVAL_MILLIS)
            emit(clock.nowEpochMillis())
        }
    }

    private val badgeAndRefresh: Flow<BadgeRefreshRecord> = combine(
        weatherRepository.badgeState,
        weatherRepository.refreshState
    ) { badgeState, refreshState ->
        // The badge and its refresh status update separately; a status still keyed to the
        // previous subject says nothing about this one.
        badgeState to refreshState.statusFor(badgeState.subject?.key)
    }.runningFold<Pair<WeatherBadgeState, WeatherRefreshStatus>, BadgeRefreshRecord?>(null) { previous, current ->
        val (badgeState, refreshStatus) = current
        val sameSubject = previous?.badgeState?.subject?.key == badgeState.subject?.key
        val hasFailure = when (refreshStatus) {
            WeatherRefreshStatus.FAILED -> true
            WeatherRefreshStatus.IDLE -> false
            WeatherRefreshStatus.REFRESHING -> sameSubject && previous?.hasRefreshFailure == true
        }
        BadgeRefreshRecord(
            badgeState = badgeState,
            refreshStatus = refreshStatus,
            hasRefreshFailure = hasFailure
        )
    }.filterNotNull()

    val uiState: StateFlow<WeatherDetailUiState> = combine(
        badgeAndRefresh,
        weatherRepository.resolvedCityName,
        weatherRepository.forecastTimeZoneId,
        userSettingsRepository.userSettings
            .map { it.distanceUnit }
            .catch { emit(DistanceUnit.METRIC) },
        merge(periodicClockTicks, manualClockRefresh)
    ) { badgeAndStatus, cityName, timeZoneId, distanceUnit, _ ->
        WeatherDetailUiState(
            badgeState = badgeAndStatus.badgeState,
            resolvedCityName = cityName,
            forecastTimeZoneId = timeZoneId,
            distanceUnit = distanceUnit,
            nowEpochMillis = clock.nowEpochMillis(),
            refreshStatus = badgeAndStatus.refreshStatus,
            hasRefreshFailure = badgeAndStatus.hasRefreshFailure
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = WeatherDetailUiState(
            badgeState = weatherRepository.badgeState.value,
            resolvedCityName = weatherRepository.resolvedCityName.value,
            forecastTimeZoneId = weatherRepository.forecastTimeZoneId.value,
            nowEpochMillis = clock.nowEpochMillis(),
            refreshStatus = weatherRepository.refreshState.value
                .statusFor(weatherRepository.badgeState.value.subject?.key)
        )
    )

    init {
        viewModelScope.launch {
            weatherRepository.resolvePlaceForCurrentSubject()
        }
    }

    fun onRetry() {
        manualClockRefresh.value = clock.nowEpochMillis()
        weatherRepository.refreshNow()
    }

    internal companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val CLOCK_TICK_INTERVAL_MILLIS = 30_000L
    }
}
