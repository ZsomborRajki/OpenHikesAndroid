package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val SUBJECT_KIND_ME = "me"
private const val SUBJECT_KIND_PLACE = "place"
private const val SUBJECT_KIND_TRAIL = "trail"

/**
 * Strict JSON codec for the single last persisted [StoredWeatherReading].
 *
 * Uses fixed canonical metric/SI units so persisted blobs remain independent of user unit
 * settings. Older or malformed payloads return `null` so the app refetches fresh weather cleanly.
 */
object WeatherReadingCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(reading: StoredWeatherReading): String = json.encodeToString(
        StoredReadingPayload.serializer(),
        reading.toPayload()
    )

    fun decode(raw: String): StoredWeatherReading? = runCatching {
        decodeStoredReading(json.decodeFromString(StoredReadingPayload.serializer(), raw))
    }.getOrNull()
}

private fun StoredWeatherReading.toPayload(): StoredReadingPayload {
    val (kind, hikeId) = when (val subj = subject) {
        is WeatherSubject.Me -> SUBJECT_KIND_ME to null
        is WeatherSubject.Place -> SUBJECT_KIND_PLACE to null
        is WeatherSubject.Trail -> SUBJECT_KIND_TRAIL to subj.hikeId.value
    }
    return StoredReadingPayload(
        iconKey = snapshot.icon.storageKey,
        temperatureCelsius = snapshot.temperatureCelsius,
        conditionKey = snapshot.conditionCode.storageKey,
        isDaylight = snapshot.isDaylight,
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        latitude = subject.coordinate.latitude,
        longitude = subject.coordinate.longitude,
        placeName = subject.placeName,
        subjectKind = kind,
        hikeId = hikeId,
        forecastTimeZoneId = snapshot.forecastTimeZoneId,
        conditions = snapshot.conditions.toPayload(),
        hourly = snapshot.hourly.map { it.toPayload() },
        days = snapshot.days.map { it.toPayload() },
        daylight = snapshot.daylight?.toPayload(),
        alerts = snapshot.alerts?.toPayload()
    )
}

private fun WeatherConditions.toPayload(): ConditionsPayload = ConditionsPayload(
    apparentCelsius = apparentTemperatureCelsius,
    dewPointCelsius = dewPointCelsius,
    humidityFraction = humidityFraction,
    cloudCoverFraction = cloudCoverFraction,
    pressureHpa = pressureHpa,
    uvIndexValue = uvIndex.value,
    uvCategoryKey = uvIndex.category.storageKey,
    visibilityMeters = visibilityMeters,
    precipitationMmPerHour = precipitationMmPerHour,
    windSpeedMps = wind.speedMetersPerSecond,
    windDirectionDegrees = wind.directionDegrees,
    windGustMps = wind.gustMetersPerSecond
)

private fun WeatherHourSummary.toPayload(): HourPayload = HourPayload(
    epochMillis = epochMillis,
    iconKey = icon.storageKey,
    temperatureCelsius = temperatureCelsius,
    precipitationChance = precipitationChance
)

private fun WeatherDaySummary.toPayload(): DayPayload = DayPayload(
    epochMillis = epochMillis,
    iconKey = icon.storageKey,
    highCelsius = highTemperatureCelsius,
    lowCelsius = lowTemperatureCelsius,
    precipitationChance = precipitationChance,
    sun = SunPayload(
        sunriseEpochMillis = sunriseEpochMillis,
        sunsetEpochMillis = sunsetEpochMillis,
        civilDuskEpochMillis = civilDuskEpochMillis
    )
)

private fun WeatherDaylight.toPayload(): DaylightPayload = DaylightPayload(
    sunriseEpochMillis = sunriseEpochMillis,
    sunsetEpochMillis = sunsetEpochMillis,
    civilDuskEpochMillis = civilDuskEpochMillis,
    highCelsius = highTemperatureCelsius,
    lowCelsius = lowTemperatureCelsius
)

private fun WeatherAlerts.toPayload(): AlertsPayload = when (this) {
    WeatherAlerts.Unavailable -> AlertsPayload(isWatched = false, summaries = emptyList())
    WeatherAlerts.Clear -> AlertsPayload(isWatched = true, summaries = emptyList())
    is WeatherAlerts.Active -> AlertsPayload(
        isWatched = true,
        summaries = alerts.map {
            AlertSummaryPayload(
                id = it.id,
                summary = it.summary,
                severityKey = it.severity.storageKey,
                detailsUrl = it.detailsUrl,
                source = it.source
            )
        }
    )
}

private fun decodeStoredReading(payload: StoredReadingPayload): StoredWeatherReading? {
    val coordinate = runCatching { GeoCoordinate(payload.latitude, payload.longitude) }.getOrNull()
    val icon = WeatherIcon.fromStorageKey(payload.iconKey)
    val condition = WeatherConditionCode.fromStorageKey(payload.conditionKey)
    val decodedConditions = payload.conditions.toDomainOrNull()
    val decodedHours = payload.hourly.mapNotNull { it.toDomainOrNull() }.takeIf { it.size == payload.hourly.size }
    val decodedDays = payload.days.mapNotNull { it.toDomainOrNull() }.takeIf { it.size == payload.days.size }
    val decodedSubject = coordinate?.let { payload.decodeSubject(it) }
    val allValid = icon != null &&
        condition != null &&
        decodedConditions != null &&
        decodedHours != null &&
        decodedDays != null &&
        decodedSubject != null
    return if (allValid) {
        StoredWeatherReading(
            snapshot = WeatherSnapshot(
                icon = icon,
                temperatureCelsius = payload.temperatureCelsius,
                conditionCode = condition,
                isDaylight = payload.isDaylight,
                capturedAtEpochMillis = payload.capturedAtEpochMillis,
                conditions = decodedConditions,
                hourly = decodedHours,
                days = decodedDays,
                daylight = payload.daylight?.toDomain(),
                alerts = payload.alerts?.toDomainOrNull(),
                forecastTimeZoneId = payload.forecastTimeZoneId
            ),
            subject = decodedSubject
        )
    } else {
        null
    }
}

private fun StoredReadingPayload.decodeSubject(coordinate: GeoCoordinate): WeatherSubject? = when (subjectKind) {
    SUBJECT_KIND_ME -> WeatherSubject.Me(coordinate)
    SUBJECT_KIND_PLACE -> placeName?.let { WeatherSubject.Place(coordinate, it) }
    SUBJECT_KIND_TRAIL -> {
        val name = placeName
        val id = hikeId
        if (name != null && id != null) WeatherSubject.Trail(coordinate, HikeId(id), name) else null
    }
    else -> null
}

private fun ConditionsPayload.toDomainOrNull(): WeatherConditions? =
    WeatherUvCategory.fromStorageKey(uvCategoryKey)?.let { category ->
        WeatherConditions(
            apparentTemperatureCelsius = apparentCelsius,
            dewPointCelsius = dewPointCelsius,
            humidityFraction = humidityFraction,
            cloudCoverFraction = cloudCoverFraction,
            pressureHpa = pressureHpa,
            uvIndex = WeatherUvIndex(value = uvIndexValue, category = category),
            visibilityMeters = visibilityMeters,
            precipitationMmPerHour = precipitationMmPerHour,
            wind = WeatherWind(
                speedMetersPerSecond = windSpeedMps,
                directionDegrees = windDirectionDegrees,
                gustMetersPerSecond = windGustMps
            )
        )
    }

private fun HourPayload.toDomainOrNull(): WeatherHourSummary? = WeatherIcon.fromStorageKey(iconKey)?.let { icon ->
    WeatherHourSummary(
        epochMillis = epochMillis,
        icon = icon,
        temperatureCelsius = temperatureCelsius,
        precipitationChance = precipitationChance
    )
}

private fun DayPayload.toDomainOrNull(): WeatherDaySummary? = WeatherIcon.fromStorageKey(iconKey)?.let { icon ->
    WeatherDaySummary(
        epochMillis = epochMillis,
        icon = icon,
        highTemperatureCelsius = highCelsius,
        lowTemperatureCelsius = lowCelsius,
        precipitationChance = precipitationChance,
        sunriseEpochMillis = sun.sunriseEpochMillis,
        sunsetEpochMillis = sun.sunsetEpochMillis,
        civilDuskEpochMillis = sun.civilDuskEpochMillis
    )
}

private fun DaylightPayload.toDomain(): WeatherDaylight = WeatherDaylight(
    sunriseEpochMillis = sunriseEpochMillis,
    sunsetEpochMillis = sunsetEpochMillis,
    civilDuskEpochMillis = civilDuskEpochMillis,
    highTemperatureCelsius = highCelsius,
    lowTemperatureCelsius = lowCelsius
)

private fun AlertsPayload.toDomainOrNull(): WeatherAlerts? = when {
    !isWatched -> WeatherAlerts.Unavailable
    summaries.isEmpty() -> WeatherAlerts.Clear
    else -> {
        val mapped = summaries.mapNotNull { item ->
            WeatherAlertSeverity.fromStorageKey(item.severityKey)?.let { severity ->
                WeatherAlertSummary(
                    id = item.id,
                    summary = item.summary,
                    severity = severity,
                    detailsUrl = item.detailsUrl,
                    source = item.source
                )
            }
        }
        mapped.takeIf { it.size == summaries.size }?.let { WeatherAlerts.Active(it) }
    }
}

@Serializable
private data class StoredReadingPayload(
    val iconKey: String,
    val temperatureCelsius: Double,
    val conditionKey: String,
    val isDaylight: Boolean,
    val capturedAtEpochMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val placeName: String? = null,
    val subjectKind: String,
    val hikeId: String? = null,
    val forecastTimeZoneId: String? = null,
    val conditions: ConditionsPayload,
    val hourly: List<HourPayload>,
    val days: List<DayPayload>,
    val daylight: DaylightPayload? = null,
    val alerts: AlertsPayload? = null
)

@Serializable
private data class ConditionsPayload(
    val apparentCelsius: Double,
    val dewPointCelsius: Double,
    val humidityFraction: Double,
    val cloudCoverFraction: Double,
    val pressureHpa: Double,
    val uvIndexValue: Int,
    val uvCategoryKey: String,
    val visibilityMeters: Double,
    val precipitationMmPerHour: Double,
    val windSpeedMps: Double,
    val windDirectionDegrees: Double,
    val windGustMps: Double? = null
)

@Serializable
private data class HourPayload(
    val epochMillis: Long,
    val iconKey: String,
    val temperatureCelsius: Double,
    val precipitationChance: Double
)

@Serializable
private data class DayPayload(
    val epochMillis: Long,
    val iconKey: String,
    val highCelsius: Double,
    val lowCelsius: Double,
    val precipitationChance: Double,
    val sun: SunPayload
)

@Serializable
private data class SunPayload(
    val sunriseEpochMillis: Long? = null,
    val sunsetEpochMillis: Long? = null,
    val civilDuskEpochMillis: Long? = null
)

@Serializable
private data class DaylightPayload(
    val sunriseEpochMillis: Long? = null,
    val sunsetEpochMillis: Long? = null,
    val civilDuskEpochMillis: Long? = null,
    val highCelsius: Double? = null,
    val lowCelsius: Double? = null
)

@Serializable
private data class AlertsPayload(val isWatched: Boolean, val summaries: List<AlertSummaryPayload>)

@Serializable
private data class AlertSummaryPayload(
    val id: String,
    val summary: String,
    val severityKey: String,
    val detailsUrl: String,
    val source: String
)
