package app.openhikes.feature.weather

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSnapshot

/**
 * Immutable UI state rendered by [WeatherDetailScreen].
 */
@Immutable
data class WeatherDetailUiState(
    val badgeState: WeatherBadgeState = WeatherBadgeState.Idle,
    val resolvedCityName: String? = null,
    val forecastTimeZoneId: String? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val nowEpochMillis: Long = 0L
) {
    val snapshot: WeatherSnapshot?
        get() = badgeState.snapshot

    val displayPlaceName: String?
        get() = resolvedCityName ?: badgeState.subject?.placeName

    val eyebrow: String?
        get() {
            val city = resolvedCityName ?: return null
            val asked = badgeState.subject?.placeName ?: return null
            return if (asked != city) asked else null
        }
}
