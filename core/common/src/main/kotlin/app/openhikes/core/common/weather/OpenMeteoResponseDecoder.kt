package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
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
private const val SECONDS_PER_HOUR_LONG = 3_600L
private const val SECONDS_PER_DAY = 86_400L
private const val MAX_UTC_OFFSET_SECONDS = 64_800
private const val PERCENT_TO_FRACTION = 100.0
private const val MIN_GUST_DELTA_MPS = 0.25
private const val MIN_MAGNUS_TEMPERATURE_C = -243.0

/**
 * Pure-JVM decoder translating an Open-Meteo `/v1/forecast` JSON response (`timeformat=unixtime`,
 * `wind_speed_unit=ms`, `timezone=auto`) into a provider-agnostic [WeatherSnapshot].
 */
object OpenMeteoResponseDecoder {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun decode(rawJson: String, fallbackCoordinate: GeoCoordinate? = null): WeatherSnapshot {
        val payload = json.decodeFromString(OpenMeteoResponsePayload.serializer(), rawJson)
        val current = requireNotNull(payload.current) { "Open-Meteo response missing current weather block" }
        val timeSeconds = requireNotNull(current.timeSeconds?.takeIf { it > 0L }) {
            "Open-Meteo response missing current timestamp"
        }
        val temperatureCelsius = requireNotNull(current.temperatureCelsius?.takeIf { it.isFinite() }) {
            "Open-Meteo response missing current temperature"
        }
        val capturedAtMillis = timeSeconds * MILLIS_PER_SECOND
        val latitude = payload.latitude
        val longitude = payload.longitude
        val coordinate = if (latitude != null && longitude != null && GeoCoordinate.isOnGlobe(latitude, longitude)) {
            GeoCoordinate(latitude, longitude)
        } else {
            fallbackCoordinate
        }
        val zoneId = resolveZoneId(payload.timezone, payload.utcOffsetSeconds)
        val dailyEntries = buildDailyEntries(
            daily = payload.daily,
            coordinate = coordinate,
            utcOffsetSeconds = payload.utcOffsetSeconds,
            zoneId = zoneId
        )
        val dailySummaries = dailyEntries.mapNotNull { it.summary }
            .let { WeatherDaySummary.upcoming(it, asOfEpochMillis = capturedAtMillis, zoneId = zoneId) }
            .take(WeatherDailyPolicy.HORIZON)
        val daylight = resolveReadingDaylight(dailySummaries, dailyEntries, capturedAtMillis, zoneId)
        val isDay = parseIsDayFlag(current.isDay) ?: isDayFromDaylight(daylight, capturedAtMillis)
        val conditionCode = WeatherConditionCode.fromWmoCode(current.weatherCode)
        val icon = conditionCode?.icon(isDay = isDay ?: true)

        val currentHourIndex = findNearestHourIndex(payload.hourly?.timeSeconds, timeSeconds)
        val conditions = buildConditions(current, temperatureCelsius, payload.hourly, currentHourIndex)
        val hourlySummaries = buildHourlySummaries(
            hourly = payload.hourly,
            capturedAtMillis = capturedAtMillis,
            dailyEntries = dailyEntries,
            zoneId = zoneId
        )

        return WeatherSnapshot(
            icon = icon,
            temperatureCelsius = temperatureCelsius,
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

private data class DailyEntry(val dayStartMillis: Long, val daylight: WeatherDaylight, val summary: WeatherDaySummary?)

private data class HourlyConditionSamples(
    val dewPointCelsius: Double?,
    val visibilityMeters: Double?,
    val uvIndex: WeatherUvIndex?
)

private fun parseIsDayFlag(value: Int?): Boolean? = when (value) {
    0 -> false
    1 -> true
    else -> null
}

private fun isDayFromDaylight(daylight: WeatherDaylight?, epochMillis: Long): Boolean? {
    val sunrise = daylight?.sunriseEpochMillis
    val sunset = daylight?.sunsetEpochMillis
    return if (sunrise != null && sunset != null) epochMillis in sunrise until sunset else null
}

private fun isDayFromDailyEntries(entries: List<DailyEntry>, epochMillis: Long, zoneId: ZoneId): Boolean? {
    val index = entries.takeIf { it.isNotEmpty() }?.let { list ->
        WeatherForecastDay.indexContaining(epochMillis, list.map { it.dayStartMillis }, zoneId)
    }
    return index?.let { isDayFromDaylight(entries[it].daylight, epochMillis) }
}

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
    temperatureCelsius: Double,
    hourly: OpenMeteoHourlyPayload?,
    hourIndex: Int?
): WeatherConditions {
    val humidityFraction = current.relativeHumidityPercent
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.let { (it / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0) }
    val cloudCoverFraction = current.cloudCoverPercent
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.let { (it / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0) }
    val samples = extractHourlySamples(temperatureCelsius, humidityFraction, hourly, hourIndex)
    val sustainedSpeed = current.windSpeedMps?.takeIf { it.isFinite() && it >= 0.0 }
    val windDirection = current.windDirectionDegrees?.takeIf { it.isFinite() }
    val gustSpeed = if (sustainedSpeed != null) {
        current.windGustsMps?.takeIf { it.isFinite() && it > sustainedSpeed + MIN_GUST_DELTA_MPS }
    } else {
        current.windGustsMps?.takeIf { it.isFinite() && it >= 0.0 }
    }
    val wind = WeatherWind(
        speedMetersPerSecond = sustainedSpeed,
        directionDegrees = windDirection,
        gustMetersPerSecond = gustSpeed
    ).takeIf { it.hasAnyMeasurement }

    return WeatherConditions(
        apparentTemperatureCelsius = current.apparentTemperatureCelsius?.takeIf { it.isFinite() },
        dewPointCelsius = samples.dewPointCelsius,
        humidityFraction = humidityFraction,
        cloudCoverFraction = cloudCoverFraction,
        pressureHpa = current.pressureMslHpa?.takeIf { it.isFinite() && it > 0.0 },
        uvIndex = samples.uvIndex,
        visibilityMeters = samples.visibilityMeters,
        precipitationMmPerHour = resolvePrecipitationRateMmPerHour(current.precipitationMm, current.intervalSeconds),
        wind = wind
    )
}

private fun resolvePrecipitationRateMmPerHour(accumulationMm: Double?, intervalSeconds: Int?): Double? {
    val rawMm = accumulationMm?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
    return when {
        rawMm == 0.0 -> 0.0
        intervalSeconds != null && intervalSeconds > 0 -> rawMm * (SECONDS_PER_HOUR / intervalSeconds.toDouble())
        else -> null
    }
}

private fun extractHourlySamples(
    temperatureCelsius: Double,
    humidityFraction: Double?,
    hourly: OpenMeteoHourlyPayload?,
    hourIndex: Int?
): HourlyConditionSamples {
    val dewPoint = hourIndex?.let { hourly?.dewPointCelsius?.getOrNull(it) }
        ?.takeIf { it.isFinite() }
        ?: humidityFraction
            ?.takeIf { temperatureCelsius > MIN_MAGNUS_TEMPERATURE_C }
            ?.let { SolarCivilDusk.estimateDewPointCelsius(temperatureCelsius, it).takeIf(Double::isFinite) }
    val visibilityMeters = hourIndex?.let { hourly?.visibilityMeters?.getOrNull(it) }
        ?.takeIf { it.isFinite() && it >= 0.0 }
    val uvIndex = hourIndex?.let { hourly?.uvIndex?.getOrNull(it) }
        ?.takeIf { it.isFinite() && it >= 0.0 }
        ?.let { WeatherUvIndex(value = it.roundToInt()) }
    return HourlyConditionSamples(dewPointCelsius = dewPoint, visibilityMeters = visibilityMeters, uvIndex = uvIndex)
}

private fun buildHourlySummaries(
    hourly: OpenMeteoHourlyPayload?,
    capturedAtMillis: Long,
    dailyEntries: List<DailyEntry>,
    zoneId: ZoneId
): List<WeatherHourSummary> {
    if (hourly == null || hourly.timeSeconds.isEmpty()) return emptyList()
    val raw = hourly.timeSeconds.indices.mapNotNull { i ->
        val timeSec = hourly.timeSeconds[i]?.takeIf { it > 0L }
        val temp = hourly.temperatureCelsius.getOrNull(i)?.takeIf { it.isFinite() }
        if (timeSec == null || temp == null) {
            null
        } else {
            val hourMillis = timeSec * MILLIS_PER_SECOND
            val code = WeatherConditionCode.fromWmoCode(hourly.weatherCode.getOrNull(i))
            val isDay = parseIsDayFlag(hourly.isDay.getOrNull(i))
                ?: isDayFromDailyEntries(dailyEntries, hourMillis, zoneId)
                ?: true
            val precipChance = hourly.precipitationProbabilityPercent.getOrNull(i)
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let { (it / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0) }
            WeatherHourSummary(
                epochMillis = hourMillis,
                icon = code?.icon(isDay = isDay),
                temperatureCelsius = temp,
                precipitationChance = precipChance
            )
        }
    }
    return WeatherHourSummary.upcoming(raw, asOfEpochMillis = capturedAtMillis)
        .take(WeatherHourlyPolicy.HORIZON)
}

private fun buildDailyEntries(
    daily: OpenMeteoDailyPayload?,
    coordinate: GeoCoordinate?,
    utcOffsetSeconds: Int?,
    zoneId: ZoneId
): List<DailyEntry> {
    if (daily == null || daily.timeSeconds.isEmpty()) return emptyList()
    val responseOffset = validZoneOffset(utcOffsetSeconds)
    return daily.timeSeconds.indices.mapNotNull { i ->
        val rawDaySec = daily.timeSeconds[i]?.takeIf { it > 0L } ?: return@mapNotNull null
        val dayStartMillis = normalizeDailyStartEpochMillis(rawDaySec, responseOffset, zoneId)
        val (sunriseMillis, sunsetMillis) = resolveDaylightBoundsMillis(
            dayRawSec = rawDaySec,
            rawSunriseSec = daily.sunriseSeconds.getOrNull(i),
            rawSunsetSec = daily.sunsetSeconds.getOrNull(i)
        )
        val civilDuskMillis = coordinate?.let { SolarCivilDusk.civilDuskEpochMillis(it, sunsetMillis) }
        val high = daily.temperatureMaxCelsius.getOrNull(i)?.takeIf { it.isFinite() }
        val low = daily.temperatureMinCelsius.getOrNull(i)?.takeIf { it.isFinite() }
        val summary = if (high != null && low != null && high >= low) {
            val code = WeatherConditionCode.fromWmoCode(daily.weatherCode.getOrNull(i))
            val precipChance = daily.precipitationProbabilityMaxPercent.getOrNull(i)
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let { (it / PERCENT_TO_FRACTION).coerceIn(0.0, 1.0) }
            WeatherDaySummary(
                epochMillis = dayStartMillis,
                icon = code?.icon(isDay = true),
                highTemperatureCelsius = high,
                lowTemperatureCelsius = low,
                precipitationChance = precipChance,
                sunriseEpochMillis = sunriseMillis,
                sunsetEpochMillis = sunsetMillis,
                civilDuskEpochMillis = civilDuskMillis
            )
        } else {
            null
        }
        val daylight = summary?.daylight ?: WeatherDaylight(
            sunriseEpochMillis = sunriseMillis,
            sunsetEpochMillis = sunsetMillis,
            civilDuskEpochMillis = civilDuskMillis
        )
        DailyEntry(dayStartMillis = dayStartMillis, daylight = daylight, summary = summary)
    }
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
    dailyEntries: List<DailyEntry>,
    capturedAtMillis: Long,
    zoneId: ZoneId
): WeatherDaylight? {
    // The day containing the reading wins even when its high/low are missing, so another day's
    // sunrise and sunset never decide whether this reading was taken in daylight.
    val entryIndex = dailyEntries.takeIf { it.isNotEmpty() }?.let { entries ->
        WeatherForecastDay.indexContaining(capturedAtMillis, entries.map { it.dayStartMillis }, zoneId)
    }
    return when {
        entryIndex != null -> {
            val entry = dailyEntries[entryIndex]
            entry.daylight.takeIf { entry.summary != null || it.hasDaylightTimes }
        }
        days.isNotEmpty() -> {
            val index = WeatherForecastDay.indexContaining(capturedAtMillis, days.map { it.epochMillis }, zoneId) ?: 0
            days[index].daylight
        }
        else -> null
    }
}

private fun findNearestHourIndex(times: List<Long?>?, targetSeconds: Long): Int? {
    if (times.isNullOrEmpty()) return null
    var bestIndex: Int? = null
    var bestDelta = Long.MAX_VALUE
    for (i in times.indices) {
        val t = times[i]?.takeIf { it > 0L } ?: continue
        val delta = abs(t - targetSeconds)
        if (delta < bestDelta) {
            bestDelta = delta
            bestIndex = i
        }
    }
    return bestIndex?.takeIf { bestDelta <= SECONDS_PER_HOUR_LONG }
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
    val timeSeconds: Long? = null,
    @SerialName("interval")
    val intervalSeconds: Int? = null,
    @SerialName("temperature_2m")
    val temperatureCelsius: Double? = null,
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
    val timeSeconds: List<Long?> = emptyList(),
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
    val timeSeconds: List<Long?> = emptyList(),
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
