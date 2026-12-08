package app.openhikes.core.ui.format

import app.openhikes.core.model.GeoCoordinate
import java.util.Locale
import kotlin.math.abs

/**
 * Writes a coordinate the way hikers read it off a map or a GPS: `47.72100° N, 12.82500° E`, with
 * five decimals (about a meter) in the reader's number format.
 */
object CoordinateFormatter {
    private const val COORDINATE_DECIMALS = 5

    fun toDisplayText(coordinate: GeoCoordinate, locale: Locale): String {
        val northSouth = if (coordinate.latitude >= 0.0) "N" else "S"
        val eastWest = if (coordinate.longitude >= 0.0) "E" else "W"
        val lat = String.format(locale, "%.${COORDINATE_DECIMALS}f", abs(coordinate.latitude))
        val lon = String.format(locale, "%.${COORDINATE_DECIMALS}f", abs(coordinate.longitude))
        return "$lat° $northSouth, $lon° $eastWest"
    }
}
