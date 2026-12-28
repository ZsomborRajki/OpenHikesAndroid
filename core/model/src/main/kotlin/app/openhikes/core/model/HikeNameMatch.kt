package app.openhikes.core.model

import java.text.Normalizer
import java.util.Locale

/**
 * Compose compatibility forms before casing so Turkish Ｉ and 𝐈 lowercase like I (ı), while
 * I plus a combining dot becomes İ (i) and I plus an acute becomes Í (í). Only then strip accents.
 * Search removes nonspacing marks only, while library sorting removes all marks.
 */
internal fun foldName(name: String, locale: Locale, marks: Regex): String {
    if (name.all { it <= '\u007F' }) return name.lowercase(locale)
    val lowercase = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(locale)
    return marks.replace(Normalizer.normalize(lowercase, Normalizer.Form.NFKD), "")
}

/**
 * Single source of truth for case-, diacritic-, and width-insensitive trail and place name
 * matching with prefix-first ranking.
 *
 * Uses Unicode NFKD compatibility decomposition so full-width characters collapse to ASCII and
 * combining diacritics strip cleanly (`"Zürichberg"` matches `"zurich"`, `"Sisakvirág"` matches
 * `"sisakvirag"`). Names starting with the folded query rank ahead of names merely containing it,
 * breaking ties alphabetically by folded key, with numbers by value ([NameNumbers]).
 */
object HikeNameMatch {
    const val RANK_PREFIX = 0
    const val RANK_CONTAINS = 1

    private val DIACRITICS_REGEX = Regex("\\p{Mn}+")

    /**
     * Reduces [name] to its case-, diacritic-, and width-folded comparison key.
     *
     * Lowercasing alone leaves sharp S distinct from SS and can give a prefix a final sigma
     * where the name has a medial one. Fold both after lowercasing to cover capital sharp S
     * and contextual sigma too.
     */
    fun key(name: String, locale: Locale = Locale.getDefault()): String {
        if (name.isEmpty()) return ""
        return foldName(name, locale, DIACRITICS_REGEX)
            .replace("ß", "ss")
            .replace('ς', 'σ')
    }

    /**
     * Scores a folded [nameKey] against a folded [queryKey], returning [RANK_PREFIX] (0) when the
     * name starts with the query, [RANK_CONTAINS] (1) when it contains it, or `null` when it does
     * not match (or [queryKey] is empty).
     */
    fun rank(nameKey: String, queryKey: String): Int? = when {
        queryKey.isEmpty() -> null
        nameKey.startsWith(queryKey) -> RANK_PREFIX
        nameKey.contains(queryKey) -> RANK_CONTAINS
        else -> null
    }

    /**
     * Returns the indices of [names] matching [query], ordered prefix-first and then alphabetically
     * by folded key, numbers by value.
     */
    fun rankedIndices(names: List<String>, query: String, locale: Locale = Locale.getDefault()): List<Int> {
        val queryKey = key(query.trim(), locale)
        if (queryKey.isEmpty() || names.isEmpty()) return emptyList()
        val matches = ArrayList<RankedIndex>(names.size)
        names.forEachIndexed { index, name ->
            val nameKey = key(name, locale)
            val score = rank(nameKey = nameKey, queryKey = queryKey)
            if (score != null) {
                val orderKey = NameNumbers.key(name) { key(it, locale) }
                matches.add(RankedIndex(index = index, rank = score, orderKey = orderKey))
            }
        }
        matches.sortWith(compareBy<RankedIndex> { it.rank }.thenBy { it.orderKey }.thenBy { it.index })
        return matches.map { it.index }
    }

    private data class RankedIndex(val index: Int, val rank: Int, val orderKey: String)
}
