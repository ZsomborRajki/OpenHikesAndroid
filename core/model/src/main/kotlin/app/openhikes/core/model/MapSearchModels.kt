package app.openhikes.core.model

/**
 * Decision produced by [SearchQueryPolicy] for the latest text in the map search bar.
 */
sealed interface SearchQueryAction {
    /**
     * The field is blank: cancel any in-flight autocomplete request and clear suggestions.
     */
    data object Cancel : SearchQueryAction

    /**
     * The text is the echo of a suggestion or submission just committed: do not re-query.
     */
    data object Ignore : SearchQueryAction

    /**
     * Ask the place search source for autocomplete suggestions matching [fragment].
     */
    data class Request(val fragment: String) : SearchQueryAction
}

/**
 * Pure-JVM state machine gating place autocomplete requests against committed-query echoes and
 * blank queries.
 */
class SearchQueryPolicy {
    var committedQuery: String? = null
        private set

    fun action(query: String): SearchQueryAction {
        val trimmed = query.trim()
        return when {
            trimmed.isEmpty() -> {
                committedQuery = null
                SearchQueryAction.Cancel
            }
            trimmed == committedQuery -> SearchQueryAction.Ignore
            else -> {
                committedQuery = null
                SearchQueryAction.Request(trimmed)
            }
        }
    }

    /**
     * Marks [query] as already answered (for example after tapping a suggestion or pressing Search)
     * so its subsequent text-change echo is ignored rather than re-requested.
     */
    fun commit(query: String) {
        committedQuery = query.trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Clears any remembered committed query.
     */
    fun reset() {
        committedQuery = null
    }
}

/**
 * Place suggestion or geocoded map target returned by [MapPlaceSearchSource].
 */
data class MapPlaceSuggestion(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val coordinate: GeoCoordinate,
    val bounds: GeoBoundingBox? = null,
    val suggestedZoom: Double = DEFAULT_PLACE_ZOOM
) {
    companion object {
        const val DEFAULT_PLACE_ZOOM = 13.5
        const val CITY_PLACE_ZOOM = 11.5
        const val STREET_PLACE_ZOOM = 15.0
        const val REGION_PLACE_ZOOM = 8.5
        const val COUNTRY_PLACE_ZOOM = 6.0
    }
}

/**
 * User-meaningful reason why a home place search or a Trail Maker stop search came back with no place.
 */
enum class MapSearchFailureReason {
    NO_RESULTS,
    OFFLINE,

    /** Nothing was asked, because Data Saver is on and the network is metered. */
    DATA_SAVER,
    THROTTLED,
    UNAVAILABLE
}

/**
 * Structured place-search failure surfaced to the hiker after submitting a search query.
 */
data class MapSearchFailure(val reason: MapSearchFailureReason)

/**
 * Outcome of an explicit place search triggered by pressing Search or tapping the fallback row.
 */
sealed interface MapSearchResult {
    data class Found(val place: MapPlaceSuggestion) : MapSearchResult

    data class Failed(val failure: MapSearchFailure) : MapSearchResult
}

/**
 * Seam for region-biased place autocomplete and explicit place geocoding in Unified Map Search.
 */
interface MapPlaceSearchSource {
    suspend fun suggest(query: String, biasRegion: CommunityMapRegion? = null): List<MapPlaceSuggestion>

    suspend fun resolve(query: String, biasRegion: CommunityMapRegion? = null): MapSearchResult
}

/**
 * Deduplication key for a Community title search pairing the normalized query words with the map
 * area around which OpenStreetMap trail squares were searched.
 *
 * Two requests represent the same question only when both [title] and [area] agree; panning the map
 * to another valley produces a new request even for identical query words.
 */
data class CommunityTitleRequest(val title: String, val area: CommunitySearchArea?)

/**
 * Answer returned by [CuratedTrailSource.trailsMatching] combining matched OpenStreetMap trails
 * with whether at least one trail square in the search circle could not be read.
 */
data class CuratedTrailTitleAnswer(val trails: List<CuratedTrail>, val isMissingSquares: Boolean = false)
