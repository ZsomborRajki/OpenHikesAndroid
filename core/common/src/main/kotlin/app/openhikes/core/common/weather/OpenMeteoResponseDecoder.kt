package app.openhikes.core.common.weather

import app.openhikes.core.model.SolarCivilDusk
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherForecastDay
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_HOUR = 3_600.0
private const val SECONDS_PER_DAY = 86_400L
private const val MAX_UTC_OFFSET_SECONDS = 64_800
private const val PERCENT_TO_FRACTION = 100.0
private const val DEFAULT_VISIBILITY_METERS = 10_000.0
private const val DEFAULT_PRESSURE_HPA = 1013.25
private const val MIN_GUST_DELTA_MPS = 0.25

/**
 * Pure-JVM decoder translating an Open-Meteo `/v1/forecast` JSON response (`timeformat=unixtime`,
 * `wind_speed_unit=ms`, `timezone=auto`) into a provider-agnostic [WeatherSnapshot].
 */
object OpenMeteoResponseDecoder {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun decode(rawJson: String, fallbackLatitude: Double = 0.0): WeatherSnapshot {
        val payload = json.decodeFromString(OpenMeteoResponsePayload.serializer(), rawJson)
        val current = payload.current
            ?: throw IllegalArgumentException("Open-Meteo response missing current weather block")
        val capturedAtMillis = current.timeSeconds * MILLIS_PER_SECOND
        val latitude = payload.latitude ?: fallbackLatitude
        val zoneId = resolveZoneId(payload.timezone, payload.utcOffsetSeconds)
        val isDay = (current.isDay ?: 1) != 0
        val conditionCode = WeatherConditionCode.fromWmoCode(current.weatherCode ?: 0)
        val icon = conditionCode.icon(isDay = isDay)

        val currentHourIndex = findNearestHourIndex(payload.hourly?.timeSeconds, current.timeSeconds)
        val conditions = buildConditions(current, payload.hourly, currentHourIndex)
        val hourlySummaries = buildHourlySummaries(payload.hourly, capturedAtMillis)
        val dailySummaries = buildDailySummaries(
            daily = payload.daily,
            latitude = latitude,
            capturedAtMillis = capturedAtMillis,
            utcOffsetSeconds = payload.utcOffsetSeconds,
            zoneId = zoneId
        )
        val daylight = resolveReadingDaylight(dailySummaries, capturedAtMillis, zoneId)

        return WeatherSnapshot(
            icon = icon,
            temperatureCelsius = current.temperatureCelsius,
            conditionCode = conditionCode,
            isDaylight = isDay,
            capturedAtEpochMillis = capturedAtMillis,
            conditions = conditions,
            hourly = hourlySummaries,
            days = dailySummaries,
            daylight = daylight,
            // Open-Meteo's free Forecast API has no severe-weather alerting feed; carry
            // Unavailable rather than Clear so the UI never claims the ridge is clear of alerts.
            alerts = WeatherAlerts.Unavailable,
            forecastTimeZoneId = payload.timezone?.takeIf { it.isNotBlank() }
        )
    }
}

private data class HourlyConditionSamples(val dewPointCelsius: Double, val visibilityMeters: Double, val uvRaw: Int)

private fun resolveZoneId(timezoneName: String?, utcOffsetSeconds: Int?): ZoneId {
    val named = timezoneName?.takeIf { it.isNotBlank() }?.let { name ->
        runCatching { ZoneId.of(name) }.getOrNull()
    }
    return named ?: validZoneOffset(utcOffsetSeconds) ?: ZoneOffset.UTC
}

private fun validZoneOffset(utcOffsetSeconds: Int?): ZoneOffset? = utcOffsetSeconds
    ?.takeIf { it in -MAX_UTC_OFFSET_SECONDS..MAX_UTC_OFFSET_SECONDS }
    ?.let(ZoneOffset::ofTotalSeconds)

private fun buildConditions(
    current: OpenMeteoCurrentPayload,
    hourly: OpenMeteoHourlyPayload?,
    hourIndex: Int?
): WeatherConditions {
    val humidityFraction = ((current.relativeHumidityPercent ?: 0.0) / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0)
    val cloudCoverFraction = ((current.cloudCoverPercent ?: 0.0) / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0)
    val samples = extractHourlySamples(current, humidityFraction, hourly, hourIndex)
    val sustainedSpeed = (current.windSpeedMps ?: 0.0).coerceAtLeast(0.0)
    val gustSpeed = current.windGustsMps
        ?.takeIf { it.isFinite() && it > sustainedSpeed + MIN_GUST_DELTA_MPS }

    return WeatherConditions(
        apparentTemperatureCelsius = current.apparentTemperatureCelsius ?: current.temperatureCelsius,
        dewPointCelsius = samples.dewPointCelsius,
        humidityFraction = humidityFraction,
        cloudCoverFraction = cloudCoverFraction,
        pressureHpa = current.pressureMslHpa ?: DEFAULT_PRESSURE_HPA,
        uvIndex = WeatherUvIndex(value = samples.uvRaw),
        visibilityMeters = samples.visibilityMeters,
        precipitationMmPerHour = resolvePrecipitationRateMmPerHour(current.precipitationMm, current.intervalSeconds),
        wind = WeatherWind(
            speedMetersPerSecond = sustainedSpeed,
            directionDegrees = current.windDirectionDegrees ?: 0.0,
            gustMetersPerSecond = gustSpeed
        )
    )
}

private fun resolvePrecipitationRateMmPerHour(accumulationMm: Double?, intervalSeconds: Int?): Double {
    val rawMm = accumulationMm?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
    return if (rawMm > 0.0 && intervalSeconds != null && intervalSeconds > 0) {
        rawMm * (SECONDS_PER_HOUR / intervalSeconds.toDouble())
    } else {
        rawMm
    }
}

private fun extractHourlySamples(
    current: OpenMeteoCurrentPayload,
    humidityFraction: Double,
    hourly: OpenMeteoHourlyPayload?,
    hourIndex: Int?
): HourlyConditionSamples {
    val dewPoint = hourIndex?.let { hourly?.dewPointCelsius?.getOrNull(it) }
        ?: SolarCivilDusk.estimateDewPointCelsius(current.temperatureCelsius, humidityFraction)
    val visibilityMeters = hourIndex?.let { hourly?.visibilityMeters?.getOrNull(it) }
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?: DEFAULT_VISIBILITY_METERS
    val uvRaw = hourIndex?.let { hourly?.uvIndex?.getOrNull(it) }
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.roundToInt()
        ?: 0
    return HourlyConditionSamples(dewPointCelsius = dewPoint, visibilityMeters = visibilityMeters, uvRaw = uvRaw)
}

private fun buildHourlySummaries(hourly: OpenMeteoHourlyPayload?, capturedAtMillis: Long): List<WeatherHourSummary> {
    if (hourly == null || hourly.timeSeconds.isEmpty()) return emptyList()
    val raw = buildList(hourly.timeSeconds.size) {
        for (i in hourly.timeSeconds.indices) {
            val temp = hourly.temperatureCelsius.getOrNull(i) ?: continue
            val code = WeatherConditionCode.fromWmoCode(hourly.weatherCode.getOrNull(i) ?: 0)
            val isDay = (hourly.isDay.getOrNull(i) ?: 1) != 0
            val precipChance = ((hourly.precipitationProbabilityPercent.getOrNull(i) ?: 0.0) / PERCENT_TO_FRACTION)
                .coerceIn(0.0, 1.0)
            add(
                WeatherHourSummary(
                    epochMillis = hourly.timeSeconds[i] * MILLIS_PER_SECOND,
                    icon = code.icon(isDay = isDay),
                    temperatureCelsius = temp,
                    precipitationChance = precipChance
                )
            )
        }
    }
    return WeatherHourSummary.upcoming(raw, asOfEpochMillis = capturedAtMillis)
        .take(WeatherHourlyPolicy.HORIZON)
}

private fun buildDailySummaries(
    daily: OpenMeteoDailyPayload?,
    latitude: Double,
    capturedAtMillis: Long,
    utcOffsetSeconds: Int?,
    zoneId: ZoneId
): List<WeatherDaySummary> {
    if (daily == null || daily.timeSeconds.isEmpty()) return emptyList()
    val responseOffset = validZoneOffset(utcOffsetSeconds)
    val raw = daily.timeSeconds.indices.mapNotNull { i ->
        val high = daily.temperatureMaxCelsius.getOrNull(i)
        val low = daily.temperatureMinCelsius.getOrNull(i)
        if (high == null || low == null) {
            null
        } else {
            val rawDaySec = daily.timeSeconds[i]
            val dayStartMillis = normalizeDailyStartEpochMillis(rawDaySec, responseOffset, zoneId)
            val code = WeatherConditionCode.fromWmoCode(daily.weatherCode.getOrNull(i) ?: 0)
            val precipChance =
                ((daily.precipitationProbabilityMaxPercent.getOrNull(i) ?: 0.0) / PERCENT_TO_FRACTION)
                    .coerceIn(0.0, 1.0)
            val (sunriseMillis, sunsetMillis) = resolveDaylightBoundsMillis(
                dayRawSec = rawDaySec,
                rawSunriseSec = daily.sunriseSeconds.getOrNull(i),
                rawSunsetSec = daily.sunsetSeconds.getOrNull(i)
            )
            val civilDuskMillis = SolarCivilDusk.civilDuskEpochMillis(latitude, sunsetMillis)
            WeatherDaySummary(
                epochMillis = dayStartMillis,
                icon = code.icon(isDay = true),
                highTemperatureCelsius = high,
                lowTemperatureCelsius = low,
                precipitationChance = precipChance,
                sunriseEpochMillis = sunriseMillis,
                sunsetEpochMillis = sunsetMillis,
                civilDuskEpochMillis = civilDuskMillis
            )
        }
    }
    return WeatherDaySummary.upcoming(raw, asOfEpochMillis = capturedAtMillis, zoneId = zoneId)
        .take(WeatherDailyPolicy.HORIZON)
}

/**
 * Open-Meteo applies the request-time `utc_offset_seconds` uniformly to every `daily.time` bucket.
 * Recovering the bucket's calendar date with that fixed offset and anchoring it at local midnight
 * in [zoneId] prevents duplicate/shifted weekdays across spring and autumn DST transitions.
 */
private fun normalizeDailyStartEpochMillis(dayRawSec: Long, responseOffset: ZoneOffset?, zoneId: ZoneId): Long =
    if (responseOffset != null) {
        val calendarDate = Instant.ofEpochSecond(dayRawSec).atOffset(responseOffset).toLocalDate()
        calendarDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
    } else {
        dayRawSec * MILLIS_PER_SECOND
    }

/**
 * Normalizes Open-Meteo's polar no-event daylight placeholders (such as `sunrise == daily.time` and
 * `sunset == daily.time` during polar night, or non-positive / ≥24 h spans) to `null`.
 */
private fun resolveDaylightBoundsMillis(
    dayRawSec: Long,
    rawSunriseSec: Long?,
    rawSunsetSec: Long?
): Pair<Long?, Long?> {
    val rise = rawSunriseSec?.takeIf { it > 0L }
    val set = rawSunsetSec?.takeIf { it > 0L }
    val isPolarPlaceholder = when {
        rise != null && set != null -> set <= rise || (set - rise) >= SECONDS_PER_DAY
        rise != null -> rise == dayRawSec
        set != null -> set == dayRawSec
        else -> true
    }
    return if (isPolarPlaceholder) {
        null to null
    } else {
        rise?.times(MILLIS_PER_SECOND) to set?.times(MILLIS_PER_SECOND)
    }
}

private fun resolveReadingDaylight(
    days: List<WeatherDaySummary>,
    capturedAtMillis: Long,
    zoneId: ZoneId
): WeatherDaylight? {
    if (days.isEmpty()) return null
    val starts = days.map { it.epochMillis }
    val index = WeatherForecastDay.indexContaining(capturedAtMillis, starts, zoneId) ?: 0
    return days[index].daylight
}

private fun findNearestHourIndex(times: List<Long>?, targetSeconds: Long): Int? {
    if (times.isNullOrEmpty()) return null
    var bestIndex = 0
    var bestDelta = Long.MAX_VALUE
    for (i in times.indices) {
        val delta = abs(times[i] - targetSeconds)
        if (delta < bestDelta) {
            bestDelta = delta
            bestIndex = i
        }
    }
    return bestIndex
}

@Serializable
private data class OpenMeteoResponsePayload(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val timezone: String? = null,
    @SerialName("utc_offset_seconds")
    val utcOffsetSeconds: Int? = null,
    val current: OpenMeteoCurrentPayload? = null,
    val hourly: OpenMeteoHourlyPayload? = null,
    val daily: OpenMeteoDailyPayload? = null
)

@Serializable
private data class OpenMeteoCurrentPayload(
    @SerialName("time")
    val timeSeconds: Long,
    @SerialName("interval")
    val intervalSeconds: Int? = null,
    @SerialName("temperature_2m")
    val temperatureCelsius: Double,
    @SerialName("relative_humidity_2m")
    val relativeHumidityPercent: Double? = null,
    @SerialName("apparent_temperature")
    val apparentTemperatureCelsius: Double? = null,
    @SerialName("is_day")
    val isDay: Int? = null,
    @SerialName("precipitation")
    val precipitationMm: Double? = null,
    @SerialName("weather_code")
    val weatherCode: Int? = null,
    @SerialName("cloud_cover")
    val cloudCoverPercent: Double? = null,
    @SerialName("pressure_msl")
    val pressureMslHpa: Double? = null,
    @SerialName("wind_speed_10m")
    val windSpeedMps: Double? = null,
    @SerialName("wind_direction_10m")
    val windDirectionDegrees: Double? = null,
    @SerialName("wind_gusts_10m")
    val windGustsMps: Double? = null
)

@Serializable
private data class OpenMeteoHourlyPayload(
    @SerialName("time")
    val timeSeconds: List<Long> = emptyList(),
    @SerialName("temperature_2m")
    val temperatureCelsius: List<Double?> = emptyList(),
    @SerialName("dew_point_2m")
    val dewPointCelsius: List<Double?> = emptyList(),
    @SerialName("precipitation_probability")
    val precipitationProbabilityPercent: List<Double?> = emptyList(),
    @SerialName("weather_code")
    val weatherCode: List<Int?> = emptyList(),
    @SerialName("visibility")
    val visibilityMeters: List<Double?> = emptyList(),
    @SerialName("uv_index")
    val uvIndex: List<Double?> = emptyList(),
    @SerialName("is_day")
    val isDay: List<Int?> = emptyList()
)

@Serializable
private data class OpenMeteoDailyPayload(
    @SerialName("time")
    val timeSeconds: List<Long> = emptyList(),
    @SerialName("weather_code")
    val weatherCode: List<Int?> = emptyList(),
    @SerialName("temperature_2m_max")
    val temperatureMaxCelsius: List<Double?> = emptyList(),
    @SerialName("temperature_2m_min")
    val temperatureMinCelsius: List<Double?> = emptyList(),
    @SerialName("sunrise")
    val sunriseSeconds: List<Long?> = emptyList(),
    @SerialName("sunset")
    val sunsetSeconds: List<Long?> = emptyList(),
    @SerialName("precipitation_probability_max")
    val precipitationProbabilityMaxPercent: List<Double?> = emptyList()
)
