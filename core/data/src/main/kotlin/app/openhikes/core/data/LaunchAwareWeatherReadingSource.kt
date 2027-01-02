package app.openhikes.core.data

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import app.openhikes.core.network.HttpNwsWeatherAlertSource
import app.openhikes.core.network.HttpOpenMeteoWeatherDataSource
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Routes weather forecast fetches to deterministic UI-test fixtures when `ui_test_weather` is
 * configured, disables live weather traffic during unrelated UI tests, and in production joins
 * [HttpOpenMeteoWeatherDataSource]'s forecast with [HttpNwsWeatherAlertSource]'s official warnings.
 */
@Singleton
internal class LaunchAwareWeatherReadingSource @Inject constructor(
    httpSource: HttpOpenMeteoWeatherDataSource,
    alertSource: HttpNwsWeatherAlertSource,
    private val launchConfigHolder: LaunchConfigHolder,
    private val clock: OpenHikesClock
) : WeatherReadingSource {
    private val productionSource = AlertingWeatherReadingSource(
        forecastSource = httpSource,
        alertSource = alertSource,
        clock = clock
    )

    override suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot = fetchReading(coordinate) {}

    override suspend fun fetchReading(
        coordinate: GeoCoordinate,
        onForecast: suspend (WeatherSnapshot) -> Unit
    ): WeatherSnapshot {
        val config = launchConfigHolder.current.value
        val scenario = config.weatherScenarioName
        return when {
            scenario != null -> buildScenarioSnapshot(scenario, clock.nowEpochMillis())
            config.isUiTesting -> throw IOException("Weather network disabled during UI tests")
            else -> productionSource.fetchReading(coordinate, onForecast)
        }
    }

    override suspend fun recheckWarnings(reading: WeatherSnapshot, coordinate: GeoCoordinate): WeatherSnapshot {
        val config = launchConfigHolder.current.value
        val asksNobody = config.weatherScenarioName != null || config.isUiTesting
        return if (asksNobody) reading else productionSource.recheckWarnings(reading, coordinate)
    }

    companion object {
        private const val SEEDED_TEMP_C = 12.0
        private const val SEEDED_APPARENT_C = 10.0
        private const val SEEDED_DEW_POINT_C = 7.0
        private const val SEEDED_HUMIDITY = 0.72
        private const val SEEDED_CLOUD_COVER = 0.45
        private const val SEEDED_PRESSURE_HPA = 1013.0
        private const val SEEDED_UV = 3
        private const val SEEDED_VISIBILITY_M = 10_000.0
        private const val SEEDED_WIND_MPS = 3.89 // ~14 km/h
        private const val SEEDED_WIND_DIR_DEG = 315.0
        private const val SEEDED_GUST_MPS = 6.11 // ~22 km/h
        private const val WET_HOUR_INDEX = 4
        private const val WET_HOUR_CHANCE = 0.6
        private const val HOURLY_PEAK_C = 16.0
        private const val HOURLY_SWING_C = 4.0
        private const val WET_DAY_INDEX = 2
        private const val WET_DAY_CHANCE = 0.7
        private const val DAILY_PEAK_C = 18.0
        private const val DAILY_SWING_C = 6.0
        private const val STALE_AGE_MILLIS = 45L * 60L * 1_000L
        private const val SUNRISE_HOUR = 6
        private const val SUNSET_HOUR = 20
        private const val CIVIL_DUSK_OFFSET_MILLIS = 35L * 60L * 1_000L
        private const val DAY_MILLIS = 86_400_000L
        private const val SEEDED_ZONE = "Europe/Berlin"

        fun buildScenarioSnapshot(scenario: String, nowEpochMillis: Long): WeatherSnapshot = when (scenario) {
            WeatherLaunchScenarios.UNAVAILABLE -> throw IOException("Simulated weather outage")
            WeatherLaunchScenarios.ALERTS -> createSeededSnapshot(
                nowEpochMillis = nowEpochMillis,
                capturedAtMillis = nowEpochMillis,
                alerts = WeatherAlerts.Active(
                    listOf(
                        WeatherAlertSummary(
                            id = "alert-wind-1",
                            summary = "Mountain Wind Advisory",
                            severity = WeatherAlertSeverity.MODERATE,
                            detailsUrl = "https://open-meteo.com",
                            source = "Alpine Weather Service"
                        ),
                        WeatherAlertSummary(
                            id = "alert-storm-1",
                            summary = "Severe Thunderstorm Warning",
                            severity = WeatherAlertSeverity.EXTREME,
                            detailsUrl = "https://open-meteo.com",
                            source = "National Meteorological Office"
                        )
                    )
                ),
                includeDaylightTimes = true
            )
            WeatherLaunchScenarios.STALE -> createSeededSnapshot(
                nowEpochMillis = nowEpochMillis,
                capturedAtMillis = nowEpochMillis - STALE_AGE_MILLIS,
                alerts = WeatherAlerts.Unavailable,
                includeDaylightTimes = true
            )
            WeatherLaunchScenarios.ARCTIC -> createSeededSnapshot(
                nowEpochMillis = nowEpochMillis,
                capturedAtMillis = nowEpochMillis,
                alerts = WeatherAlerts.Clear,
                includeDaylightTimes = false
            )
            else -> createSeededSnapshot(
                nowEpochMillis = nowEpochMillis,
                capturedAtMillis = nowEpochMillis,
                alerts = WeatherAlerts.Clear,
                includeDaylightTimes = true
            )
        }

        private fun createSeededSnapshot(
            nowEpochMillis: Long,
            capturedAtMillis: Long,
            alerts: WeatherAlerts,
            includeDaylightTimes: Boolean
        ): WeatherSnapshot {
            val zone = ZoneId.of(SEEDED_ZONE)
            val startOfToday = Instant.ofEpochMilli(nowEpochMillis)
                .atZone(zone)
                .toLocalDate()
                .atStartOfDay(zone)
            val todayStartMillis = startOfToday.toInstant().toEpochMilli()
            val sunriseMillis = if (includeDaylightTimes) {
                startOfToday.plusHours(SUNRISE_HOUR.toLong()).toInstant().toEpochMilli()
            } else {
                null
            }
            val sunsetMillis = if (includeDaylightTimes) {
                startOfToday.plusHours(SUNSET_HOUR.toLong()).toInstant().toEpochMilli()
            } else {
                null
            }
            val duskMillis = sunsetMillis?.plus(CIVIL_DUSK_OFFSET_MILLIS)

            val hourly = buildSeededHours(nowEpochMillis)
            val days = buildSeededDays(todayStartMillis, sunriseMillis, sunsetMillis, duskMillis)
            val todayDaylight = days.first().daylight

            return WeatherSnapshot(
                icon = WeatherIcon.PARTLY_CLOUDY_DAY,
                temperatureCelsius = SEEDED_TEMP_C,
                conditionCode = WeatherConditionCode.PARTLY_CLOUDY,
                isDaylight = true,
                capturedAtEpochMillis = capturedAtMillis,
                conditions = WeatherConditions(
                    apparentTemperatureCelsius = SEEDED_APPARENT_C,
                    dewPointCelsius = SEEDED_DEW_POINT_C,
                    humidityFraction = SEEDED_HUMIDITY,
                    cloudCoverFraction = SEEDED_CLOUD_COVER,
                    pressureHpa = SEEDED_PRESSURE_HPA,
                    uvIndex = WeatherUvIndex(value = SEEDED_UV, category = WeatherUvCategory.MODERATE),
                    visibilityMeters = SEEDED_VISIBILITY_M,
                    precipitationMmPerHour = 0.0,
                    wind = WeatherWind(
                        speedMetersPerSecond = SEEDED_WIND_MPS,
                        directionDegrees = SEEDED_WIND_DIR_DEG,
                        gustMetersPerSecond = SEEDED_GUST_MPS
                    )
                ),
                hourly = hourly,
                days = days,
                daylight = todayDaylight,
                alerts = alerts,
                forecastTimeZoneId = SEEDED_ZONE
            )
        }

        private fun buildSeededHours(nowEpochMillis: Long): List<WeatherHourSummary> {
            val hourStartMillis = (nowEpochMillis / WeatherHourlyPolicy.HOUR_MILLIS) * WeatherHourlyPolicy.HOUR_MILLIS
            return List(WeatherHourlyPolicy.HORIZON) { offset ->
                val temp = HOURLY_PEAK_C - abs(offset - WET_HOUR_INDEX) * HOURLY_SWING_C / WET_HOUR_INDEX.toDouble()
                WeatherHourSummary(
                    epochMillis = hourStartMillis + offset * WeatherHourlyPolicy.HOUR_MILLIS,
                    icon = if (offset == WET_HOUR_INDEX) WeatherIcon.RAIN else WeatherIcon.PARTLY_CLOUDY_DAY,
                    temperatureCelsius = temp,
                    precipitationChance = if (offset == WET_HOUR_INDEX) WET_HOUR_CHANCE else 0.0
                )
            }
        }

        private fun buildSeededDays(
            todayStartMillis: Long,
            sunriseMillis: Long?,
            sunsetMillis: Long?,
            duskMillis: Long?
        ): List<WeatherDaySummary> = List(WeatherDailyPolicy.HORIZON) { offset ->
            val high = DAILY_PEAK_C - abs(offset - WET_DAY_INDEX) * DAILY_SWING_C / WET_DAY_INDEX.toDouble()
            val shift = offset * DAY_MILLIS
            WeatherDaySummary(
                epochMillis = todayStartMillis + shift,
                icon = if (offset == WET_DAY_INDEX) WeatherIcon.RAIN else WeatherIcon.PARTLY_CLOUDY_DAY,
                highTemperatureCelsius = high,
                lowTemperatureCelsius = high - DAILY_SWING_C,
                precipitationChance = if (offset == WET_DAY_INDEX) WET_DAY_CHANCE else 0.0,
                sunriseEpochMillis = sunriseMillis?.plus(shift),
                sunsetEpochMillis = sunsetMillis?.plus(shift),
                civilDuskEpochMillis = duskMillis?.plus(shift)
            )
        }
    }
}
