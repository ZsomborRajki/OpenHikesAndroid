package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Pure-JVM decoder for the U.S. National Weather Service `GET /alerts/active?point=` GeoJSON answer
 * (api.weather.gov, public domain, no key).
 *
 * The point query answers only for places NWS forecasts, so an empty feature list is a watched area
 * with nothing standing ([WeatherAlerts.Clear]). Only `Actual` alerts and updates are kept: tests,
 * exercises, drafts and cancellations are not warnings a hiker should read.
 *
 * NWS carries no per-alert page for people, only API documents. [detailsUrlFor] links the NWS point
 * forecast page for the place asked about, which lists every hazard standing there with the
 * authority's full text, and is what an alert is drawn with.
 */
object NwsAlertsDecoder {
    const val DEFAULT_ISSUER = "National Weather Service"

    private const val STATUS_ACTUAL = "actual"
    private const val MESSAGE_CANCEL = "cancel"
    private const val POINT_PAGE = "https://forecast.weather.gov/MapClick.php"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun decode(rawJson: String, coordinate: GeoCoordinate): WeatherAlerts {
        val payload = json.decodeFromString(NwsAlertCollection.serializer(), rawJson)
        val detailsUrl = detailsUrlFor(coordinate)
        val summaries = payload.features
            .mapNotNull { it.properties?.toSummary(detailsUrl) }
            .distinctBy { it.id }
        return if (summaries.isEmpty()) WeatherAlerts.Clear else WeatherAlerts.Active(summaries)
    }

    fun detailsUrlFor(coordinate: GeoCoordinate): String =
        "$POINT_PAGE?lat=${formatCoordinate(coordinate.latitude)}&lon=${formatCoordinate(coordinate.longitude)}"

    /** NWS accepts at most four decimals in a point query, about 11 m. */
    fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.4f", value)

    private fun NwsAlertProperties.toSummary(detailsUrl: String): WeatherAlertSummary? {
        val alertId = id?.takeIf { it.isNotBlank() }
        val title = event?.trim()?.takeIf { it.isNotEmpty() }
            ?: headline?.trim()?.takeIf { it.isNotEmpty() }
        val isStandingWarning = status?.lowercase(Locale.ROOT) == STATUS_ACTUAL &&
            messageType?.lowercase(Locale.ROOT) != MESSAGE_CANCEL
        if (alertId == null || title == null || !isStandingWarning) return null
        return WeatherAlertSummary(
            id = alertId,
            summary = title,
            severity = parseSeverity(severity),
            detailsUrl = detailsUrl,
            source = senderName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_ISSUER,
            endsAtEpochMillis = parseInstant(ends) ?: parseInstant(expires),
            replacesIds = references.mapNotNull { reference -> reference.identifier?.takeIf { it.isNotBlank() } }
        )
    }

    private fun parseSeverity(raw: String?): WeatherAlertSeverity = when (raw?.lowercase(Locale.ROOT)) {
        "extreme" -> WeatherAlertSeverity.EXTREME
        "severe" -> WeatherAlertSeverity.SEVERE
        "moderate" -> WeatherAlertSeverity.MODERATE
        "minor" -> WeatherAlertSeverity.MINOR
        else -> WeatherAlertSeverity.UNKNOWN
    }

    private fun parseInstant(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(raw).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

/**
 * Rough boxes around the places the U.S. National Weather Service forecasts: the lower 48 states,
 * Alaska (both sides of the antimeridian), Hawaii, Puerto Rico and the U.S. Virgin Islands, Guam and
 * the Northern Mariana Islands, and American Samoa.
 *
 * A coordinate outside every box is never sent to NWS, so a hike in Europe does not tell a U.S.
 * agency where it is. The boxes are generous; NWS itself answers a point inside one but outside its
 * area (Canada, Mexico) as out of bounds, which reads as [WeatherAlerts.Unavailable] too.
 */
object NwsAlertCoverage {
    private data class Box(val south: Double, val north: Double, val west: Double, val east: Double) {
        fun contains(coordinate: GeoCoordinate): Boolean = coordinate.latitude in south..north &&
            coordinate.longitude in west..east
    }

    @Suppress("MagicNumber")
    private val boxes = listOf(
        Box(south = 24.0, north = 49.5, west = -125.0, east = -66.5),
        Box(south = 51.0, north = 72.0, west = -180.0, east = -129.5),
        Box(south = 51.0, north = 55.0, west = 172.0, east = 180.0),
        Box(south = 18.5, north = 22.5, west = -161.0, east = -154.5),
        Box(south = 17.5, north = 18.7, west = -68.0, east = -64.3),
        Box(south = 13.0, north = 21.0, west = 144.0, east = 146.5),
        Box(south = -14.7, north = -10.9, west = -171.2, east = -168.0)
    )

    fun mayCover(coordinate: GeoCoordinate): Boolean = boxes.any { it.contains(coordinate) }
}

@Serializable
private data class NwsAlertCollection(val features: List<NwsAlertFeature> = emptyList())

@Serializable
private data class NwsAlertFeature(val properties: NwsAlertProperties? = null)

@Serializable
private data class NwsAlertProperties(
    val id: String? = null,
    val event: String? = null,
    val headline: String? = null,
    val severity: String? = null,
    val senderName: String? = null,
    val status: String? = null,
    val messageType: String? = null,
    val ends: String? = null,
    val expires: String? = null,
    val references: List<NwsAlertReference> = emptyList()
)

@Serializable
private data class NwsAlertReference(val identifier: String? = null)
