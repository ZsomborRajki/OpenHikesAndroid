package app.openhikes.core.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Pure Kotlin geographic snapshot of the unobstructed map viewport, computed by the map renderer's
 * projection without leaking MapLibre SDK types to feature modules.
 *
 * [center] is the geographic coordinate at the center of the unobstructed map area. [bounds] is
 * the axis-aligned geographic box enclosing the projected unobstructed area (with `westLon >
 * eastLon` when crossing the antimeridian), while [latitudeDelta] and [longitudeDelta] hold the
 * unwrapped angular spans in degrees.
 */
@Immutable
data class MapVisibleRegion(
    val center: GeoCoordinate,
    val bounds: GeoBoundingBox,
    val latitudeDelta: Double,
    val longitudeDelta: Double
)

private const val FULL_TURN_DEGREES = 360.0
private const val HALF_TURN_DEGREES = 180.0
private const val MAX_MERCATOR_LATITUDE = 85.05112878
private const val WORLD_TILE_SIZE_DP = 512.0
private const val PERSPECTIVE_FOCAL_RATIO = 1.5
private const val HORIZON_EPSILON_RATIO = 1e-3

/**
 * Projects the unobstructed rectangle of a map viewport of size [viewportWidth] × [viewportHeight]
 * inset by [usablePadding] into a [MapVisibleRegion] using [screenToCoordinate].
 *
 * Samples the center, the four edge midpoints, and the four corners so rotated and tilted views
 * enclose their full footprint and antimeridian-crossing or wide (> 180°) viewports unwrap
 * longitudes without wrapping the wrong way. Returns `null` when the viewport or unobstructed area
 * is collapsed or any projected point is unavailable.
 */
fun projectVisibleRegion(
    viewportWidth: Dp,
    viewportHeight: Dp,
    usablePadding: PaddingValues,
    layoutDirection: LayoutDirection,
    screenToCoordinate: (DpOffset) -> GeoCoordinate?
): MapVisibleRegion? = unobstructedRect(viewportWidth, viewportHeight, usablePadding, layoutDirection)
    ?.let { sampleVisibleRect(it, screenToCoordinate) }
    ?.let(::visibleRegionFromSamples)

private data class ScreenRectDp(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp)

private data class VisibleSamples(
    val center: GeoCoordinate,
    val leftMid: GeoCoordinate,
    val rightMid: GeoCoordinate,
    val topMid: GeoCoordinate,
    val bottomMid: GeoCoordinate,
    val topLeft: GeoCoordinate,
    val topRight: GeoCoordinate,
    val bottomLeft: GeoCoordinate,
    val bottomRight: GeoCoordinate
) {
    val all: List<GeoCoordinate>
        get() = listOf(center, leftMid, rightMid, topMid, bottomMid, topLeft, topRight, bottomLeft, bottomRight)
}

private fun unobstructedRect(
    viewportWidth: Dp,
    viewportHeight: Dp,
    usablePadding: PaddingValues,
    layoutDirection: LayoutDirection
): ScreenRectDp? {
    val hasValidSize = viewportWidth.isPositiveFinite() && viewportHeight.isPositiveFinite()
    if (!hasValidSize) return null
    val start = usablePadding.calculateStartPadding(layoutDirection).coerceAtLeast(0.dp)
    val end = usablePadding.calculateEndPadding(layoutDirection).coerceAtLeast(0.dp)
    val left = if (layoutDirection == LayoutDirection.Ltr) start else end
    val right = viewportWidth - if (layoutDirection == LayoutDirection.Ltr) end else start
    val top = usablePadding.calculateTopPadding().coerceAtLeast(0.dp)
    val bottom = viewportHeight - usablePadding.calculateBottomPadding().coerceAtLeast(0.dp)
    return if (right > left && bottom > top) ScreenRectDp(left, top, right, bottom) else null
}

private fun sampleVisibleRect(rect: ScreenRectDp, screenToCoordinate: (DpOffset) -> GeoCoordinate?): VisibleSamples? {
    val midX = (rect.left + rect.right) / 2f
    val midY = (rect.top + rect.bottom) / 2f
    val offsets = listOf(
        DpOffset(midX, midY),
        DpOffset(rect.left, midY),
        DpOffset(rect.right, midY),
        DpOffset(midX, rect.top),
        DpOffset(midX, rect.bottom),
        DpOffset(rect.left, rect.top),
        DpOffset(rect.right, rect.top),
        DpOffset(rect.left, rect.bottom),
        DpOffset(rect.right, rect.bottom)
    )
    val points = offsets.map { offset ->
        screenToCoordinate(offset)?.takeIf(GeoCoordinate::isFinite) ?: return null
    }
    return VisibleSamples(
        center = points[0],
        leftMid = points[1],
        rightMid = points[2],
        topMid = points[3],
        bottomMid = points[4],
        topLeft = points[5],
        topRight = points[6],
        bottomLeft = points[7],
        bottomRight = points[8]
    )
}

private fun visibleRegionFromSamples(samples: VisibleSamples): MapVisibleRegion? {
    val latitudes = samples.all.map { it.latitude }
    val southLat = latitudes.min().coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
    val northLat = latitudes.max().coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
    val latDelta = northLat - southLat

    val centerLon = samples.center.longitude
    val leftMidLon = unwrapNear(samples.leftMid.longitude, centerLon)
    val rightMidLon = unwrapNear(samples.rightMid.longitude, centerLon)
    val longitudes = doubleArrayOf(
        centerLon,
        leftMidLon,
        rightMidLon,
        unwrapNear(samples.topMid.longitude, centerLon),
        unwrapNear(samples.bottomMid.longitude, centerLon),
        unwrapNear(samples.topLeft.longitude, leftMidLon),
        unwrapNear(samples.bottomLeft.longitude, leftMidLon),
        unwrapNear(samples.topRight.longitude, rightMidLon),
        unwrapNear(samples.bottomRight.longitude, rightMidLon)
    )
    val minLon = longitudes.min()
    val maxLon = longitudes.max()
    val lonDelta = (maxLon - minLon).coerceAtMost(FULL_TURN_DEGREES)

    val validSpan = latDelta.isFinite() && latDelta > 0.0 && lonDelta.isFinite() && lonDelta > 0.0
    if (!validSpan) return null

    val (westLon, eastLon) = if (lonDelta >= FULL_TURN_DEGREES) {
        -HALF_TURN_DEGREES to HALF_TURN_DEGREES
    } else {
        RouteGeometry.normalizedLongitude(minLon) to RouteGeometry.normalizedLongitude(maxLon)
    }

    return MapVisibleRegion(
        center = GeoCoordinate(
            latitude = samples.center.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE),
            longitude = RouteGeometry.normalizedLongitude(centerLon)
        ),
        bounds = GeoBoundingBox(
            southLat = southLat,
            westLon = westLon,
            northLat = northLat,
            eastLon = eastLon
        ),
        latitudeDelta = latDelta,
        longitudeDelta = lonDelta
    )
}

/**
 * Pure Kotlin Web Mercator + bearing + pitch projection of a [MapCameraState] over a viewport of
 * size [viewportWidth] × [viewportHeight] inset by [usablePadding]. Used by fake renderers and
 * unit tests to mirror MapLibre's projection without native GL.
 */
fun projectCameraVisibleRegion(
    camera: MapCameraState,
    viewportWidth: Dp,
    viewportHeight: Dp,
    usablePadding: PaddingValues,
    layoutDirection: LayoutDirection
): MapVisibleRegion? = projectVisibleRegion(
    viewportWidth = viewportWidth,
    viewportHeight = viewportHeight,
    usablePadding = usablePadding,
    layoutDirection = layoutDirection,
    screenToCoordinate = { screenPoint ->
        projectCameraScreenPoint(
            camera = camera,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            screenPoint = screenPoint
        )
    }
)

/**
 * Projects a single [screenPoint] in dp inside a [viewportWidth] × [viewportHeight] viewport onto
 * WGS-84 coordinates for [camera] using a 512 dp Web Mercator world with clockwise [MapCameraState.bearing]
 * and perspective [MapCameraState.pitch]. Returns `null` if the ray misses the ground plane.
 */
internal fun projectCameraScreenPoint(
    camera: MapCameraState,
    viewportWidth: Dp,
    viewportHeight: Dp,
    screenPoint: DpOffset
): GeoCoordinate? {
    if (!viewportWidth.isPositiveFinite() || !viewportHeight.isPositiveFinite()) return null
    val width = viewportWidth.value.toDouble()
    val height = viewportHeight.value.toDouble()

    val dx = screenPoint.x.value.toDouble() - width / 2.0
    val dy = screenPoint.y.value.toDouble() - height / 2.0
    val pitchRad = Math.toRadians(camera.pitch.coerceIn(0.0, MAX_PITCH_DEGREES))
    val cosPitch = cos(pitchRad)
    val focal = height * PERSPECTIVE_FOCAL_RATIO
    val denom = focal * cosPitch + dy * sin(pitchRad)
    return if (denom <= focal * HORIZON_EPSILON_RATIO) {
        null
    } else {
        val groundX = dx * (focal * cosPitch) / denom
        val groundY = dy * focal / denom
        val bearingRad = Math.toRadians(camera.bearing)
        val cosB = cos(bearingRad)
        val sinB = sin(bearingRad)
        val eastDp = groundX * cosB - groundY * sinB
        val southDp = groundX * sinB + groundY * cosB

        val worldDp = WORLD_TILE_SIZE_DP * 2.0.pow(camera.zoom)
        val clampedCenterLat = camera.center.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
        val centerMercX = (camera.center.longitude + HALF_TURN_DEGREES) / FULL_TURN_DEGREES
        val latRad = Math.toRadians(clampedCenterLat)
        val centerMercY = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0

        val mercX = centerMercX + eastDp / worldDp
        val mercY = (centerMercY + southDp / worldDp).coerceIn(0.0, 1.0)
        val lon = RouteGeometry.normalizedLongitude(mercX * FULL_TURN_DEGREES - HALF_TURN_DEGREES)
        val lat = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * mercY))))
            .coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
        GeoCoordinate(latitude = lat, longitude = lon)
    }
}

private const val MAX_PITCH_DEGREES = 85.0

private fun unwrapNear(longitude: Double, reference: Double): Double =
    reference + RouteGeometry.normalizedLongitudeDelta(longitude - reference)

private fun Dp.isPositiveFinite(): Boolean = value.isFinite() && value > 0f

private fun GeoCoordinate.isFinite(): Boolean = latitude.isFinite() && longitude.isFinite()
