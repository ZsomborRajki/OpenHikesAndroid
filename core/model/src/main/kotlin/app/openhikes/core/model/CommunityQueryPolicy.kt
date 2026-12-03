package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max

/**
 * Current visible map viewport used by [CommunityQueryPolicy].
 */
data class CommunityMapRegion(val center: GeoCoordinate, val latitudeDelta: Double, val longitudeDelta: Double)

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

    private const val HALF_FACTOR = 2.0
    private const val HALF_TURN_DEGREES = 180.0
    private const val MIN_COS_LAT = 0.01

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
            )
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
}
