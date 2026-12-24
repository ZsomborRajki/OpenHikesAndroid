package app.openhikes.feature.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.TrailWalkPhase

/**
 * Immutable UI state rendered by [MapSearchResultsPane] and [MapSearchFailureDialog].
 */
@Immutable
data class MapSearchUiState(
    val query: String = "",
    val matchingHikes: List<HikeSummary> = emptyList(),
    val matchingCommunityListings: List<CommunityListing> = emptyList(),
    val placeSuggestions: List<MapPlaceSuggestion> = emptyList(),
    val nearbyCommunityListings: List<CommunityListing> = emptyList(),
    val isBrowsingCommunity: Boolean = false,
    val importedHikesByListingId: Map<String, HikeId> = emptyMap(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val selectedHikeId: HikeId? = null,
    val recordingHikeId: HikeId? = null,
    val walkedHikeId: HikeId? = null,
    val walkedPhase: TrailWalkPhase? = null,
    val isSubmittingPlace: Boolean = false,
    val searchFailure: MapSearchFailure? = null,
    /** This launch could not open the saved hikes, so whether one matches is not known. */
    val isLibraryUnavailable: Boolean = false
) {
    val hasDirectMatches: Boolean
        get() = matchingHikes.isNotEmpty() ||
            matchingCommunityListings.isNotEmpty() ||
            placeSuggestions.isNotEmpty()

    val hasCuratedMatches: Boolean
        get() = matchingCommunityListings.any { it.isCurated }

    val hasCuratedNearby: Boolean
        get() = nearbyCommunityListings.any { it.isCurated }
}
