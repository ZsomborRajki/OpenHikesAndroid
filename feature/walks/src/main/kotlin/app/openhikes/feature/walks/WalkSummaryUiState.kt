package app.openhikes.feature.walks

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.WalkShareFigures

/**
 * Immutable UI state for [WalkSummaryScreen].
 *
 * [trailAscentMeters] is the climb of the trail as it was walked, so it is `null` once the trail has
 * changed since.
 *
 * [hasHike] is `false` for a walk whose hike has gone: it keeps its own figures and the bar, and has
 * no trail to draw, no photos and nothing to show on the map.
 */
@Immutable
data class WalkSummaryUiState(
    val hikeId: HikeId,
    val walkId: String,
    val hikeTitle: String = "",
    val tintHex: String = RouteTint.DEFAULT_HEX,
    val walk: HikeWalk? = null,
    val graph: WalkSummaryGraph = WalkSummaryGraph.Bar,
    val figures: WalkShareFigures? = null,
    val trailAscentMeters: Double? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val isRouteChanged: Boolean = false,
    val canShowOnMap: Boolean = false,
    val canShare: Boolean = false,
    val hasHike: Boolean = false,
    val photos: List<HikePhoto> = emptyList(),
    val isLoaded: Boolean = false,
    /** This launch could not open the saved hikes, so what is not here is not gone. */
    val isLibraryUnavailable: Boolean = false
)

/**
 * What a walk's summary leads with, under how much of the trail the walk covered.
 */
@Immutable
sealed interface WalkSummaryGraph {
    /**
     * Nothing to draw a graph from: a trail with no heights, or a walk whose hike has gone. The bar
     * alone, as the summary always drew it.
     */
    data object Bar : WalkSummaryGraph

    /** The trail's profile, with the stretches of it the walk covered. */
    data class Profile(val profile: RouteProfile, val coverage: ElevationChartCoverage) : WalkSummaryGraph
}
