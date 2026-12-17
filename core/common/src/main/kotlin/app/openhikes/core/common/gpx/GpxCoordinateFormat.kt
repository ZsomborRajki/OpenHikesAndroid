package app.openhikes.core.common.gpx

import java.util.Locale

/**
 * How [GpxExporter] spells every `lon` it writes: track points, places and photo
 * waypoints alike, including the GPX inside a hike ZIP. Latitudes use the same pattern.
 *
 * Seven fixed-point places (about 1 cm) in [Locale.US], so a comma-decimal locale or scientific
 * notation never reaches an `xsd:decimal` attribute. `%.7f` is the only rounding step, the same
 * one every latitude gets, so a point whose latitude and longitude are the same number is written
 * with the same digits twice. Nothing here rounds the `Double` first: scaling by 10^7 can itself
 * land on a half and move the last place of an ordinary longitude (`120.00000064999999` must stay
 * `120.0000006`).
 *
 * GPX 1.1's `longitudeType` runs from −180 inclusive to +180 **exclusive**, so a validating reader
 * refuses a file that writes `lon="180.0000000"`. Two positions reach it: a fix exactly on +180
 * (which the importer accepts from other apps), and one just short of it that seven places round
 * up. Both are written as `-180.0000000`, the same meridian, so a round trip keeps every point and
 * its distance. A longitude outside the range is first moved a whole turn, a subtraction that is
 * exact within a turn of it. The saved hike keeps its own coordinates; only the file changes.
 */
internal object GpxCoordinateFormat {
    private const val HALF_TURN = 180.0
    private const val FULL_TURN = 360.0
    private const val PATTERN = "%.7f"

    private val EAST_ANTIMERIDIAN = format(HALF_TURN)
    private val WEST_ANTIMERIDIAN = format(-HALF_TURN)

    fun longitude(degrees: Double): String {
        val inRange = when {
            degrees >= HALF_TURN -> degrees - FULL_TURN
            degrees < -HALF_TURN -> degrees + FULL_TURN
            else -> degrees
        }
        val written = format(inRange)
        return if (written == EAST_ANTIMERIDIAN) WEST_ANTIMERIDIAN else written
    }

    private fun format(degrees: Double): String = String.format(Locale.US, PATTERN, degrees)
}
