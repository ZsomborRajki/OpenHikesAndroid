package app.openhikes.core.common.community

import app.openhikes.core.common.links.SharePolyline
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.PlausibleElevation
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteMotion
import app.openhikes.core.model.RouteProvenance
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Readers for the files a published hike carries, as the iOS app writes them when a hiker shares
 * a hike: the route (`route.json`), the photos' pins (`photoPins.json`), and the short outline
 * the list draws before a hike is opened.
 *
 * Each reads something a stranger wrote, so each answers "nothing usable" rather than throwing,
 * and holds what it keeps to the rules the iOS app holds it to: at most [MAXIMUM_ROUTE_BYTES] read
 * and [GpxImportLimits.STANDARD_MAX_POINT_COUNT] points, every point on the map, heights and
 * clocks only when they are plausible, and at least two points. A point dropped on the way keeps
 * its pause: the next point kept starts a new stretch, so two stretches are never joined.
 *
 * The iOS app writes a time as seconds since 2001-01-01 (Foundation's reference date).
 */
object PublishedHikeDocuments {
    /** The largest route file read, the iOS app's own bound. */
    const val MAXIMUM_ROUTE_BYTES = 64L * 1024L * 1024L

    /** The most points an outline carries, the iOS app's own bound. */
    const val MAXIMUM_OUTLINE_POINTS = 128

    private const val OUTLINE_FACTOR = 1e5
    private const val REFERENCE_DATE_UNIX_SECONDS = 978_307_200.0
    private const val MILLIS_PER_SECOND = 1_000.0
    private const val EARLIEST_UNIX_MILLIS = 631_152_000_000L
    private const val FUTURE_TOLERANCE_MILLIS = 24L * 60L * 60L * 1_000L
    private const val MINIMUM_POINTS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    /** The route in a published hike's route file, or empty when there is none worth drawing. */
    fun route(
        bytes: ByteArray,
        nowEpochMillis: Long,
        maximumPoints: Int = GpxImportLimits.STANDARD_MAX_POINT_COUNT
    ): List<RouteCoordinate> {
        val document = bytes.takeIf { it.size <= MAXIMUM_ROUTE_BYTES }
            ?.let { decode<RouteDocument>(it) }
            ?.takeIf { it.route.size <= maximumPoints }
            ?: return emptyList()
        val kept = ArrayList<RouteCoordinate>(document.route.size)
        var pendingPause = false
        for (point in document.route) {
            pendingPause = pendingPause || point.boundary == PAUSED
            val usable = usable(point, nowEpochMillis) ?: continue
            kept += if (pendingPause) usable.copy(boundary = RouteBoundary.PAUSED) else usable
            pendingPause = false
        }
        // A first point has nothing before it to pause from.
        if (kept.isNotEmpty() && kept[0].isPauseBoundary) kept[0] = kept[0].copy(boundary = null)
        val despiked = PlausibleElevation.despiked(kept)
        return if (despiked.size >= MINIMUM_POINTS) despiked else emptyList()
    }

    /**
     * The photos' pins, in the order of the photos they describe, or empty when the file is not a
     * list of pins. A pin's spot is kept only when it is on the map.
     */
    fun photoPins(bytes: ByteArray): List<PublishedPhotoPin> {
        val pins = decode<List<PinDocument>>(bytes) ?: return emptyList()
        return pins.map { pin ->
            val spot = if (pin.latitude != null &&
                pin.longitude != null &&
                Mercator.isRepresentable(pin.latitude, pin.longitude)
            ) {
                GeoCoordinate(pin.latitude, pin.longitude)
            } else {
                null
            }
            PublishedPhotoPin(capturedAtEpochMillis = epochMillis(pin.capturedAt), coordinate = spot)
        }
    }

    /**
     * The list's short line for a published hike: Google's encoded polyline at five decimals, at
     * most [MAXIMUM_OUTLINE_POINTS] points, every one on the map. Anything else is no outline.
     */
    fun outline(text: String?): List<RouteCoordinate> = text?.takeIf { it.isNotEmpty() }
        ?.let { SharePolyline.decodeCoordinates(it, MAXIMUM_OUTLINE_POINTS, OUTLINE_FACTOR) }
        ?.takeIf { points ->
            points.size >= MINIMUM_POINTS && points.all { Mercator.isRepresentable(it.latitude, it.longitude) }
        }
        ?.map { RouteCoordinate(latitude = it.latitude, longitude = it.longitude) }
        .orEmpty()

    private inline fun <reified T> decode(bytes: ByteArray): T? = try {
        json.decodeFromString<T>(bytes.toString(Charsets.UTF_8))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun usable(point: PointDocument, nowEpochMillis: Long): RouteCoordinate? {
        if (!Mercator.isRepresentable(point.latitude, point.longitude)) return null
        val time = point.timestamp?.let(::epochMillis)
            ?.takeIf { it in EARLIEST_UNIX_MILLIS..(nowEpochMillis + FUTURE_TOLERANCE_MILLIS) }
        return RouteCoordinate(
            latitude = point.latitude,
            longitude = point.longitude,
            elevationMeters = PlausibleElevation.validated(point.elevation),
            timestampEpochMillis = time,
            motion = if (point.motion == NON_PEDESTRIAN) RouteMotion.NON_PEDESTRIAN else null,
            provenance = if (point.provenance == INFERRED) RouteProvenance.INFERRED else null
        )
    }

    private fun epochMillis(referenceSeconds: Double): Long? = if (referenceSeconds.isFinite()) {
        ((referenceSeconds + REFERENCE_DATE_UNIX_SECONDS) * MILLIS_PER_SECOND).toLong()
    } else {
        null
    }

    private const val PAUSED = "paused"
    private const val NON_PEDESTRIAN = "nonPedestrian"
    private const val INFERRED = "inferred"

    @Serializable
    private data class RouteDocument(val route: List<PointDocument>)

    @Serializable
    private data class PointDocument(
        val latitude: Double,
        val longitude: Double,
        val elevation: Double? = null,
        val timestamp: Double? = null,
        val motion: String? = null,
        val provenance: String? = null,
        val boundary: String? = null
    )

    @Serializable
    private data class PinDocument(val capturedAt: Double, val latitude: Double? = null, val longitude: Double? = null)
}

/** Where and when one of a published hike's photos was taken, as its pin says. */
data class PublishedPhotoPin(val capturedAtEpochMillis: Long?, val coordinate: GeoCoordinate?)
