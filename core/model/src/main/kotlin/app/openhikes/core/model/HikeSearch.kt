package app.openhikes.core.model

import java.util.Locale

/**
 * Memoized ranking of the hiker's own [HikeSummary] entries against a typed search query.
 *
 * Matches strictly against [HikeSummary.displayTitle] so renamed hikes are findable by their
 * visible name rather than their original GPX title. The cache is keyed by trimmed query plus each
 * hike's `(id, displayTitle)` pair so repeated UI passes (such as sheet drags or unrelated state
 * updates) avoid re-folding and re-sorting while keystrokes, renames, imports, or deletions
 * invalidate cleanly.
 */
class HikeSearch {
    private var cachedQuery: String = ""
    private var cachedLocaleTag: String = ""
    private var cachedInputs: List<InputKey> = emptyList()
    private var cachedIndices: List<Int> = emptyList()

    /**
     * Number of full folding/sorting passes performed since construction.
     */
    var rankingPasses: Int = 0
        private set

    fun rankedHikes(
        searchText: String,
        hikes: List<HikeSummary>,
        locale: Locale = Locale.getDefault()
    ): List<HikeSummary> {
        val trimmedQuery = searchText.trim()
        val localeTag = locale.toLanguageTag()
        return when {
            trimmedQuery.isEmpty() -> {
                clear()
                emptyList()
            }
            trimmedQuery == cachedQuery && localeTag == cachedLocaleTag && isCacheValid(hikes) ->
                cachedIndices.map { hikes[it] }
            else -> {
                rankingPasses += 1
                val nextInputs = hikes.map { InputKey(id = it.id, displayTitle = it.displayTitle) }
                val indices = HikeNameMatch.rankedIndices(
                    names = hikes.map { it.displayTitle },
                    query = trimmedQuery,
                    locale = locale
                )
                cachedQuery = trimmedQuery
                cachedLocaleTag = localeTag
                cachedInputs = nextInputs
                cachedIndices = indices
                indices.map { hikes[it] }
            }
        }
    }

    /**
     * Drops the cached ranking and releases references to previously matched hikes.
     */
    fun clear() {
        cachedQuery = ""
        cachedLocaleTag = ""
        cachedInputs = emptyList()
        cachedIndices = emptyList()
    }

    private fun isCacheValid(hikes: List<HikeSummary>): Boolean = cachedInputs.size == hikes.size &&
        hikes.indices.all { index ->
            cachedInputs[index].id == hikes[index].id &&
                cachedInputs[index].displayTitle == hikes[index].displayTitle
        }

    private data class InputKey(val id: HikeId, val displayTitle: String)

    companion object {
        /**
         * Pure ranking of [hikes] matching [query] by [HikeSummary.displayTitle] using
         * [HikeNameMatch].
         */
        fun rankHikes(
            hikes: List<HikeSummary>,
            query: String,
            locale: Locale = Locale.getDefault()
        ): List<HikeSummary> {
            val trimmed = query.trim()
            if (trimmed.isEmpty() || hikes.isEmpty()) return emptyList()
            val indices = HikeNameMatch.rankedIndices(
                names = hikes.map { it.displayTitle },
                query = trimmed,
                locale = locale
            )
            return indices.map { hikes[it] }
        }
    }
}
