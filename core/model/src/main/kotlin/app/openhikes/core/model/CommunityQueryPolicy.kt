package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

/**
 * Current visible map viewport used by [CommunityQueryPolicy]. [bounds], when the renderer could
 * project the view, is the box the visible ground spans, which a tilted view does not center on
 * [center]; without it the spans are taken symmetrically around [center].
 */
data class CommunityMapRegion(
    val center: GeoCoordinate,
    val latitudeDelta: Double,
    val longitudeDelta: Double,
    val bounds: GeoBoundingBox? = null
)

/**
 * Decision produced by [CommunityQueryPolicy] for opening Community or tapping *Search This Area*.
 */
sealed interface CommunityQueryAction {
    data class Fetch(val area: CommunitySearchArea) : CommunityQueryAction

    data object ZoomIn : CommunityQueryAction

    data object Stay : CommunityQueryAction
}

/**
 * Pure-JVM policy deciding when the Community tab fetches, offers *Search This Area*, or asks the
 * hiker to zoom in. Panning never fires requests automatically; it only updates the offer state.
 */
object CommunityQueryPolicy {
    const val MINIMUM_RADIUS_METERS = 10_000.0
    const val MAXIMUM_RADIUS_METERS = 100_000.0
    const val WIDE_THRESHOLD_METERS = 40_000.0
    const val RESULT_LIMIT = 25
    const val WIDE_RESULT_LIMIT = 50
    const val RECENTER_FRACTION = 0.5
    const val ZOOM_FACTOR = 2.0
    const val TITLE_SEARCH_MIN_RADIUS_METERS = 25_000.0
    const val TITLE_SEARCH_MAX_RADIUS_METERS = 50_000.0

    private const val HALF_FACTOR = 2.0
    private const val HALF_TURN_DEGREES = 180.0
    private const val MIN_COS_LAT = 0.01
    private const val REGION_EQUIVALENCE_TOLERANCE = 1e-6

    /**
     * Converts [region] into a searchable [CommunitySearchArea], clamping the minimum radius to
     * [MINIMUM_RADIUS_METERS], or returns `null` when the viewport is non-finite or wider than
     * [MAXIMUM_RADIUS_METERS].
     */
    fun searchArea(region: CommunityMapRegion): CommunitySearchArea? {
        val rawRadius = visibleRadiusMeters(region)
        if (!rawRadius.isFinite() || rawRadius <= 0.0 || rawRadius > MAXIMUM_RADIUS_METERS) {
            return null
        }
        return CommunitySearchArea(
            center = region.center,
            radiusMeters = max(rawRadius, MINIMUM_RADIUS_METERS),
            visibleSpan = CommunityVisibleSpan(
                latitudeDelta = region.latitudeDelta,
                longitudeDelta = region.longitudeDelta
            ),
            bounds = region.bounds
        )
    }

    fun visibleRadiusMeters(region: CommunityMapRegion): Double {
        if (!region.latitudeDelta.isFinite() || !region.longitudeDelta.isFinite()) return Double.NaN
        val halfLatMeters = (region.latitudeDelta / HALF_FACTOR) * RouteGeometry.METERS_PER_DEGREE_LATITUDE
        val cosLat = cos(region.center.latitude * PI / HALF_TURN_DEGREES).coerceAtLeast(MIN_COS_LAT)
        val halfLonMeters = (region.longitudeDelta / HALF_FACTOR) * RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat
        return max(halfLatMeters, halfLonMeters)
    }

    fun resultLimit(area: CommunitySearchArea): Int =
        if (area.radiusMeters > WIDE_THRESHOLD_METERS) WIDE_RESULT_LIMIT else RESULT_LIMIT

    fun shouldOfferSearch(currentRegion: CommunityMapRegion, searchedArea: CommunitySearchArea?): Boolean {
        val currentArea = searchArea(currentRegion)
        return when {
            currentArea == null -> false
            searchedArea == null -> true
            else -> {
                val movedMeters = RouteGeometry.distanceMeters(searchedArea.center, currentArea.center)
                val movedFarEnough = movedMeters >= searchedArea.radiusMeters * RECENTER_FRACTION
                val zoomedOut = currentArea.radiusMeters >= searchedArea.radiusMeters * ZOOM_FACTOR
                val zoomedIn = searchedArea.radiusMeters >= currentArea.radiusMeters * ZOOM_FACTOR
                movedFarEnough || zoomedOut || zoomedIn
            }
        }
    }

    fun onBrowseOpened(currentRegion: CommunityMapRegion, searchedArea: CommunitySearchArea?): CommunityQueryAction =
        if (searchedArea != null) {
            CommunityQueryAction.Stay
        } else {
            onSearchThisArea(currentRegion)
        }

    fun onSearchThisArea(currentRegion: CommunityMapRegion): CommunityQueryAction {
        val area = searchArea(currentRegion)
        return if (area != null) {
            CommunityQueryAction.Fetch(area)
        } else {
            CommunityQueryAction.ZoomIn
        }
    }

    /**
     * Circular search area around the center of [region] for typed OSM trail-name searches.
     *
     * Clamps the visible radius to [TITLE_SEARCH_MIN_RADIUS_METERS]..[TITLE_SEARCH_MAX_RADIUS_METERS]
     * (25–50 km) with `visibleSpan = null` so routes in surrounding hills are findable even at
     * street zoom while bounding the number of trail squares read during a typing pause.
     */
    fun titleSearchArea(region: CommunityMapRegion): CommunitySearchArea {
        val visible = visibleRadiusMeters(region)
        val radius = if (visible.isFinite() && visible > 0.0) {
            visible.coerceIn(TITLE_SEARCH_MIN_RADIUS_METERS, TITLE_SEARCH_MAX_RADIUS_METERS)
        } else {
            TITLE_SEARCH_MIN_RADIUS_METERS
        }
        return CommunitySearchArea(
            center = region.center,
            radiusMeters = radius,
            visibleSpan = null
        )
    }

    /**
     * Whether two map regions are close enough (within `1e-6` degrees in center and span) that
     * repeating a region-biased search would ask the same question.
     */
    fun isEquivalentRegion(lhs: CommunityMapRegion?, rhs: CommunityMapRegion?): Boolean = when {
        lhs == null && rhs == null -> true
        lhs == null || rhs == null -> false
        else -> abs(lhs.center.latitude - rhs.center.latitude) <= REGION_EQUIVALENCE_TOLERANCE &&
            abs(lhs.center.longitude - rhs.center.longitude) <= REGION_EQUIVALENCE_TOLERANCE &&
            abs(lhs.latitudeDelta - rhs.latitudeDelta) <= REGION_EQUIVALENCE_TOLERANCE &&
            abs(lhs.longitudeDelta - rhs.longitudeDelta) <= REGION_EQUIVALENCE_TOLERANCE
    }
}
