package app.openhikes.core.testing

import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.MapSearchResult

/**
 * Deterministic in-memory [MapPlaceSearchSource] for pure-JVM and Robolectric tests.
 */
class FakeMapPlaceSearchSource(
    var places: List<MapPlaceSuggestion> = emptyList(),
    var forcedFailure: MapSearchFailureReason? = null
) : MapPlaceSearchSource {
    val suggestRequests = mutableListOf<Pair<String, CommunityMapRegion?>>()
    val resolveRequests = mutableListOf<Pair<String, CommunityMapRegion?>>()

    var suggestProvider: (suspend (String, CommunityMapRegion?) -> List<MapPlaceSuggestion>)? = null
    var resolveProvider: (suspend (String, CommunityMapRegion?) -> MapSearchResult)? = null

    override suspend fun suggest(query: String, biasRegion: CommunityMapRegion?): List<MapPlaceSuggestion> {
        suggestRequests.add(query to biasRegion)
        val provider = suggestProvider
        return when {
            provider != null -> provider(query, biasRegion)
            forcedFailure != null -> emptyList()
            else -> HikeNameMatch.rankedIndices(places.map { it.title }, query).map { places[it] }
        }
    }

    override suspend fun resolve(query: String, biasRegion: CommunityMapRegion?): MapSearchResult {
        resolveRequests.add(query to biasRegion)
        val provider = resolveProvider
        val failure = forcedFailure
        return when {
            provider != null -> provider(query, biasRegion)
            failure != null -> MapSearchResult.Failed(MapSearchFailure(failure))
            else -> {
                val first = HikeNameMatch.rankedIndices(places.map { it.title }, query)
                    .firstOrNull()
                    ?.let { places[it] }
                if (first != null) {
                    MapSearchResult.Found(first)
                } else {
                    MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
                }
            }
        }
    }
}
