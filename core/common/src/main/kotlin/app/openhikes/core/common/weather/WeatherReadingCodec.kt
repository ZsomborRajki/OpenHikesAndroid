package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertOrigin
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
        iconKey = snapshot.icon?.storageKey,
        temperatureCelsius = snapshot.temperatureCelsius,
        conditionKey = snapshot.conditionCode?.storageKey,
        isDaylight = snapshot.isDaylight,
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        receivedAtEpochMillis = snapshot.receivedAtEpochMillis,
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
        alerts = snapshot.alerts?.toPayload(),
        alertOrigin = effectiveAlertOrigin?.let { origin ->
            AlertOriginPayload(
                latitude = origin.coordinate.latitude,
                longitude = origin.coordinate.longitude,
                checkedAtEpochMillis = origin.checkedAtEpochMillis,
                clockAheadMillis = origin.clockAheadMillis
            )
        }
    )
}

private fun WeatherConditions.toPayload(): ConditionsPayload = ConditionsPayload(
    apparentCelsius = apparentTemperatureCelsius,
    dewPointCelsius = dewPointCelsius,
    humidityFraction = humidityFraction,
    cloudCoverFraction = cloudCoverFraction,
    pressureHpa = pressureHpa,
    uvIndexValue = uvIndex?.value,
    uvCategoryKey = uvIndex?.category?.storageKey,
    visibilityMeters = visibilityMeters,
    precipitationMmPerHour = precipitationMmPerHour,
    windSpeedMps = wind?.speedMetersPerSecond,
    windDirectionDegrees = wind?.directionDegrees,
    windGustMps = wind?.gustMetersPerSecond
)

private fun WeatherHourSummary.toPayload(): HourPayload = HourPayload(
    epochMillis = epochMillis,
    iconKey = icon?.storageKey,
    temperatureCelsius = temperatureCelsius,
    precipitationChance = precipitationChance
)

private fun WeatherDaySummary.toPayload(): DayPayload = DayPayload(
    epochMillis = epochMillis,
    iconKey = icon?.storageKey,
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
                source = it.source,
                endsAtEpochMillis = it.endsAtEpochMillis,
                replacesIds = it.replacesIds,
                languageTag = it.languageTag
            )
        }
    )
}

private fun decodeStoredReading(payload: StoredReadingPayload): StoredWeatherReading? {
    val coordinate = runCatching { GeoCoordinate(payload.latitude, payload.longitude) }.getOrNull()
    val icon = decodeOptional(payload.iconKey, WeatherIcon::fromStorageKey)
    val condition = decodeOptional(payload.conditionKey, WeatherConditionCode::fromStorageKey)
    val decodedConditions = payload.conditions.toDomainOrNull()
    val decodedHours = payload.hourly.mapNotNull { it.toDomainOrNull() }.takeIf { it.size == payload.hourly.size }
    val decodedDays = payload.days.mapNotNull { it.toDomainOrNull() }.takeIf { it.size == payload.days.size }
    val decodedSubject = coordinate?.let { payload.decodeSubject(it) }
    val decodedAlerts = decodeOptional(payload.alerts) { it.toDomainOrNull() }
    val decodedAlertOrigin = decodeOptional(payload.alertOrigin) { it.toDomainOrNull() }
    if (payload.alerts != null && payload.alertOrigin == null) return null
    val hasCoreFields = payload.temperatureCelsius.isFinite() && payload.capturedAtEpochMillis > 0L
    val allValid = hasCoreFields &&
        icon != null &&
        condition != null &&
        decodedConditions != null &&
        decodedHours != null &&
        decodedDays != null &&
        decodedSubject != null &&
        decodedAlerts != null &&
        decodedAlertOrigin != null
    return if (allValid) {
        StoredWeatherReading(
            snapshot = WeatherSnapshot(
                icon = icon.value,
                temperatureCelsius = payload.temperatureCelsius,
                conditionCode = condition.value,
                isDaylight = payload.isDaylight,
                capturedAtEpochMillis = payload.capturedAtEpochMillis,
                conditions = decodedConditions,
                hourly = decodedHours,
                days = decodedDays,
                daylight = payload.daylight?.let {
                    WeatherDaylight(
                        sunriseEpochMillis = it.sunriseEpochMillis,
                        sunsetEpochMillis = it.sunsetEpochMillis,
                        civilDuskEpochMillis = it.civilDuskEpochMillis,
                        highTemperatureCelsius = it.highCelsius,
                        lowTemperatureCelsius = it.lowCelsius
                    )
                },
                alerts = decodedAlerts.value,
                forecastTimeZoneId = payload.forecastTimeZoneId,
                alertOrigin = decodedAlertOrigin.value.takeIf { decodedAlerts.value != null },
                receivedAtEpochMillis = payload.receivedAtEpochMillis?.takeIf { it > 0L }
            ),
            subject = decodedSubject
        )
    } else {
        null
    }
}

private data class DecodedOptional<T>(val value: T?)

private fun <K, T> decodeOptional(key: K?, mapper: (K) -> T?): DecodedOptional<T>? =
    if (key == null) DecodedOptional(null) else mapper(key)?.let(::DecodedOptional)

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

private fun ConditionsPayload.hasValidNumbers(): Boolean {
    val unbounded = listOf(apparentCelsius, dewPointCelsius, windDirectionDegrees)
    val fractions = listOf(humidityFraction, cloudCoverFraction)
    val nonNegative = listOf(visibilityMeters, precipitationMmPerHour, windSpeedMps, windGustMps)
    val checks = listOf(
        unbounded.all { it == null || it.isFinite() },
        fractions.all { it == null || (it.isFinite() && it in 0.0..1.0) },
        nonNegative.all { it == null || (it.isFinite() && it >= 0.0) },
        pressureHpa == null || (pressureHpa.isFinite() && pressureHpa > 0.0)
    )
    return checks.all { it }
}

private fun ConditionsPayload.toDomainOrNull(): WeatherConditions? {
    val uv = when {
        uvIndexValue == null && uvCategoryKey == null -> DecodedOptional(null)
        uvIndexValue != null && uvCategoryKey != null && uvIndexValue >= 0 ->
            WeatherUvCategory.fromStorageKey(uvCategoryKey)?.let { category ->
                DecodedOptional(WeatherUvIndex(value = uvIndexValue, category = category))
            }
        else -> null
    }
    val wind = WeatherWind(
        speedMetersPerSecond = windSpeedMps,
        directionDegrees = windDirectionDegrees,
        gustMetersPerSecond = windGustMps
    ).takeIf { it.hasAnyMeasurement }

    return if (hasValidNumbers() && uv != null) {
        WeatherConditions(
            apparentTemperatureCelsius = apparentCelsius,
            dewPointCelsius = dewPointCelsius,
            humidityFraction = humidityFraction,
            cloudCoverFraction = cloudCoverFraction,
            pressureHpa = pressureHpa,
            uvIndex = uv.value,
            visibilityMeters = visibilityMeters,
            precipitationMmPerHour = precipitationMmPerHour,
            wind = wind
        )
    } else {
        null
    }
}

private fun HourPayload.toDomainOrNull(): WeatherHourSummary? {
    val validPrecip = precipitationChance == null || (precipitationChance.isFinite() && precipitationChance in 0.0..1.0)
    val icon = decodeOptional(iconKey, WeatherIcon::fromStorageKey)
    val valid = epochMillis > 0L && temperatureCelsius.isFinite() && validPrecip && icon != null
    return if (valid) {
        WeatherHourSummary(
            epochMillis = epochMillis,
            icon = icon.value,
            temperatureCelsius = temperatureCelsius,
            precipitationChance = precipitationChance
        )
    } else {
        null
    }
}

private fun DayPayload.toDomainOrNull(): WeatherDaySummary? {
    val validTemps = highCelsius.isFinite() && lowCelsius.isFinite() && highCelsius >= lowCelsius
    val validPrecip = precipitationChance == null || (precipitationChance.isFinite() && precipitationChance in 0.0..1.0)
    val icon = decodeOptional(iconKey, WeatherIcon::fromStorageKey)
    val valid = epochMillis > 0L && validTemps && validPrecip && icon != null
    return if (valid) {
        WeatherDaySummary(
            epochMillis = epochMillis,
            icon = icon.value,
            highTemperatureCelsius = highCelsius,
            lowTemperatureCelsius = lowCelsius,
            precipitationChance = precipitationChance,
            sunriseEpochMillis = sun.sunriseEpochMillis,
            sunsetEpochMillis = sun.sunsetEpochMillis,
            civilDuskEpochMillis = sun.civilDuskEpochMillis
        )
    } else {
        null
    }
}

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
                    source = item.source,
                    endsAtEpochMillis = item.endsAtEpochMillis,
                    replacesIds = item.replacesIds,
                    languageTag = item.languageTag
                )
            }
        }
        mapped.takeIf { it.size == summaries.size }?.let { WeatherAlerts.Active(it) }
    }
}

private fun AlertOriginPayload.toDomainOrNull(): WeatherAlertOrigin? = takeIf { checkedAtEpochMillis > 0L }
    ?.let { runCatching { GeoCoordinate(latitude, longitude) }.getOrNull() }
    ?.let { WeatherAlertOrigin(it, checkedAtEpochMillis, clockAheadMillis.coerceAtLeast(0L)) }

@Serializable
private data class StoredReadingPayload(
    val iconKey: String? = null,
    val temperatureCelsius: Double,
    val conditionKey: String? = null,
    val isDaylight: Boolean? = null,
    val capturedAtEpochMillis: Long,
    val receivedAtEpochMillis: Long? = null,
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
    val alerts: AlertsPayload? = null,
    val alertOrigin: AlertOriginPayload? = null
)

@Serializable
private data class AlertOriginPayload(
    val latitude: Double,
    val longitude: Double,
    val checkedAtEpochMillis: Long,
    val clockAheadMillis: Long = 0L
)

@Serializable
private data class ConditionsPayload(
    val apparentCelsius: Double? = null,
    val dewPointCelsius: Double? = null,
    val humidityFraction: Double? = null,
    val cloudCoverFraction: Double? = null,
    val pressureHpa: Double? = null,
    val uvIndexValue: Int? = null,
    val uvCategoryKey: String? = null,
    val visibilityMeters: Double? = null,
    val precipitationMmPerHour: Double? = null,
    val windSpeedMps: Double? = null,
    val windDirectionDegrees: Double? = null,
    val windGustMps: Double? = null
)

@Serializable
private data class HourPayload(
    val epochMillis: Long,
    val iconKey: String? = null,
    val temperatureCelsius: Double,
    val precipitationChance: Double? = null
)

@Serializable
private data class DayPayload(
    val epochMillis: Long,
    val iconKey: String? = null,
    val highCelsius: Double,
    val lowCelsius: Double,
    val precipitationChance: Double? = null,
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
    val source: String,
    val endsAtEpochMillis: Long? = null,
    val replacesIds: List<String> = emptyList(),
    val languageTag: String? = null
)
