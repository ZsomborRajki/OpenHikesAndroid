package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PrecipitationUnit
import app.openhikes.core.model.PressureUnit
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import com.android.tools.screenshot.PreviewTest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

private const val PREVIEW_NOW_MILLIS = 1_750_000_000_000L
private const val PREVIEW_ZONE = "Europe/Berlin"
private val PREVIEW_COORD = GeoCoordinate(47.674, 13.019)

private fun previewSnapshot(
    icon: WeatherIcon = WeatherIcon.PARTLY_CLOUDY_DAY,
    conditionCode: WeatherConditionCode = WeatherConditionCode.PARTLY_CLOUDY,
    isDaylight: Boolean = true,
    temperatureCelsius: Double = 12.0,
    capturedAtMillis: Long = PREVIEW_NOW_MILLIS,
    alerts: WeatherAlerts = WeatherAlerts.Clear
): WeatherSnapshot {
    val zone = ZoneId.of(PREVIEW_ZONE)
    val startOfToday = Instant.ofEpochMilli(PREVIEW_NOW_MILLIS)
        .atZone(zone)
        .toLocalDate()
        .atStartOfDay(zone)
    val todayStart = startOfToday.toInstant().toEpochMilli()
    val sunrise = startOfToday.plusHours(6).toInstant().toEpochMilli()
    val sunset = startOfToday.plusHours(20).toInstant().toEpochMilli()
    val dusk = sunset + 35L * 60L * 1_000L

    val hourBase = (PREVIEW_NOW_MILLIS / WeatherHourlyPolicy.HOUR_MILLIS) * WeatherHourlyPolicy.HOUR_MILLIS
    val hours = List(WeatherHourlyPolicy.HORIZON) { offset ->
        WeatherHourSummary(
            epochMillis = hourBase + offset * WeatherHourlyPolicy.HOUR_MILLIS,
            icon = if (offset == 4) WeatherIcon.RAIN else icon,
            temperatureCelsius = 16.0 - abs(offset - 4),
            precipitationChance = if (offset == 4) 0.6 else 0.0
        )
    }
    val days = List(WeatherDailyPolicy.HORIZON) { offset ->
        val high = 18.0 - abs(offset - 2) * 3.0
        val shift = offset * 86_400_000L
        WeatherDaySummary(
            epochMillis = todayStart + shift,
            icon = if (offset == 2) WeatherIcon.RAIN else WeatherIcon.PARTLY_CLOUDY_DAY,
            highTemperatureCelsius = high,
            lowTemperatureCelsius = high - 6.0,
            precipitationChance = if (offset == 2) 0.7 else 0.0,
            sunriseEpochMillis = sunrise + shift,
            sunsetEpochMillis = sunset + shift,
            civilDuskEpochMillis = dusk + shift
        )
    }
    return WeatherSnapshot(
        icon = icon,
        temperatureCelsius = temperatureCelsius,
        conditionCode = conditionCode,
        isDaylight = isDaylight,
        capturedAtEpochMillis = capturedAtMillis,
        conditions = WeatherConditions(
            apparentTemperatureCelsius = 10.0,
            dewPointCelsius = 7.0,
            humidityFraction = 0.72,
            cloudCoverFraction = 0.45,
            pressureHpa = 1013.0,
            uvIndex = WeatherUvIndex(3, WeatherUvCategory.MODERATE),
            visibilityMeters = 10_000.0,
            precipitationMmPerHour = 0.0,
            wind = WeatherWind(speedMetersPerSecond = 3.89, directionDegrees = 315.0, gustMetersPerSecond = 6.11)
        ),
        hourly = hours,
        days = days,
        daylight = days.first().daylight,
        alerts = alerts,
        forecastTimeZoneId = PREVIEW_ZONE
    )
}

@PreviewTest
@Preview(name = "Weather Detail Clear Day Metric", showBackground = true, widthDp = 411, heightDp = 1280)
@Composable
fun WeatherDetailClearDayMetricPreview() {
    val trail = WeatherSubject.Trail(PREVIEW_COORD, HikeId("h1"), "Thumsee Loop")
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        WeatherDetailScreen(
            uiState = WeatherDetailUiState(
                badgeState = WeatherBadgeState.Reading(previewSnapshot(), trail),
                resolvedCityName = "Bad Reichenhall",
                forecastTimeZoneId = PREVIEW_ZONE,
                units = RegionalUnits(),
                nowEpochMillis = PREVIEW_NOW_MILLIS
            ),
            onClose = {},
            onRetry = {},
            onOpenUrl = {},
            locale = Locale.US,
            readerZoneId = ZoneId.of(PREVIEW_ZONE)
        )
    }
}

@PreviewTest
@Preview(name = "Weather Detail Storm Night Alerts Imperial", showBackground = true, widthDp = 411, heightDp = 1280)
@Composable
fun WeatherDetailStormNightAlertsImperialPreview() {
    val alerts = WeatherAlerts.Active(
        listOf(
            WeatherAlertSummary(
                id = "a1",
                summary = "Severe Thunderstorm Warning",
                severity = WeatherAlertSeverity.EXTREME,
                detailsUrl = "https://open-meteo.com",
                source = "National Meteorological Office"
            )
        )
    )
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        WeatherDetailScreen(
            uiState = WeatherDetailUiState(
                badgeState = WeatherBadgeState.Reading(
                    previewSnapshot(
                        icon = WeatherIcon.STORM,
                        conditionCode = WeatherConditionCode.THUNDERSTORM,
                        isDaylight = false,
                        temperatureCelsius = 8.0,
                        alerts = alerts
                    ),
                    WeatherSubject.Me(PREVIEW_COORD)
                ),
                forecastTimeZoneId = PREVIEW_ZONE,
                units = RegionalUnits(
                    distance = DistanceUnit.IMPERIAL,
                    temperature = TemperatureUnit.FAHRENHEIT,
                    pressure = PressureUnit.INCHES_OF_MERCURY,
                    precipitation = PrecipitationUnit.INCHES_PER_HOUR
                ),
                nowEpochMillis = PREVIEW_NOW_MILLIS
            ),
            onClose = {},
            onRetry = {},
            onOpenUrl = {},
            locale = Locale.US,
            readerZoneId = ZoneId.of(PREVIEW_ZONE)
        )
    }
}

@PreviewTest
@Preview(name = "Weather Detail Stale Refresh Failed", showBackground = true, widthDp = 411, heightDp = 900)
@Composable
fun WeatherDetailStaleRefreshFailedPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        WeatherDetailScreen(
            uiState = WeatherDetailUiState(
                badgeState = WeatherBadgeState.Reading(
                    previewSnapshot(capturedAtMillis = PREVIEW_NOW_MILLIS - 45L * 60L * 1_000L),
                    WeatherSubject.Place(PREVIEW_COORD, "Budapest")
                ),
                forecastTimeZoneId = PREVIEW_ZONE,
                units = RegionalUnits(),
                nowEpochMillis = PREVIEW_NOW_MILLIS,
                refreshStatus = WeatherRefreshStatus.FAILED
            ),
            onClose = {},
            onRetry = {},
            onOpenUrl = {},
            locale = Locale.US,
            readerZoneId = ZoneId.of(PREVIEW_ZONE)
        )
    }
}

@PreviewTest
@Preview(name = "Weather Detail Unavailable", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun WeatherDetailUnavailablePreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        WeatherDetailScreen(
            uiState = WeatherDetailUiState(
                badgeState = WeatherBadgeState.Unavailable(WeatherSubject.Place(PREVIEW_COORD, "Budapest")),
                nowEpochMillis = PREVIEW_NOW_MILLIS
            ),
            onClose = {},
            onRetry = {},
            onOpenUrl = {},
            locale = Locale.US,
            readerZoneId = ZoneId.of(PREVIEW_ZONE)
        )
    }
}

@PreviewTest
@Preview(
    name = "Weather Detail 200% Font Scale",
    showBackground = true,
    widthDp = 411,
    heightDp = 1100,
    fontScale = 2.0f
)
@Composable
fun WeatherDetailLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        WeatherDetailScreen(
            uiState = WeatherDetailUiState(
                badgeState = WeatherBadgeState.Reading(previewSnapshot(), WeatherSubject.Me(PREVIEW_COORD)),
                forecastTimeZoneId = PREVIEW_ZONE,
                units = RegionalUnits(),
                nowEpochMillis = PREVIEW_NOW_MILLIS
            ),
            onClose = {},
            onRetry = {},
            onOpenUrl = {},
            locale = Locale.US,
            readerZoneId = ZoneId.of(PREVIEW_ZONE)
        )
    }
}

@PreviewTest
@Preview(name = "Weather Badges Light And Dark Chrome", showBackground = true, widthDp = 411, heightDp = 180)
@Composable
fun WeatherBadgesLightAndDarkPreview() {
    val fresh = WeatherBadgeState.Reading(previewSnapshot(), WeatherSubject.Me(PREVIEW_COORD))
    val stale = WeatherBadgeState.Reading(
        previewSnapshot(capturedAtMillis = PREVIEW_NOW_MILLIS - 45L * 60L * 1_000L),
        WeatherSubject.Me(PREVIEW_COORD)
    )
    val unavailable = WeatherBadgeState.Unavailable(WeatherSubject.Me(PREVIEW_COORD))

    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        androidx.compose.foundation.layout.Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            OpenHikesMapChromeTheme(darkTheme = false) {
                Surface {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(8.dp)) {
                        PreviewWeatherBadge(fresh)
                        PreviewWeatherBadge(stale)
                        PreviewWeatherBadge(unavailable)
                    }
                }
            }
            OpenHikesMapChromeTheme(darkTheme = true) {
                Surface {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(8.dp)) {
                        PreviewWeatherBadge(fresh)
                        PreviewWeatherBadge(stale)
                        PreviewWeatherBadge(unavailable)
                    }
                }
            }
        }
    }
}

/** A badge read at the previews’ fixed time, whose tap does nothing. */
@Composable
private fun PreviewWeatherBadge(state: WeatherBadgeState) {
    WeatherBadge(state, TemperatureUnit.CELSIUS, onClick = {}, nowEpochMillisProvider = { PREVIEW_NOW_MILLIS })
}
