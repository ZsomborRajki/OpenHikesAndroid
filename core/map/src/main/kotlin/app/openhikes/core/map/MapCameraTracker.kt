package app.openhikes.core.map

import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailPointQuery
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Isolated holder tracking the live map camera position and zoom so feature destinations
 * (such as Add Place center-pin placement, Community area search, and Search This Area) can
 * observe camera updates without hoisting high-frequency camera ticks into root shell chrome.
 */
@Singleton
class MapCameraTracker @Inject constructor() {
    private val cameraStateFlow = MutableStateFlow(MapCameraState())

    @Volatile
    private var hasReportedCamera = false

    val cameraState: StateFlow<MapCameraState> = cameraStateFlow.asStateFlow()

    /**
     * Emits only when zoom/latitude crosses the [TrailPointQuery.MAXIMUM_RADIUS_METERS] threshold,
     * keeping *Search This Area* controls reactive without recomposing on every pan tick.
     */
    val canSearchVisibleArea: Flow<Boolean> = cameraStateFlow
        .map { searchableAreaFor(it) != null }
        .distinctUntilChanged()

    /**
     * Emits only when zoom/latitude crosses [CommunityQueryPolicy.MAXIMUM_RADIUS_METERS], keeping
     * the Community *Search This Area* pill reactive without recomposing on every pan tick.
     */
    val canSearchCommunityArea: Flow<Boolean> = cameraStateFlow
        .map { CommunityQueryPolicy.searchArea(communityRegionFor(it)) != null }
        .distinctUntilChanged()

    fun update(state: MapCameraState) {
        hasReportedCamera = true
        cameraStateFlow.value = state
    }

    /**
     * Estimates the visible map search area around [MapCameraState.center] from the current zoom
     * level, returning `null` when zoomed out past [TrailPointQuery.MAXIMUM_RADIUS_METERS].
     */
    fun currentSearchableArea(): PlaceSearchArea? = searchableAreaFor(cameraStateFlow.value)

    /**
     * Estimates the visible [CommunityMapRegion] around [MapCameraState.center] from current zoom.
     */
    fun currentCommunityRegion(): CommunityMapRegion = communityRegionFor(cameraStateFlow.value)

    /**
     * Returns the latest settled [CommunityMapRegion], or `null` before the map has reported one.
     */
    fun currentCommunityRegionOrNull(): CommunityMapRegion? =
        if (hasReportedCamera) communityRegionFor(cameraStateFlow.value) else null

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

        fun searchableAreaFor(camera: MapCameraState): PlaceSearchArea? {
            val cosLat = cos(camera.center.latitude * PI / HALF_TURN_DEGREES).coerceAtLeast(MIN_COS_LAT)
            val tileMeters = EARTH_CIRCUMFERENCE_METERS * cosLat / 2.0.pow(camera.zoom)
            val radiusMeters = tileMeters * APPROX_HALF_VIEWPORT_TILES
            return if (radiusMeters in 1.0..TrailPointQuery.MAXIMUM_RADIUS_METERS) {
                PlaceSearchArea(center = camera.center, radiusMeters = radiusMeters)
            } else {
                null
            }
        }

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

        private const val MIN_SPAN_DEGREES = 0.0005
        private const val MAX_LAT_SPAN_DEGREES = 170.0
        private const val MAX_LON_SPAN_DEGREES = 360.0
    }
}
