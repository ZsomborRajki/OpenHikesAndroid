package app.openhikes.core.ui.format

import androidx.compose.runtime.Composable
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WordsLocale
import java.util.Locale
import kotlin.math.abs

/**
 * Writes a coordinate the way hikers read it off a map or a GPS: `47.72100° N, 12.82500° E`, with
 * five decimals (about a meter) in the digits of the app's language, and the hemispheres in its
 * letters (`47,72100° С, 12,82500° В` in Russian), as the iOS app spells it.
 */
object CoordinateFormatter {
    private const val COORDINATE_DECIMALS = 5
    private const val NORTH = 0
    private const val EAST = 4
    private const val SOUTH = 8
    private const val WEST = 12

    fun toDisplayText(coordinate: GeoCoordinate, words: CompassWords, locale: Locale = Locale.getDefault()): String {
        val figures = WordsLocale.of(locale)
        val northSouth = words.compassPoint(if (coordinate.latitude >= 0.0) NORTH else SOUTH)
        val eastWest = words.compassPoint(if (coordinate.longitude >= 0.0) EAST else WEST)
        val lat = String.format(figures, "%.${COORDINATE_DECIMALS}f", abs(coordinate.latitude))
        val lon = String.format(figures, "%.${COORDINATE_DECIMALS}f", abs(coordinate.longitude))
        return "$lat° $northSouth, $lon° $eastWest"
    }
}

/** [coordinate] as [CoordinateFormatter] writes it, in the composition's language. */
@Composable
fun coordinateText(coordinate: GeoCoordinate): String =
    CoordinateFormatter.toDisplayText(coordinate, rememberFormatterWords())
