package app.openhikes.core.common.gpx

import app.openhikes.core.model.TrailPlaceSymbol

/**
 * Whether a `<wpt>` is one of our photo markers or a marked place, decided by the file's structure
 * before its words (#191). Every version of both apps writes a photo marker as `<sym>Photo</sym>`
 * beside a `<time>` and a `<name>`, and a place with no `<time>` at all, its own `<sym>` if it has one.
 *
 * **The symbol decides first**, because it is the file saying what the waypoint is: *Photo* there is
 * a photo, and one of the eight [TrailPlaceSymbol]s is a place, whatever it is called. A hiker may
 * call a spring *Photo*; read by that name it was taken for a photo, then dropped for the capture
 * time a place never carries, and the spring and its note were lost on the way back in.
 *
 * **The name decides only beside a time**, for a reader that drops a symbol it has no glyph for or
 * swaps ours for its own but keeps the name and time. A photo needs its time to be kept at all, so a
 * timeless waypoint called *Photo* is a place: far likelier one our exporter wrote than a photo
 * another reader stripped of both its symbol and its time. A time that cannot be true still counts
 * as one here: a camera whose clock was never set took a photo all the same.
 *
 * That fallback only ever applies to a file another app has rewritten, where most timed waypoints
 * are the hiker's own places (Garmin, OsmAnd and others stamp every waypoint with a time). It reads
 * the English word only, the one this app writes, as the iOS app reads only its own device's word:
 * a timed place another app's hiker called *Foto* or *Bild* stays a place with its name and note,
 * instead of becoming a photo marker with no picture.
 */
internal object GpxWaypointKind {
    /** The `<sym>` both apps write on a photo marker, and the `<name>` this app writes. */
    private const val PHOTOGRAPH_MARKER = "Photo"

    fun isPhotograph(raw: RawGpxPoint): Boolean =
        isPhotograph(symbol = raw.symbol, name = raw.name, isTimed = raw.isTimed)

    fun isPhotograph(symbol: String?, name: String?, isTimed: Boolean): Boolean {
        val trimmedSymbol = symbol?.trim().orEmpty()
        return when {
            trimmedSymbol.equals(PHOTOGRAPH_MARKER, ignoreCase = true) -> true
            isPlaceSymbol(trimmedSymbol) -> false
            else -> isTimed && name?.trim().equals(PHOTOGRAPH_MARKER, ignoreCase = true)
        }
    }

    private fun isPlaceSymbol(symbol: String): Boolean =
        TrailPlaceSymbol.entries.any { it.rawValue.equals(symbol, ignoreCase = true) }
}
