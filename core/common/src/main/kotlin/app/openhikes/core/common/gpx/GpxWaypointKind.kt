package app.openhikes.core.common.gpx

import app.openhikes.core.model.TrailPlaceSymbol

/**
 * What a `<wpt>` says it is: a photo or a place, and for a place its kind ([placeSymbol]) and whether it
 * has a name ([placeName]).
 *
 * Whether it is one of our photo markers or a marked place is decided by the file's structure
 * before its words (#191). Every version of both apps writes a photo marker as `<sym>Photo</sym>`
 * beside a `<time>` and a `<name>`, and a place with no `<time>` at all, its own `<sym>` if it has one.
 *
 * **Without a time it is a place**, whatever its symbol and name, as on iOS: no photo of ours lacks
 * one, so an untimed *Photo* is somebody else's viewpoint, or a place our exporter wrote under that
 * name. A time that cannot be true still counts as one here: a camera whose clock was never set took
 * a photo all the same. Text that is no time at all does not: neither app writes any, so keeping the
 * waypoint as a place loses nothing, where iOS leaves it out.
 *
 * **Beside a time the symbol decides first**, because it is the file saying what the waypoint is:
 * *Photo* there is a photo, and one of the eight [TrailPlaceSymbol]s is a place, whatever it is
 * called: a hiker may call a spring *Photo*.
 *
 * **The name decides last**, for a reader that drops a symbol it has no glyph for or swaps ours for
 * its own but keeps the name and time.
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

    /** The `<name>` this app writes on a place with neither a name nor a symbol. */
    private const val UNNAMED_PLACE = "Place"

    fun isPhotograph(raw: RawGpxPoint): Boolean =
        isPhotograph(symbol = raw.symbol, name = raw.name, isTimed = raw.isTimed)

    fun isPhotograph(symbol: String?, name: String?, isTimed: Boolean): Boolean {
        val trimmedSymbol = symbol?.trim().orEmpty()
        return when {
            !isTimed -> false
            isPhotographMarker(trimmedSymbol) -> true
            placeKind(trimmedSymbol) != null -> false
            else -> isPhotographMarker(name?.trim())
        }
    }

    /**
     * The symbol a place keeps: its kind's own spelling, or another app's `<sym>` as written. Not
     * *Photo*, which would make the place a photo in any file that gives it a time.
     */
    fun placeSymbol(symbol: String?): String? =
        placeKind(symbol)?.rawValue ?: symbol?.trim()?.takeUnless { it.isEmpty() || isPhotographMarker(it) }

    /**
     * The `<name>` a place is written under: its own, or what it is, so that it is no nameless dot in
     * another app. [placeName] is the other end.
     */
    fun writtenPlaceName(name: String, symbol: String?): String = name.ifBlank { symbol ?: UNNAMED_PLACE }

    /**
     * The name a place keeps, or `null` when it is only the word [writtenPlaceName] put there for one of
     * our kinds or for no kind (#727). Kept, that English word would be the place's name in every language;
     * without it, every screen says what the place is in the hiker's own. A place somebody really called
     * *Water*, beside that symbol, loses nothing by it, whatever the case.
     *
     * A name that repeats another app's symbol (*Waterfall*) stays: such a place shows as a plain pin, so
     * its name is all that says what it is. One without a name therefore comes back named for its symbol.
     */
    fun placeName(name: String?, symbol: String?): String? {
        val trimmed = name?.trim().orEmpty()
        val kind = placeKind(symbol)
        val isStandIn = if (kind != null) {
            trimmed.equals(kind.rawValue, ignoreCase = true)
        } else {
            symbol.isNullOrBlank() && trimmed == UNNAMED_PLACE
        }
        return trimmed.takeUnless { isStandIn }
    }

    private fun isPhotographMarker(label: String?): Boolean = label.equals(PHOTOGRAPH_MARKER, ignoreCase = true)

    private fun placeKind(symbol: String?): TrailPlaceSymbol? = TrailPlaceSymbol.fromStoredId(symbol?.trim())
}
