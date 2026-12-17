package app.openhikes.core.common.gpx

import app.openhikes.core.model.TrailPlaceSymbol
import java.text.Normalizer
import java.util.Locale

/**
 * Whether a `<wpt>` is one of our photo markers or a marked place, decided by the file's structure
 * before its words (#191). Both apps write a photo marker as `<sym>Photo</sym>` beside a `<time>`
 * and a `<name>`, and a place with no `<time>` at all, its own `<sym>` if it has one.
 *
 * **The symbol decides first**, because it is the file saying what the waypoint is: *Photo* there is
 * a photo, and one of the eight [TrailPlaceSymbol]s is a place, whatever it is called. A hiker may
 * call a spring *Photo*; read by that name it was taken for a photo, then dropped for the capture
 * time a place never carries, and the spring and its note were lost on the way back in.
 *
 * **The name decides only beside a time**, for a reader that drops a symbol it has no glyph for or
 * swaps ours for its own but keeps the name and time. A photo needs its time to be kept at all, so a
 * timeless waypoint called *Photo* is a place: far likelier one our exporter wrote than a photo
 * another reader stripped of both its symbol and its time.
 *
 * The name may be any language's word for a photo, because the iOS app writes its device's word
 * (`GPXExport.photographName`); this app always writes the English one.
 */
internal object GpxWaypointKind {
    /** The `<sym>` both apps write on a photo marker, and the `<name>` this app writes. */
    private const val PHOTOGRAPH_SYMBOL = "Photo"

    /** The iOS app's word for a photo in each language it ships, as its exporter writes it. */
    private val PHOTOGRAPH_NAMES: Set<String> = setOf(
        PHOTOGRAPH_SYMBOL,
        "Bild",
        "Fotka",
        "Foto",
        "Fotó",
        "Fotoğraf",
        "Fotografia",
        "Fotografija",
        "Poză",
        "Zdjęcie",
        "Φωτογραφία",
        "Фото"
    ).mapTo(HashSet(), ::folded)

    fun isPhotograph(raw: RawGpxPoint): Boolean =
        isPhotograph(symbol = raw.symbol, name = raw.name, isTimed = raw.timestampEpochMillis != null)

    fun isPhotograph(symbol: String?, name: String?, isTimed: Boolean): Boolean {
        val trimmedSymbol = symbol?.trim().orEmpty()
        return when {
            trimmedSymbol.equals(PHOTOGRAPH_SYMBOL, ignoreCase = true) -> true
            isPlaceSymbol(trimmedSymbol) -> false
            else -> isTimed && name != null && folded(name) in PHOTOGRAPH_NAMES
        }
    }

    private fun isPlaceSymbol(symbol: String): Boolean =
        TrailPlaceSymbol.entries.any { it.rawValue.equals(symbol, ignoreCase = true) }

    /** Trimmed, composed and case-folded, so `Fotó` matches however a reader encoded its accent. */
    private fun folded(word: String): String =
        Normalizer.normalize(word.trim(), Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
}
