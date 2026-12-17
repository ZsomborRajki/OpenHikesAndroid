package app.openhikes.core.testing

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSource
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherPlaceNameSource
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Pure-JVM fake [WeatherReadingSource] supporting scripted answers, failures, and custom async hooks.
 */
class FakeWeatherReadingSource(
    var provider: suspend (GeoCoordinate) -> WeatherSnapshot = { WeatherTestFixtures.snapshot() }
) : WeatherReadingSource {
    val requestedCoordinates: MutableList<GeoCoordinate> = mutableListOf()

    override suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot {
        requestedCoordinates.add(coordinate)
        return provider(coordinate)
    }

    fun failWith(message: String = "Network unavailable") {
        provider = { throw IOException(message) }
    }
}

/**
 * Pure-JVM fake [WeatherAlertSource] standing in for an issuing authority: scripted answers,
 * failures, and the coordinates it was asked about.
 */
class FakeWeatherAlertSource(var provider: suspend (GeoCoordinate) -> WeatherAlerts = { WeatherAlerts.Clear }) :
    WeatherAlertSource {
    val requestedCoordinates: MutableList<GeoCoordinate> = mutableListOf()

    override suspend fun fetchAlerts(coordinate: GeoCoordinate): WeatherAlerts {
        requestedCoordinates.add(coordinate)
        return provider(coordinate)
    }

    fun answer(alerts: WeatherAlerts) {
        provider = { alerts }
    }

    fun failWith(message: String = "Warning source unavailable") {
        provider = { throw IOException(message) }
    }
}

/**
 * Pure-JVM fake [WeatherPlaceNameSource] recording reverse-geocode calls.
 */
class FakeWeatherPlaceNameSource(var provider: suspend (GeoCoordinate) -> WeatherPlaceDescription? = { null }) :
    WeatherPlaceNameSource {
    val requestedCoordinates: MutableList<GeoCoordinate> = mutableListOf()

    override suspend fun resolvePlace(coordinate: GeoCoordinate): WeatherPlaceDescription? {
        requestedCoordinates.add(coordinate)
        return provider(coordinate)
    }
}

/**
 * Deterministic weather fixtures shared across pure-JVM, Compose, and screenshot tests.
 */
object WeatherTestFixtures {
    const val DEFAULT_NOW_MILLIS = 1_750_000_000_000L // 2025-06-15T15:06:40Z
    const val BERLIN_ZONE = "Europe/Berlin"
    val THUMSEE_COORDINATE = GeoCoordinate(latitude = 47.674, longitude = 13.019)
    val BUDAPEST_COORDINATE = GeoCoordinate(latitude = 47.4979, longitude = 19.0402)
    val VIENNA_COORDINATE = GeoCoordinate(latitude = 48.2082, longitude = 16.3738)

    fun conditions(
        apparentCelsius: Double = 10.0,
        dewPointCelsius: Double = 7.0,
        humidityFraction: Double = 0.72,
        cloudCoverFraction: Double = 0.45,
        pressureHpa: Double = 1013.0,
        uvValue: Int = 3,
        visibilityMeters: Double = 10_000.0,
        precipitationMmPerHour: Double = 0.0,
        windSpeedMps: Double = 3.89,
        windDirectionDegrees: Double = 315.0,
        gustSpeedMps: Double? = 6.11
    ): WeatherConditions = WeatherConditions(
        apparentTemperatureCelsius = apparentCelsius,
        dewPointCelsius = dewPointCelsius,
        humidityFraction = humidityFraction,
        cloudCoverFraction = cloudCoverFraction,
        pressureHpa = pressureHpa,
        uvIndex = WeatherUvIndex(value = uvValue, category = WeatherUvCategory.fromIndex(uvValue)),
        visibilityMeters = visibilityMeters,
        precipitationMmPerHour = precipitationMmPerHour,
        wind = WeatherWind(
            speedMetersPerSecond = windSpeedMps,
            directionDegrees = windDirectionDegrees,
            gustMetersPerSecond = gustSpeedMps
        )
    )

    fun snapshot(
        nowEpochMillis: Long = DEFAULT_NOW_MILLIS,
        capturedAtEpochMillis: Long = nowEpochMillis,
        temperatureCelsius: Double = 12.0,
        icon: WeatherIcon? = WeatherIcon.PARTLY_CLOUDY_DAY,
        conditionCode: WeatherConditionCode? = WeatherConditionCode.PARTLY_CLOUDY,
        isDaylight: Boolean? = true,
        alerts: WeatherAlerts? = WeatherAlerts.Clear,
        includeDaylightTimes: Boolean = true,
        zoneIdString: String = BERLIN_ZONE,
        conditions: WeatherConditions = conditions()
    ): WeatherSnapshot {
        val zone = ZoneId.of(zoneIdString)
        val startOfToday = Instant.ofEpochMilli(nowEpochMillis)
            .atZone(zone)
            .toLocalDate()
            .atStartOfDay(zone)
        val todayStartMillis = startOfToday.toInstant().toEpochMilli()
        val sunriseMillis = if (includeDaylightTimes) startOfToday.plusHours(6).toInstant().toEpochMilli() else null
        val sunsetMillis = if (includeDaylightTimes) startOfToday.plusHours(20).toInstant().toEpochMilli() else null
        val duskMillis = sunsetMillis?.plus(35L * 60L * 1_000L)

        val hourBase = (nowEpochMillis / WeatherHourlyPolicy.HOUR_MILLIS) * WeatherHourlyPolicy.HOUR_MILLIS
        val hours = List(WeatherHourlyPolicy.HORIZON) { offset ->
            val temp = 16.0 - abs(offset - 4) * 1.0
            WeatherHourSummary(
                epochMillis = hourBase + offset * WeatherHourlyPolicy.HOUR_MILLIS,
                icon = if (offset == 4) WeatherIcon.RAIN else WeatherIcon.PARTLY_CLOUDY_DAY,
                temperatureCelsius = temp,
                precipitationChance = if (offset == 4) 0.6 else 0.0
            )
        }
        val days = List(WeatherDailyPolicy.HORIZON) { offset ->
            val high = 18.0 - abs(offset - 2) * 3.0
            val shift = offset * 86_400_000L
            WeatherDaySummary(
                epochMillis = todayStartMillis + shift,
                icon = if (offset == 2) WeatherIcon.RAIN else WeatherIcon.PARTLY_CLOUDY_DAY,
                highTemperatureCelsius = high,
                lowTemperatureCelsius = high - 6.0,
                precipitationChance = if (offset == 2) 0.7 else 0.0,
                sunriseEpochMillis = sunriseMillis?.plus(shift),
                sunsetEpochMillis = sunsetMillis?.plus(shift),
                civilDuskEpochMillis = duskMillis?.plus(shift)
            )
        }
        return WeatherSnapshot(
            icon = icon,
            temperatureCelsius = temperatureCelsius,
            conditionCode = conditionCode,
            isDaylight = isDaylight,
            capturedAtEpochMillis = capturedAtEpochMillis,
            conditions = conditions,
            hourly = hours,
            days = days,
            daylight = days.first().daylight,
            alerts = alerts,
            forecastTimeZoneId = zoneIdString
        )
    }

    fun severeAlert(
        id: String = "storm-1",
        summary: String = "Severe Thunderstorm Warning",
        severity: WeatherAlertSeverity = WeatherAlertSeverity.SEVERE,
        source: String = "National Meteorological Office",
        detailsUrl: String = "https://open-meteo.com",
        endsAtEpochMillis: Long? = null,
        replacesIds: List<String> = emptyList()
    ): WeatherAlertSummary = WeatherAlertSummary(
        id = id,
        summary = summary,
        severity = severity,
        detailsUrl = detailsUrl,
        source = source,
        endsAtEpochMillis = endsAtEpochMillis,
        replacesIds = replacesIds
    )
}
