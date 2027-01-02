package app.openhikes.core.common

import app.openhikes.core.model.WordsLocale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The words of the titles the app gives a hike nobody named, in the hiker's language at the
 * moment it is named. A title is written once and kept: one named in German stays German after a
 * change of language, and nothing compares a stored title with these words. The app's are string
 * resources (`:core:data`), which keeps this module free of Android; tests use the English ones in
 * `:core:testing`.
 */
interface HikeTitleWords {
    /** “Trail, {date and time}”: a drawn trail saved without a name. */
    fun drawnTrail(madeOn: String): String

    /** “Track {number}”: an unnamed track of a file holding several, by its place in the file. */
    fun track(number: Int): String

    /**
     * “{file name}, Track {number}”: the same track when the file has a name. Its own phrase, not
     * the file name before [track], because several languages write the word in lower case there.
     */
    fun fileTrack(stem: String, number: Int): String

    /** “Imported Hike”: a track with neither a name nor a file name to take one from. */
    fun importedHike(): String

    /** “Restored Hike”: a hike from a backup whose record carries no title. */
    fun restoredHike(): String

    /** “Watch Hike, {date and time}”: a hike recorded on the watch alone, along no trail. */
    fun watchHike(recordedOn: String): String

    /**
     * Formats a date and clock time for unnamed hike titles, honoring the platform's 12/24-hour
     * setting when available. [locale] is the language of the other words here ([WordsLocale]),
     * not always the phone's.
     */
    fun formatDateTime(epochMillis: Long, zoneId: ZoneId, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(epochMillis))
}

/**
 * Single source of truth for hike title length and GPX track/filename fallback rules.
 *
 * Caps titles at 128 extended grapheme clusters and 512 UTF-8 bytes without splitting
 * surrogate pairs, flags, combining marks, or ZWJ sequences: the bounds of iOS's `HikeTitle`.
 */
object HikeTitle {
    val MAXIMUM_CHARACTERS: Int = TextBound.TITLE.characters
    val MAXIMUM_UTF8_BYTES: Int = TextBound.TITLE.utf8Bytes

    fun bounded(raw: String?): String? = BoundedText.bounded(raw, TextBound.TITLE)

    fun imported(trackName: String?, fileName: String?): String =
        bounded(trackName) ?: bounded(extractFileStem(fileName)).orEmpty()

    /**
     * The same, for one track of a file holding several: an unnamed track is the file's name with
     * its place in the file, because every unnamed track falling back to the bare file name would
     * be a list of identical hikes nobody can tell apart. The stem gives way to the track number:
     * it is cut to what the title's bounds leave once the number is in, so a long file name never
     * truncates the numbers away and leaves every track with the same title.
     */
    fun imported(trackName: String?, fileName: String?, trackNumber: Int, words: HikeTitleWords): String {
        bounded(trackName)?.let { return it }
        // The words around the stem, measured with an empty one: what is left of the bounds is the stem's.
        val frame = words.fileTrack("", trackNumber)
        val stem = BoundedText.bounded(
            extractFileStem(fileName),
            maxCharacters = MAXIMUM_CHARACTERS - frame.length,
            maxUtf8Bytes = MAXIMUM_UTF8_BYTES - frame.toByteArray(Charsets.UTF_8).size
        )
        return if (stem != null) words.fileTrack(stem, trackNumber) else words.track(trackNumber)
    }

    /**
     * Resolves the title of a drawn trail: bounded hiker input if non-blank, otherwise
     * `"Trail, <abbreviated date>, <short time>"` so unnamed drawn trails stay distinguishable.
     */
    fun drawn(
        name: String?,
        madeOnEpochMillis: Long,
        words: HikeTitleWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val custom = bounded(name)
        if (custom != null) return custom
        val stamp = words.formatDateTime(madeOnEpochMillis, zoneId, WordsLocale.of(locale))
        return bounded(words.drawnTrail(stamp)).orEmpty()
    }

    /**
     * The title of a hike recorded on the watch alone: the trail it was recorded along, bounded, or
     * `"Watch Hike, <abbreviated date>, <short time>"` from when it began, as the iPhone names an
     * Apple Watch walk. Named on the phone as the walk arrives, in the phone's language.
     */
    fun watchRecording(
        trailName: String?,
        recordedAtEpochMillis: Long,
        words: HikeTitleWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val trail = bounded(trailName)
        if (trail != null) return trail
        val stamp = words.formatDateTime(recordedAtEpochMillis, zoneId, WordsLocale.of(locale))
        return bounded(words.watchHike(stamp)).orEmpty()
    }

    private fun extractFileStem(fileName: String?): String? {
        val lastSegment = fileName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(".gpx", ignoreCase = true) }
        return lastSegment?.let { segment ->
            val dotIndex = segment.lastIndexOf('.')
            if (dotIndex > 0) segment.substring(0, dotIndex) else segment
        }
    }
}

/**
 * Result of committing a title edit against an existing hike's [displayTitle].
 *
 * Distinguishes unchanged text from an explicit clear (which resets `customName` to `null`
 * so the hike falls back to its original imported/recorded title).
 */
sealed interface HikeTitleEdit {
    data class Renamed(val customName: String?) : HikeTitleEdit

    data object Unchanged : HikeTitleEdit

    companion object {
        fun of(draft: String, displayTitle: String): HikeTitleEdit {
            val bounded = HikeTitle.bounded(draft)
            return if (bounded.orEmpty() == displayTitle) {
                Unchanged
            } else {
                Renamed(bounded)
            }
        }
    }
}
