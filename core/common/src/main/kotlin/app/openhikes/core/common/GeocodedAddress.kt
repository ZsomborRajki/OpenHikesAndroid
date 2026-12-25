package app.openhikes.core.common

import java.text.Normalizer
import java.util.Locale

/**
 * What the device's geocoder says about a place, and the one name OpenHikes gives it: the title of a
 * searched place, and what an unnamed stop, a photo or an area on the map is called.
 *
 * ## The feature's name is mostly no name
 *
 * Android calls [featureName] a name (“Golden Gate Bridge”). Google's geocoder has one there for a
 * summit, a hut or a known building, but fills it with the house number for every plain address, and
 * with the suite or the floor where it knows one (“Floor 7”, “Étage 0”). Those say nothing alone, so
 * such a place goes by its street address.
 *
 * ## The number goes where the country puts it
 *
 * Germans write “Hanielstraße 7”, Americans “1071 5th Avenue”. Google writes [addressLine] in the
 * order of the country the place is in, whatever language it is asked in, so the number is put on the
 * side of the street it has there, with what the line has between them: “Via Brera, 28”. The street
 * itself is [street], because the line shortens it (“Múzeum krt. 14-16”, “P.º del Prado, 8”). A line
 * that is missing, or has no such number beside the street, tells no order: the street stands alone.
 *
 * Villages without street names number their houses, and then only the line says what the number
 * belongs to: “Štrbské Pleso 4033”.
 */
data class GeocodedAddress(
    val featureName: String? = null,
    val street: String? = null,
    val houseNumber: String? = null,
    val town: String? = null,
    val region: String? = null,
    val postalCode: String? = null,
    val addressLine: String? = null
) {
    private val numberInLine: Regex? =
        (houseNumber ?: featureName?.takeIf { it != postalCode && it.isHouseNumber() })?.let(::numberPattern)

    private val line: String = addressLine?.normalized().orEmpty()

    /** The parts of the line between its commas. */
    private val lineParts: List<String> = line.split(COMMA).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * What the place is called: its own name, else its street address. `null` when the geocoder knows
     * no more than a town, or a house number with nothing to put it to.
     */
    fun name(): String? = HikeTitle.bounded(ownName() ?: streetAddress())

    /**
     * The same for a spot on the map, with its town: “Hanielstraße 7, Berchtesgaden”. `null` as well
     * when the name is only that of the area the spot is in: a postcode, a town or a region.
     */
    fun nameWithTown(): String? {
        val ownName = ownName()
        val place = if (ownName == null) streetAddress() else ownName.takeIf { it !in setOf(town, region, postalCode) }
        return HikeTitle.bounded(if (place == null || town == null || place.names(town)) place else "$place, $town")
    }

    /** Whether this is the town itself, or a house numbered in it: “Harrachov 213”. */
    private fun String.names(town: String): Boolean =
        this == town || (street == null && numberInLine?.replaceFirst(this, "")?.trim() == town)

    private fun ownName(): String? = featureName?.takeUnless { feature ->
        when {
            feature == houseNumber -> true
            street == null -> feature != postalCode && feature.isHouseNumber()
            feature in setOf(street, town, region, postalCode) || feature.isHouseNumber() -> true
            // A suite or a floor stands behind the number, a building in a part of its own.
            else -> (feature.length == 1 || feature.any(Char::isDigit)) && feature.normalized() !in lineParts
        }
    }

    private fun streetAddress(): String? = if (street == null) numberedHouse() else numbered(street) ?: street

    /** [street] with the number on the side it has in the line, or `null` when the line does not say. */
    private fun numbered(street: String): String? {
        val words = street.split(' ')
        return numberInLine?.findAll(line)?.firstNotNullOfOrNull { number ->
            val before = line.substring(0, number.range.first)
            val after = line.substring(number.range.last + 1)
            val gapBefore = before.takeLastWhile(::isGap)
            val gapAfter = after.takeWhile(::isGap)
            val wordBefore = before.removeSuffix(gapBefore).takeLastWhile { !isGap(it) }
            val wordAfter = after.removePrefix(gapAfter).takeWhile { !isGap(it) }
            when {
                gapBefore.isNotEmpty() && wordBefore.standsFor(words.last()) -> street + gapBefore + number.value
                gapAfter.isNotEmpty() && wordAfter.standsFor(words.first()) -> number.value + gapAfter + street
                else -> null
            }
        }
    }

    /** The part of the line that is the number and what it is counted in, never one with the postcode. */
    private fun numberedHouse(): String? = lineParts.firstOrNull { part ->
        val number = numberInLine?.find(part)?.range
        number != null &&
            (number.first == 0 || number.last == part.lastIndex) &&
            part.removeRange(number).any(Char::isLetter) &&
            (postalCode == null || postalCode !in part)
    }

    private companion object {
        const val COMMAS = ",،、"
        val COMMA = Regex("[$COMMAS]")
        val NUMBER_PARTS = Regex("""\p{N}+|\p{L}+""")
        const val BETWEEN_PARTS = """[^\p{L}\p{N}]*"""
        const val LABEL = """(?<![\p{L}\p{N}])(?:(?:n[or][.:°]?|#)\s?)?"""
        const val SUFFIX = """(?![\p{L}\p{N}])(?:[/–−-](?:\p{N}+\p{L}?|\p{L})(?![\p{L}\p{N}]))*(?:\.(?=[\s,]|$))?"""

        /** “7”, “12a”, “12–14”, “12/B”, “9 11”, “12.”, “# 8 - 68”, but not “5th”, “E5” or “Floor 7”. */
        val HOUSE_NUMBER =
            Regex("""#?\s?\p{N}+(?:\s?\p{L})?(?:[^\p{L}\p{N}]+(?:\p{N}+\p{L}?|\p{L}))*\.?""")

        /** [number] as a line may write it, with what belongs to it: “1/5” for “1”, “No:1”, “# 13A-15”. */
        fun numberPattern(number: String): Regex? = NUMBER_PARTS.findAll(number.normalized())
            .joinToString(BETWEEN_PARTS) { it.value }
            .takeIf { it.isNotEmpty() }
            ?.let { Regex(LABEL + it + SUFFIX, RegexOption.IGNORE_CASE) }

        fun isGap(char: Char): Boolean = char.isWhitespace() || char in COMMAS

        fun String.isHouseNumber(): Boolean = HOUSE_NUMBER.matches(this)

        /** One way to write digits and spaces: a phone in Japanese is told “４０３３” for the line's 4033. */
        fun String.normalized(): String = Normalizer.normalize(this, Normalizer.Form.NFKC)

        /** Whether this word is [word], whole or shortened: “krt.” for “körút”, “Rathauspl.” for “Rathausplatz”. */
        fun String.standsFor(word: String): Boolean {
            val short = letters()
            val whole = word.letters()
            var from = 0
            val isInOrder = short.all { letter ->
                val at = whole.indexOf(letter, from)
                from = at + 1
                at >= 0
            }
            return isInOrder && short.isNotEmpty() && whole.startsWith(short.first())
        }

        /** Without the marks over its letters and any punctuation, in lower case. */
        fun String.letters(): String = Normalizer.normalize(this, Normalizer.Form.NFKD)
            .lowercase(Locale.ROOT)
            .replace("ß", "ss")
            .filter(Char::isLetterOrDigit)
    }
}
