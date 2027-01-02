package app.openhikes.feature.weather

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import kotlin.time.Duration.Companion.milliseconds

/**
 * Immutable UI state rendered by [WeatherDetailScreen]. [warningWithoutForecast] is the warning the
 * sheet was opened for while there is no reading to show it in. Only the live badge schedules
 * retries. Both it and the one-shot place sheet can show the same place.
 */
@Immutable
data class WeatherDetailUiState(
    val badgeState: WeatherBadgeState = WeatherBadgeState.Idle,
    val resolvedCityName: String? = null,
    val forecastTimeZoneId: String? = null,
    val units: RegionalUnits = RegionalUnits(),
    val nowEpochMillis: Long = 0L,
    val refreshStatus: WeatherRefreshStatus = WeatherRefreshStatus.IDLE,
    val hasRefreshFailure: Boolean = refreshStatus == WeatherRefreshStatus.FAILED,
    val retriesAutomatically: Boolean = false,
    val warningWithoutForecast: OpenedWeatherWarning? = null
) {
    val snapshot: WeatherSnapshot?
        get() = badgeState.snapshot

    val displayPlaceName: String?
        get() = resolvedCityName ?: askedPlaceName

    val eyebrow: String?
        get() {
            val city = resolvedCityName ?: return null
            val asked = askedPlaceName ?: return null
            return if (asked != city) asked else null
        }

    private val askedPlaceName: String?
        get() = badgeState.subject?.placeName?.takeUnless { it.isBlank() }

    val isReadingStale: Boolean
        get() = snapshot?.isStale(nowEpochMillis) == true

    val staleWarningCheckAgeSeconds: Long?
        get() {
            val checkedAt = snapshot?.alertsCheckedAt(nowEpochMillis)
                ?: warningWithoutForecast?.origin?.madeAt(nowEpochMillis)
                ?: return null
            val ageMillis = nowEpochMillis - checkedAt
            if (ageMillis < WeatherPollingPolicy.Standard.stalenessMillis) return null
            return ageMillis.milliseconds.inWholeSeconds
        }

    val showRefreshNotice: Boolean
        get() = snapshot != null &&
            (
                refreshStatus == WeatherRefreshStatus.FAILED ||
                    isReadingStale ||
                    (refreshStatus == WeatherRefreshStatus.REFRESHING && hasRefreshFailure)
                )
}
