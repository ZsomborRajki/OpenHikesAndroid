package app.openhikes.core.common.links

import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import kotlin.math.abs

internal const val MAXIMUM_LATITUDE_DEGREES = 90.0
internal const val MAXIMUM_LONGITUDE_DEGREES = 180.0

internal fun isOnTheGlobe(latitude: Double, longitude: Double): Boolean = latitude.isFinite() &&
    longitude.isFinite() &&
    abs(latitude) <= MAXIMUM_LATITUDE_DEGREES &&
    abs(longitude) <= MAXIMUM_LONGITUDE_DEGREES

/**
 * The `line` of a shared hike's document: its four fields read together, because each stream must
 * hold one value for every point (the web reader's `share-line.ts`). A break is the index of the
 * point that starts a new stretch after a pause; that point becomes a [RouteBoundary.PAUSED]
 * point, so nothing reads the gap before it as walked.
 */
internal object ShareLine {
    class Read(val route: List<RouteCoordinate>, val seconds: List<Long>?)

    private const val PATH = "document.line"
    private const val DECIMETERS_PER_METER = 10.0

    /** Lower than the Dead Sea's shore, higher than Everest: a height outside is no height. */
    private const val LOWEST_DECIMETERS = -10_000L
    private const val HIGHEST_DECIMETERS = 100_000L

    fun read(fields: ShareFields): Read {
        val points = fields.rawStringAt("points")
        val elevations = fields.optionalRawStringAt("elevations")
        val seconds = fields.optionalRawStringAt("seconds")
        val coordinates = SharePolyline.decodeCoordinates(points, SharedHikeDocument.MAXIMUM_POINTS)
            ?: refuse("$PATH.points", "is not a polyline, or has more than ${SharedHikeDocument.MAXIMUM_POINTS} points")
        if (coordinates.size < 2) refuse("$PATH.points", "has fewer than two points")
        if (coordinates.any {
                !isOnTheGlobe(it.latitude, it.longitude)
            }
        ) {
            refuse("$PATH.points", "has a point off the globe")
        }
        val count = coordinates.size
        val heights = elevations?.let { stream(it, count, "$PATH.elevations") }
        if (heights != null && heights.any { it < LOWEST_DECIMETERS || it > HIGHEST_DECIMETERS }) {
            refuse("$PATH.elevations", "has a height no place on Earth has")
        }
        val clock = seconds?.let { stream(it, count, "$PATH.seconds") }
        if (clock != null && !isNeverDecreasing(clock)) refuse("$PATH.seconds", "runs backwards or starts before zero")
        val breaks = readBreaks(fields, count).toHashSet()
        val route = coordinates.mapIndexed { index, coordinate ->
            RouteCoordinate(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                elevationMeters = heights?.get(index)?.let { it / DECIMETERS_PER_METER },
                boundary = if (index in breaks) RouteBoundary.PAUSED else null
            )
        }
        return Read(route = route, seconds = clock)
    }

    /** One value for each of [count] points. */
    private fun stream(text: String, count: Int, path: String): List<Long> {
        val values = SharePolyline.decodeIntegers(text, count)
            ?: refuse(path, "is not an integer stream, or is longer than the line")
        if (values.size != count) refuse(path, "is shorter than the line")
        return values
    }

    /** Whether [values] never fall, starting from zero. */
    private fun isNeverDecreasing(values: List<Long>): Boolean = values.firstOrNull()?.let { it >= 0 } != false &&
        values.zipWithNext().all { (before, after) -> after >= before }

    /** Ascending point indexes, each of a point with one before it. */
    private fun readBreaks(fields: ShareFields, count: Int): List<Int> {
        var previous = 0
        return fields.arrayAt("breaks").map { entry ->
            val value = ShareFields.numberOf(entry)
            if (value == null ||
                value != Math.floor(value)
            ) {
                refuse("$PATH.breaks", "has an entry that is not a whole number")
            }
            if (value <= previous || value >= count) refuse("$PATH.breaks", "is not ascending within the line")
            previous = value.toInt()
            previous
        }
    }
}
