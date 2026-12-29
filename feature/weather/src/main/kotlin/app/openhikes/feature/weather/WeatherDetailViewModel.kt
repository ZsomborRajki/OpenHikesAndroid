package app.openhikes.feature.weather

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.model.PlacedWeatherBadge
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.WeatherRefreshStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

/**
 * Coordinates weather detail forecast presentation, lazy reverse-geocoded place naming,
 * lifecycle-scoped clock advancement while offline, and manual retry when unreachable.
 *
 * The town is looked up only while the sheet is collected, and again whenever the repository's
 * [WeatherRepository.placeQuestion] moves under it: another subject, or a reading fetched somewhere
 * else. Not per GPS fix or clock tick, and not for a reading fetched where the last one was. The
 * town and the forecast arrive as one [PlacedWeatherBadge], so the sheet never pairs a reading with
 * another place's town.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WeatherDetailViewModel @Inject constructor(
    private val weatherRepository: WeatherRepository,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock
) : ViewModel() {
    private data class BadgeRefreshRecord(
        val placed: PlacedWeatherBadge,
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
        weatherRepository.placedBadge,
        weatherRepository.refreshState
    ) { placed, refreshState ->
        // The badge and its refresh status update separately; a status still keyed to the
        // previous subject says nothing about this one.
        placed to refreshState.statusFor(placed.badgeState.subject?.key)
    }.runningFold<Pair<PlacedWeatherBadge, WeatherRefreshStatus>, BadgeRefreshRecord?>(null) { previous, current ->
        val (placed, refreshStatus) = current
        val sameSubject = previous?.placed?.badgeState?.subject?.key == placed.badgeState.subject?.key
        val hasFailure = when (refreshStatus) {
            WeatherRefreshStatus.FAILED -> true
            WeatherRefreshStatus.IDLE -> false
            WeatherRefreshStatus.REFRESHING -> sameSubject && previous?.hasRefreshFailure == true
        }
        BadgeRefreshRecord(
            placed = placed,
            refreshStatus = refreshStatus,
            hasRefreshFailure = hasFailure
        )
    }.filterNotNull()

    // Collected with the sheet, so the town is looked up only while someone can see it. mapLatest
    // stops waiting on an answer the question has moved past; the repository drops that answer.
    private val placeLookups: Flow<Unit> = weatherRepository.placeQuestion
        .mapLatest { question ->
            if (question != null) weatherRepository.resolvePlaceForCurrentSubject()
        }
        .onStart { emit(Unit) }

    val uiState: StateFlow<WeatherDetailUiState> = combine(
        badgeAndRefresh,
        userSettingsRepository.userSettings
            .map { it.units }
            .catch { emit(RegionalUnits()) },
        merge(periodicClockTicks, manualClockRefresh),
        placeLookups
    ) { badgeAndStatus, units, _, _ ->
        WeatherDetailUiState(
            badgeState = badgeAndStatus.placed.badgeState,
            retriesAutomatically = badgeAndStatus.placed.badgeState.subject != null,
            resolvedCityName = badgeAndStatus.placed.cityName,
            forecastTimeZoneId = badgeAndStatus.placed.timeZoneId,
            units = units,
            nowEpochMillis = clock.nowEpochMillis(),
            refreshStatus = badgeAndStatus.refreshStatus,
            hasRefreshFailure = badgeAndStatus.hasRefreshFailure
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = weatherRepository.placedBadge.value.let { placed ->
            WeatherDetailUiState(
                badgeState = placed.badgeState,
                retriesAutomatically = placed.badgeState.subject != null,
                resolvedCityName = placed.cityName,
                forecastTimeZoneId = placed.timeZoneId,
                nowEpochMillis = clock.nowEpochMillis(),
                refreshStatus = weatherRepository.refreshState.value
                    .statusFor(placed.badgeState.subject?.key)
            )
        }
    )

    fun onRetry() {
        manualClockRefresh.value = clock.nowEpochMillis()
        weatherRepository.refreshNow()
    }

    internal companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val CLOCK_TICK_INTERVAL_MILLIS = 30_000L
    }
}
