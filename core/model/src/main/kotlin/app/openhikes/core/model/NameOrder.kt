package app.openhikes.core.model

import java.text.CollationKey
import java.text.Collator
import java.util.Locale

/**
 * A–Z as the alphabet of [locale] files letters, with numbers by value ([NameNumbers]): Ł between L
 * and M in Polish, Å after Z in Swedish. My Hikes, search results and Offline Maps all go by it.
 *
 * Case, width and accents that make no letter of their own in that language do not count, so
 * "Écrins" and "ecrins" are equal in English and the caller's next criterion tells them apart.
 * [HikeNameMatch.key] is no key for this: it finds names, and strips the accents that do count.
 *
 * Each name's collation key is made once, so a sort only compares bytes. Make one for each sort: it
 * keeps the names it has read, and is not safe to share between threads.
 */
internal class NameOrder(private val locale: Locale) : Comparator<String> {
    private val collator by lazy(LazyThreadSafetyMode.NONE) {
        Collator.getInstance(locale).apply {
            strength = Collator.PRIMARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
    }
    private val keys = HashMap<String, CollationKey>()

    fun key(name: String): CollationKey = keys.getOrPut(name) {
        collator.getCollationKey(NameNumbers.key(name) { fold(it, locale) })
    }

    override fun compare(first: String, second: String): Int = key(first).compareTo(key(second))

    internal companion object {
        /** What a keycap emoji or an accent leaves on a digit, which would cut its number in two. */
        private val MARKS_ON_DIGITS = Regex("(?<=\\p{Nd})\\p{M}+")

        /** [name] without its case and width, its accents kept. */
        fun fold(name: String, locale: Locale): String = MARKS_ON_DIGITS.replace(lowercaseName(name, locale), "")
    }
}
