package app.openhikes.core.common

import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.MapPlaceSuggestion
import java.util.Collections
import java.util.Locale

/**
 * A search that names both a town and something in it. Google's Android geocoder returned
 * just Budapest for “Budapest Vásár”, but both Vásár utca and Vásár tér for “Vásár Budapest”.
 *
 * Only a locality the geocoder actually gave us can identify the town. Move that whole name,
 * including all the words in “New York”, and send only what the hiker typed. Folding accents and
 * case is for comparison on the device alone.
 */
class TownPlaceQuery private constructor(
    val alternate: String,
    private val town: String,
    private val terms: List<String>,
    private val locale: Locale
) {
    private val townName = Regex("""\b${Regex.escape(town)}\b""")

    /** A complete region name can disambiguate a town. The place must still explain every other word. */
    fun matchesRegion(place: MapPlaceSuggestion, locality: String?, vararg regions: String?): Boolean {
        if (townKey(locality, locale) != town) return false
        return regions.any { region ->
            val key = townKey(region, locale)
            val words = wordsIn(key)
            if (key == town || words.isEmpty()) return@any false
            val start = Collections.indexOfSubList(terms, words)
            start >= 0 && matchesTerms(place, terms.take(start) + terms.drop(start + words.size))
        }
    }

    /** A street, landmark or address in the right town that also accounts for the rest of the text. */
    fun matches(place: MapPlaceSuggestion, locality: String?): Boolean =
        townKey(locality, locale) == town && matchesTerms(place, terms)

    private fun matchesTerms(place: MapPlaceSuggestion, required: List<String>): Boolean {
        // Keep “New York” in “New York Public Library”, but never count the locality itself twice.
        val title = townKey(place.title, locale).takeUnless { it == town }.orEmpty()
        val address = HikeNameMatch.key(place.subtitle, locale).replace(townName, " ")
        val words = wordsIn("$title $address")
        return required.all { term -> words.any { it.startsWith(term) } }
    }

    companion object {
        private val PART = Regex("""[^\s\p{Z},،、，]+""")
        private val WORD = Regex("""[\p{L}\p{N}]+""")

        fun from(query: String, locality: String?, locale: Locale = Locale.getDefault()): TownPlaceQuery? {
            val town = townKey(locality, locale)
            val parts = PART.findAll(query).map { it.value }.toList()
            val count = town.count { it == ' ' } + 1
            if (town.isEmpty() || parts.size <= count) return null

            val first = parts.take(count).joinToString(" ")
            val last = parts.takeLast(count).joinToString(" ")

            fun withName(name: String, alternate: String): TownPlaceQuery? {
                val key = HikeNameMatch.key(name, locale)
                return if (key.none(Char::isLetter) || key == town) {
                    null
                } else {
                    TownPlaceQuery(alternate, town, wordsIn(key), locale)
                }
            }

            return when (town) {
                HikeNameMatch.key(first, locale) -> {
                    val name = parts.drop(count).joinToString(" ")
                    withName(name, "$name $first")
                }
                HikeNameMatch.key(last, locale) -> {
                    val name = parts.dropLast(count).joinToString(" ")
                    withName(name, "$last $name")
                }
                else -> null
            }
        }

        private fun townKey(name: String?, locale: Locale): String =
            PART.findAll(HikeNameMatch.key(name.orEmpty(), locale)).joinToString(" ") { it.value }

        private fun wordsIn(key: String): List<String> = WORD.findAll(key).map { it.value }.toList()
    }
}
