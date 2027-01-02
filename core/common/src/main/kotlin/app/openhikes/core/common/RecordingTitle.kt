package app.openhikes.core.common

import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.WordsLocale
import java.text.BreakIterator
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The part of the day a recording started in, which names a walk nothing else names.
 */
enum class RecordingTimeOfDay {
    MORNING,
    AFTERNOON,
    EVENING,

    /** Night: the walk is called a plain hike. */
    OTHER;

    companion object {
        private const val MORNING_START_HOUR = 5
        private const val NOON_HOUR = 12
        private const val AFTERNOON_END_HOUR = 17
        private const val EVENING_END_HOUR = 22

        fun atHour(hour: Int): RecordingTimeOfDay = when (hour) {
            in MORNING_START_HOUR until NOON_HOUR -> MORNING
            in NOON_HOUR until AFTERNOON_END_HOUR -> AFTERNOON
            in AFTERNOON_END_HOUR until EVENING_END_HOUR -> EVENING
            else -> OTHER
        }
    }
}

/**
 * The sentences a recording's suggested name is made of, in the hiker's language.
 *
 * Each is a whole pattern with its parts as placeholders, so a language can put the day, the town,
 * or the word for a loop where its grammar wants them; nothing here glues words together. The
 * app's are string resources (`:core:location`), which keeps this module free of Android; tests
 * use the English ones in `:core:testing`.
 */
interface RecordingTitleWords {
    /** “Morning Hike – {day}”: the name of a walk with neither a town nor a trail. */
    fun timeOfDay(timeOfDay: RecordingTimeOfDay, day: String): String

    /** “{town or trail} – {day}”. */
    fun placeAndDay(place: String, day: String): String

    /** “{town} – {trail} – {day}”. */
    fun townTrailAndDay(town: String, trail: String, day: String): String

    /** “{trail} Loop”: a trail's name, as somebody else wrote it, with the word for a loop. */
    fun loop(trail: String): String
}

/**
 * Generates default and trail-aware hike titles for recordings and applies [HikeTitle] bounds.
 */
object RecordingTitle {
    private val BYTES_PER_CLUSTER = HikeTitle.MAXIMUM_UTF8_BYTES / HikeTitle.MAXIMUM_CHARACTERS
    private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")

    private val loopWords: Set<String> = listOf(
        "loop",
        "circuit",
        "circular",
        "round",
        "runde",
        "boucle",
        "tour",
        "circuito",
        "vuelta",
        "anillo",
        "anello",
        "giro",
        "коло",
        "навколо",
        "dookoła",
        "wokół",
        "rondje",
        "ommetje",
        "slinga",
        "rundan"
    ).mapTo(HashSet()) { folded(it) }

    private val loopStems: List<String> = listOf(
        "rundweg",
        "rundwander",
        "rundtour",
        "rundgang",
        "rundkurs",
        "rundstrecke",
        "rundtur",
        "кольц",
        "круг",
        "кільц",
        "pętl",
        "okrężn",
        "körtúra",
        "körút",
        "körséta",
        "rondwandel",
        "okruh"
    ).map { folded(it) }

    fun defaultTitle(
        startedAtEpochMillis: Long,
        words: RecordingTitleWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val localTime = Instant.ofEpochMilli(startedAtEpochMillis).atZone(zoneId)
        val timeOfDay = RecordingTimeOfDay.atHour(localTime.hour)
        val raw = words.timeOfDay(timeOfDay, day(startedAtEpochMillis, zoneId = zoneId, locale = locale))
        return HikeTitle.bounded(raw).orEmpty().ifBlank { raw }
    }

    /**
     * Composes a title from the walk's optional [city], dominant [trail], [shape], and date,
     * preserving the day and the loop's word within [HikeTitle] grapheme and UTF-8 bounds.
     * Returns `null` when neither [city] nor [trail] is available.
     *
     * The day, the words and the separators take their room first, and the town and the trail
     * share what is left: a long town gives up its end only to leave the trail what it needs, or
     * half the room when the trail needs more.
     */
    @Suppress("LongParameterList")
    fun title(
        city: String?,
        trail: String?,
        shape: RouteShape?,
        startedAtEpochMillis: Long,
        words: RecordingTitleWords,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String? {
        val trailName = named(trail)
        val town = named(city)?.takeUnless { candidate -> trailName != null && says(trailName, candidate) }
        val isLoop = shape == RouteShape.LOOP && trailName != null && !saysLoop(trailName)
        val dayPart = day(startedAtEpochMillis, zoneId = zoneId, locale = locale)
        return if (town == null && trailName == null) {
            null
        } else {
            composeBoundedTitle(town = town, trailName = trailName, isLoop = isLoop, dayPart = dayPart, words = words)
        }
    }

    private fun composeBoundedTitle(
        town: String?,
        trailName: String?,
        isLoop: Boolean,
        dayPart: String,
        words: RecordingTitleWords
    ): String? {
        val room = Room()
        // The sentence with its names left out is what the day, the words and the separators need.
        room.take(
            if (town != null && trailName != null) {
                words.townTrailAndDay(town = "", trail = "", day = dayPart)
            } else {
                words.placeAndDay(place = "", day = dayPart)
            }
        )
        if (isLoop) room.take(words.loop(""))

        val fittedTown = town?.let { room.fit(it, leavingRoomFor = trailName) }
        val fittedTrail = trailName?.let { room.fit(it) }
        val trailPart = fittedTrail?.let { if (isLoop) words.loop(it) else it }
        val composed = when {
            fittedTown != null && trailPart != null -> words.townTrailAndDay(fittedTown, trailPart, dayPart)
            fittedTown != null -> words.placeAndDay(fittedTown, dayPart)
            trailPart != null -> words.placeAndDay(trailPart, dayPart)
            else -> null
        }
        return composed?.let(HikeTitle::bounded)
    }

    /** The day as the title's [RecordingTitleWords] write it: in the app's language, whatever the phone's. */
    fun day(epochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(WordsLocale.of(locale))
            .withZone(zoneId)
            .format(Instant.ofEpochMilli(epochMillis))

    /**
     * Whether [trail] already contains [town] as whole words (ignoring case and diacritics).
     */
    fun says(trail: String, town: String): Boolean {
        val townWords = wordsOf(town)
        val trailWords = wordsOf(trail)
        if (townWords.isEmpty() || townWords.size > trailWords.size) return false
        return (0..(trailWords.size - townWords.size)).any { start ->
            trailWords.subList(start, start + townWords.size) == townWords
        }
    }

    /**
     * Whether [name] already describes a loop in common European hiking languages.
     */
    fun saysLoop(name: String): Boolean = folded(name)
        .splitToSequence { !it.isLetter() }
        .filter { it.isNotEmpty() }
        .any { word -> loopWords.contains(word) || loopStems.any { stem -> word.contains(stem) } }

    private fun wordsOf(text: String): List<String> = folded(text)
        .splitToSequence { !it.isLetterOrDigit() }
        .filter { it.isNotEmpty() }
        .toList()

    private fun named(part: String?): String? = part?.trim()?.takeIf { it.isNotEmpty() }

    private fun folded(text: String): String {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKD)
        return COMBINING_MARKS_REGEX.replace(normalized, "").lowercase(Locale.ROOT)
    }

    private fun String.splitToSequence(delimiter: (Char) -> Boolean): Sequence<String> = sequence {
        var start = 0
        for (i in indices) {
            if (delimiter(this@splitToSequence[i])) {
                if (i > start) yield(substring(start, i))
                start = i + 1
            }
        }
        if (start < length) yield(substring(start))
    }

    private fun graphemeCount(text: String): Int {
        if (text.isEmpty()) return 0
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) count += 1
        return count
    }

    private class Room {
        private var clusters = HikeTitle.MAXIMUM_CHARACTERS
        private var utf8Bytes = HikeTitle.MAXIMUM_UTF8_BYTES

        fun take(text: String) {
            clusters -= graphemeCount(text)
            utf8Bytes -= text.encodeToByteArray().size
        }

        fun fit(name: String, leavingRoomFor: String? = null): String? {
            val clusterRoom = leavingRoomFor?.let { max(clusters / 2, clusters - graphemeCount(it)) } ?: clusters
            val byteRoom = leavingRoomFor?.let { max(utf8Bytes / 2, utf8Bytes - it.encodeToByteArray().size) }
                ?: utf8Bytes
            val allowed = min(clusterRoom, byteRoom / BYTES_PER_CLUSTER)
            val fitted = if (allowed > 0) BoundedText.bounded(name, TextBound(allowed)) else null
            if (fitted != null) take(fitted)
            return fitted
        }
    }
}

/**
 * Resolves whether the hiker typed a custom name at Stop or kept the offered title.
 */
object RecordingStopName {
    fun typed(field: String, offered: String?): String? = when (val edit = HikeTitleEdit.of(field, offered.orEmpty())) {
        HikeTitleEdit.Unchanged -> null
        is HikeTitleEdit.Renamed -> edit.customName
    }
}
