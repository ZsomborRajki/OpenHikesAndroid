package app.openhikes.core.map

import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailPointQuery
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Isolated holder tracking the live map camera and projected unobstructed viewport so feature
 * destinations (such as Add Place center-pin placement, Community area search, and Search This
 * Area) can observe coarse search eligibility without hoisting high-frequency camera ticks into
 * root shell chrome or leaking MapLibre types.
 */
@Singleton
class MapCameraTracker @Inject constructor() {
    private val cameraStateFlow = MutableStateFlow(MapCameraState())
    private val visibleRegionFlow = MutableStateFlow<MapVisibleRegion?>(null)

    @Volatile
    private var hasReportedCamera = false

    /** Changes on a pan or zoom by the hiker, never just because the viewport was resized. */
    var gestureRevision: Long = 0L
        private set

    fun onUserCameraGesture() {
        gestureRevision++
    }

    val cameraState: StateFlow<MapCameraState> = cameraStateFlow.asStateFlow()

    /**
     * Emits only when the visible map crosses [TrailPointQuery.MAXIMUM_RADIUS_METERS], keeping
     * *Search This Area* controls reactive without recomposing on every pan tick.
     */
    val canSearchVisibleArea: Flow<Boolean> = combine(cameraStateFlow, visibleRegionFlow) { camera, visible ->
        searchableAreaFor(camera, visible) != null
    }.distinctUntilChanged()

    /**
     * Emits only when the visible map crosses [CommunityQueryPolicy.MAXIMUM_RADIUS_METERS], keeping
     * the Community *Search This Area* pill reactive without recomposing on every pan tick.
     */
    val canSearchCommunityArea: Flow<Boolean> = combine(cameraStateFlow, visibleRegionFlow) { camera, visible ->
        CommunityQueryPolicy.searchArea(communityRegionFor(camera, visible)) != null
    }.distinctUntilChanged()

    fun update(state: MapCameraState) {
        hasReportedCamera = true
        cameraStateFlow.value = state
    }

    fun updateVisibleRegion(region: MapVisibleRegion?) {
        if (region != null) {
            hasReportedCamera = true
        }
        visibleRegionFlow.value = region
    }

    /**
     * Returns the visible map search area from the renderer's projected unobstructed viewport
     * (falling back to a bounded camera estimate when the projection is unavailable), or `null`
     * when zoomed out past [TrailPointQuery.MAXIMUM_RADIUS_METERS].
     */
    fun currentSearchableArea(): PlaceSearchArea? = searchableAreaFor(cameraStateFlow.value, visibleRegionFlow.value)

    /**
     * Returns the visible [CommunityMapRegion] from the renderer's projected unobstructed viewport,
     * falling back to a camera estimate when the projection is unavailable.
     */
    fun currentCommunityRegion(): CommunityMapRegion =
        communityRegionFor(cameraStateFlow.value, visibleRegionFlow.value)

    /**
     * Returns the latest settled [CommunityMapRegion], or `null` before the map has reported one.
     */
    fun currentCommunityRegionOrNull(): CommunityMapRegion? = if (hasReportedCamera) currentCommunityRegion() else null

    /**
     * Circular 25–50 km search area around the latest settled map center for typed OSM trail
     * searches, or `null` before the map has reported a viewport.
     */
    fun currentTitleSearchArea(): CommunitySearchArea? =
        currentCommunityRegionOrNull()?.let(CommunityQueryPolicy::titleSearchArea)

    companion object {
        private const val EARTH_CIRCUMFERENCE_METERS = 40_075_016.686
        private const val APPROX_HALF_VIEWPORT_TILES = 0.75
        private const val HALF_TURN_DEGREES = 180.0
        private const val MIN_COS_LAT = 0.01
        private const val FULL_SPAN_FACTOR = 2.0
        private const val HALF_SPAN_DIVISOR = 2.0
        private const val MAX_FALLBACK_LAT = 85.0

        fun searchableAreaFor(camera: MapCameraState, visibleRegion: MapVisibleRegion?): PlaceSearchArea? =
            if (visibleRegion != null) searchableAreaFor(visibleRegion) else searchableAreaFor(camera)

        fun searchableAreaFor(visibleRegion: MapVisibleRegion): PlaceSearchArea? {
            val radiusMeters = visibleRadiusMeters(
                centerLatitude = visibleRegion.center.latitude,
                latitudeDelta = visibleRegion.latitudeDelta,
                longitudeDelta = visibleRegion.longitudeDelta
            )
            if (!radiusMeters.isFinite() || radiusMeters !in 1.0..TrailPointQuery.MAXIMUM_RADIUS_METERS) {
                return null
            }
            val area = PlaceSearchArea(
                center = visibleRegion.center,
                radiusMeters = radiusMeters,
                bounds = visibleRegion.bounds
            )
            return area.takeIf { TrailPointQuery.searchBoxes(it).isNotEmpty() }
        }

        fun searchableAreaFor(camera: MapCameraState): PlaceSearchArea? {
            val cosLat = cos(camera.center.latitude * PI / HALF_TURN_DEGREES).coerceAtLeast(MIN_COS_LAT)
            val tileMeters = EARTH_CIRCUMFERENCE_METERS * cosLat / 2.0.pow(camera.zoom)
            val radiusMeters = tileMeters * APPROX_HALF_VIEWPORT_TILES
            if (radiusMeters !in 1.0..TrailPointQuery.MAXIMUM_RADIUS_METERS) return null
            val latDelta = radiusMeters / RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val lonDelta = (radiusMeters / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat))
                .coerceAtMost(HALF_TURN_DEGREES)
            val bounds = GeoBoundingBox(
                southLat = (camera.center.latitude - latDelta).coerceIn(-MAX_FALLBACK_LAT, MAX_FALLBACK_LAT),
                westLon = RouteGeometry.normalizedLongitude(camera.center.longitude - lonDelta),
                northLat = (camera.center.latitude + latDelta).coerceIn(-MAX_FALLBACK_LAT, MAX_FALLBACK_LAT),
                eastLon = RouteGeometry.normalizedLongitude(camera.center.longitude + lonDelta)
            )
            return PlaceSearchArea(
                center = camera.center,
                radiusMeters = radiusMeters,
                bounds = bounds
            )
        }

        fun communityRegionFor(camera: MapCameraState, visibleRegion: MapVisibleRegion?): CommunityMapRegion =
            if (visibleRegion != null) communityRegionFor(visibleRegion) else communityRegionFor(camera)

        fun communityRegionFor(visibleRegion: MapVisibleRegion): CommunityMapRegion = CommunityMapRegion(
            center = visibleRegion.center,
            latitudeDelta = visibleRegion.latitudeDelta.coerceIn(MIN_SPAN_DEGREES, MAX_LAT_SPAN_DEGREES),
            longitudeDelta = visibleRegion.longitudeDelta.coerceIn(MIN_SPAN_DEGREES, MAX_LON_SPAN_DEGREES),
            bounds = visibleRegion.bounds
        )

        fun communityRegionFor(camera: MapCameraState): CommunityMapRegion {
            val cosLat = cos(camera.center.latitude * PI / HALF_TURN_DEGREES).coerceAtLeast(MIN_COS_LAT)
            val tileMeters = EARTH_CIRCUMFERENCE_METERS * cosLat / 2.0.pow(camera.zoom)
            val halfSpanMeters = tileMeters * APPROX_HALF_VIEWPORT_TILES
            val latDelta = (halfSpanMeters * FULL_SPAN_FACTOR) / RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val lonDelta = (halfSpanMeters * FULL_SPAN_FACTOR) / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat)
            return CommunityMapRegion(
                center = camera.center,
                latitudeDelta = latDelta.coerceIn(MIN_SPAN_DEGREES, MAX_LAT_SPAN_DEGREES),
                longitudeDelta = lonDelta.coerceIn(MIN_SPAN_DEGREES, MAX_LON_SPAN_DEGREES)
            )
        }

        private fun visibleRadiusMeters(centerLatitude: Double, latitudeDelta: Double, longitudeDelta: Double): Double {
            if (!latitudeDelta.isFinite() || !longitudeDelta.isFinite()) return Double.NaN
            val halfLatMeters = (latitudeDelta / HALF_SPAN_DIVISOR) * RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val cosLat = cos(centerLatitude * PI / HALF_TURN_DEGREES).coerceAtLeast(MIN_COS_LAT)
            val halfLonMeters = (longitudeDelta / HALF_SPAN_DIVISOR) * RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat
            return max(halfLatMeters, halfLonMeters)
        }

        private const val MIN_SPAN_DEGREES = 0.0005
        private const val MAX_LAT_SPAN_DEGREES = 170.0
        private const val MAX_LON_SPAN_DEGREES = 360.0
    }
}
