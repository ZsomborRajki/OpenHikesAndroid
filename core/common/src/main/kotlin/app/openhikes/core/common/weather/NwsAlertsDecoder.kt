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
 * exercises, drafts and cancellations are not warnings a hiker should read, and an issue that a later
 * update or cancellation in the same answer references has been replaced by it.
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
    private const val MAX_TEXT_CODE_POINTS = 120

    /** NWS writes its alerts in U.S. English whatever language the app is in. */
    private const val LANGUAGE_TAG = "en-US"
    private const val ZERO_WIDTH_JOINER = 0x200D
    private val WHITESPACE_RUN = Regex("\\s+")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Throws when the answer is not a feature collection, or when a feature that is not plainly a
     * test, exercise or cancellation lacks an identity or a title: a reply broken in part must read
     * as a missed check, never as [WeatherAlerts.Clear] because the broken warning was dropped.
     */
    fun decode(rawJson: String, coordinate: GeoCoordinate): WeatherAlerts {
        val payload = json.decodeFromString(NwsAlertCollection.serializer(), rawJson)
        val actual = payload.features.map { it.properties }.filter { it.isActual() }
        // An update or cancellation names the issues it replaces; those no longer stand on their own.
        val superseded = actual.flatMapTo(HashSet()) { properties -> properties.referencedIds() }
        val detailsUrl = detailsUrlFor(coordinate)
        val summaries = actual
            .filterNot { it.messageType?.lowercase(Locale.ROOT) == MESSAGE_CANCEL }
            .map { it.toSummary(detailsUrl) }
            .filterNot { it.id in superseded }
            .distinctBy { it.id }
        return if (summaries.isEmpty()) WeatherAlerts.Clear else WeatherAlerts.Active(summaries)
    }

    fun detailsUrlFor(coordinate: GeoCoordinate): String =
        "$POINT_PAGE?lat=${formatCoordinate(coordinate.latitude)}&lon=${formatCoordinate(coordinate.longitude)}"

    /** NWS accepts at most four decimals in a point query, about 11 m. */
    fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.4f", value)

    /** A message whose status is missing is not known to be a test, so it counts as real. */
    private fun NwsAlertProperties.isActual(): Boolean =
        status == null || status.lowercase(Locale.ROOT) == STATUS_ACTUAL

    private fun NwsAlertProperties.referencedIds(): List<String> =
        references.mapNotNull { reference -> reference.identifier?.takeIf { it.isNotBlank() } }

    private fun NwsAlertProperties.toSummary(detailsUrl: String): WeatherAlertSummary {
        val alertId = requireNotNull(id?.takeIf { it.isNotBlank() }) { "NWS alert without an id" }
        val title = requireNotNull(cleanText(event) ?: cleanText(headline)) { "NWS alert $alertId without a title" }
        return WeatherAlertSummary(
            id = alertId,
            summary = title,
            severity = parseSeverity(severity),
            detailsUrl = detailsUrl,
            source = cleanText(senderName) ?: DEFAULT_ISSUER,
            endsAtEpochMillis = parseInstant(ends) ?: parseInstant(expires),
            replacesIds = referencedIds(),
            languageTag = LANGUAGE_TAG
        )
    }

    /**
     * Server text made safe to draw and announce: control and bidirectional formatting characters
     * become spaces, runs of whitespace (NWS wraps its upper-case texts with line breaks) collapse to
     * one, and the result is capped at [MAX_TEXT_CODE_POINTS] whole code points.
     */
    internal fun cleanText(raw: String?): String? {
        if (raw == null) return null
        val visible = buildString {
            raw.codePoints().forEach { codePoint ->
                val hidden = Character.isISOControl(codePoint) ||
                    (Character.getType(codePoint) == Character.FORMAT.toInt() && codePoint != ZERO_WIDTH_JOINER)
                appendCodePoint(if (hidden || Character.isWhitespace(codePoint)) ' '.code else codePoint)
            }
        }
        val collapsed = visible.trim().replace(WHITESPACE_RUN, " ")
        if (collapsed.isEmpty()) return null
        val codePoints = collapsed.codePointCount(0, collapsed.length)
        if (codePoints <= MAX_TEXT_CODE_POINTS) return collapsed
        val cut = collapsed.offsetByCodePoints(0, MAX_TEXT_CODE_POINTS - 1)
        return collapsed.substring(0, cut).trimEnd() + "…"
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
 * Outlines around the places the U.S. National Weather Service forecasts: the lower 48 states,
 * Alaska (both sides of the antimeridian), Hawaii, Puerto Rico and the U.S. Virgin Islands, Guam and
 * the Northern Mariana Islands, and American Samoa.
 *
 * A coordinate outside every outline is never sent to NWS, so a hike in Europe, Canada or Mexico
 * does not tell a U.S. agency where it is. Over the sea the outlines are generous, so a lakeshore or
 * coastal point (and NWS's coastal and Great Lakes marine zones) is covered. Along the land borders
 * with Canada, Mexico, Russia's Chukotka and the British Virgin Islands they stay within about
 * 10 km of the border, on the far side, so GPS noise or a border river never drops a U.S. place: only
 * a few places right at the border (Windsor, Tijuana, Stewart) are sent, and NWS answers those as out
 * of bounds, which reads as [WeatherAlerts.Unavailable] too.
 */
@Suppress("MagicNumber")
object NwsAlertCoverage {
    /** A ring of `longitude, latitude` pairs, all on one side of the antimeridian. */
    private class Ring(vararg lonLat: Double) {
        private val longitudes = DoubleArray(lonLat.size / 2) { lonLat[it * 2] }
        private val latitudes = DoubleArray(lonLat.size / 2) { lonLat[it * 2 + 1] }

        fun contains(longitude: Double, latitude: Double): Boolean {
            var inside = false
            var previous = longitudes.lastIndex
            for (index in longitudes.indices) {
                val lonA = longitudes[index]
                val latA = latitudes[index]
                val lonB = longitudes[previous]
                val latB = latitudes[previous]
                if ((latA > latitude) != (latB > latitude) &&
                    longitude < (lonB - lonA) * (latitude - latA) / (latB - latA) + lonA
                ) {
                    inside = !inside
                }
                previous = index
            }
            return inside
        }
    }

    private val lower48 = Ring(
        // Pacific, then the Strait of Juan de Fuca, Haro Strait and Boundary Pass to the 49th parallel.
        -125.5, 32.4, -125.5, 48.5, -124.8, 48.55, -123.6, 48.31, -123.27, 48.42, -123.22, 48.66,
        -123.0, 48.76, -123.33, 49.05,
        // The 49th parallel to the Northwest Angle, Rainy River and the Boundary Waters.
        -95.2, 49.05, -95.2, 49.43, -94.75, 49.43, -94.7, 48.8, -93.8, 48.68, -93.0, 48.68, -92.5, 48.5,
        -91.8, 48.3, -91.0, 48.35, -90.0, 48.15, -89.55, 48.1,
        // Lake Superior north of Isle Royale, St. Marys River, Lake Huron, St. Clair and Detroit rivers.
        -88.4, 48.32, -84.85, 46.95, -84.55, 46.58, -84.2, 46.57, -83.98, 46.52, -84.05, 46.25, -83.9, 46.1,
        -83.4, 46.08, -83.42, 45.9, -82.5, 45.35, -82.0, 44.5, -82.1, 43.6, -82.38, 43.0, -82.45, 42.62,
        -82.9, 42.38, -83.1, 42.08,
        // Lake Erie, the Niagara River, Lake Ontario and the St. Lawrence River.
        -82.8, 41.72, -82.45, 41.72, -81.0, 42.28, -80.0, 42.45, -79.0, 42.82, -79.0, 42.9,
        -79.12, 43.05, -79.12, 43.28, -79.25, 43.48, -78.7, 43.68, -77.0, 43.7, -76.45, 44.08, -76.3, 44.15,
        -75.9, 44.4,
        -75.4, 44.78, -74.7, 45.06,
        // The 45th parallel, the Quebec and New Brunswick borders of New Hampshire and Maine.
        -71.55, 45.06, -71.55, 45.33, -71.05, 45.38, -70.85, 45.45, -70.75, 45.7, -70.4, 46.0, -70.3, 46.45,
        -70.1, 46.8, -69.3, 47.55, -69.05, 47.5, -68.9, 47.3, -68.33, 47.44, -67.94, 47.24, -67.75, 47.1, -67.75, 45.95,
        -67.4, 45.62, -67.22, 45.2, -66.95, 44.86, -66.95, 44.5,
        // The Atlantic, the Straits of Florida west of the Bahamas, and the Gulf of Mexico.
        -67.5, 42.5, -69.0, 40.0, -74.5, 34.0, -79.0, 29.0, -79.55, 27.4, -79.55, 25.0, -80.5, 24.0,
        -83.5, 24.0, -96.9, 25.85,
        // The Rio Grande, then the land border to the Colorado River and the Pacific.
        -97.1, 25.85, -97.55, 25.78, -98.3, 25.98, -99.15, 26.4, -99.6, 27.35, -99.65, 27.65,
        -100.1, 28.0, -100.6, 28.6, -100.95, 29.2, -101.45, 29.68, -102.4, 29.7, -102.75, 29.45,
        -103.0, 29.05, -103.15, 28.9, -103.6, 29.05, -104.0, 29.2, -104.45, 29.45, -104.8, 30.0,
        -105.1, 30.55, -106.0, 31.3, -106.4, 31.6, -106.6, 31.7, -108.3, 31.7, -108.3, 31.25,
        -111.1, 31.25, -114.9, 32.42, -114.8, 32.75, -117.15, 32.5, -117.6, 32.4
    )

    private val alaska = Ring(
        // The Bering Strait between the Diomedes, then south of Chukotka to the antimeridian.
        -169.0, 72.0, -169.0, 65.55, -172.6, 63.7, -180.0, 60.5, -180.0, 51.0, -160.0, 51.0,
        // The Gulf of Alaska, Dixon Entrance, Portland Canal and the Coast Mountains.
        -136.0, 54.0, -133.2, 54.6, -130.7, 54.65, -130.0, 55.3, -129.95, 56.05, -132.0, 57.0,
        -133.4, 58.45, -135.0, 59.85, -136.5, 59.65, -137.4, 59.25, -139.0, 60.4, -140.9, 60.35,
        // The 141st meridian to the Beaufort Sea.
        -140.9, 72.0
    )

    private val nearAleutians = Ring(172.0, 51.0, 180.0, 51.0, 180.0, 55.0, 172.0, 55.0)
    private val hawaii = Ring(-161.0, 18.5, -154.5, 18.5, -154.5, 22.5, -161.0, 22.5)

    /** Puerto Rico, Mona Island and the U.S. Virgin Islands, leaving Tortola and Jost Van Dyke out. */
    private val puertoRico = Ring(
        -68.0, 17.5, -64.5, 17.5, -64.5, 18.3, -64.66, 18.38, -64.9, 18.4, -65.1, 18.7, -68.0, 18.7
    )
    private val marianas = Ring(144.0, 13.0, 146.5, 13.0, 146.5, 21.0, 144.0, 21.0)
    private val americanSamoa = Ring(-171.2, -14.7, -168.0, -14.7, -168.0, -10.9, -171.2, -10.9)

    private val rings = listOf(lower48, alaska, nearAleutians, hawaii, puertoRico, marianas, americanSamoa)

    fun mayCover(coordinate: GeoCoordinate): Boolean {
        val longitude = if (coordinate.longitude == 180.0) -180.0 else coordinate.longitude
        return rings.any { it.contains(longitude, coordinate.latitude) } ||
            nearAleutians.contains(coordinate.longitude, coordinate.latitude)
    }
}

@Serializable
private data class NwsAlertCollection(val features: List<NwsAlertFeature>)

@Serializable
private data class NwsAlertFeature(val properties: NwsAlertProperties)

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
