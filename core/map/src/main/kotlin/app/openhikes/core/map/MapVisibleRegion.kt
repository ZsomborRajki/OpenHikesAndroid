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
import kotlin.math.abs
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
 * A flat, north-up Mercator map narrower than half a world needs only two opposite corners
 * and the center. Pass [flatNorthUpZoom] only for that orientation. In every other case, sample
 * the unobstructed rectangle along its edges and middle lines, unwrapping longitudes from
 * one sample to the next, so rotated and tilted views enclose their full footprint, antimeridian
 * crossings stay narrow, and a view wide enough to show several world copies reads as the whole
 * world rather than folding onto one copy. Returns `null` when the viewport or unobstructed area
 * is collapsed or any projected point is unavailable.
 */
fun projectVisibleRegion(
    viewportWidth: Dp,
    viewportHeight: Dp,
    usablePadding: PaddingValues,
    layoutDirection: LayoutDirection,
    flatNorthUpZoom: Double? = null,
    screenToCoordinate: (DpOffset) -> GeoCoordinate?
): MapVisibleRegion? {
    val rect = unobstructedRect(viewportWidth, viewportHeight, usablePadding, layoutDirection) ?: return null
    val width = (rect.right - rect.left).value
    return if (flatNorthUpZoom != null && width < WORLD_TILE_SIZE_DP * 2.0.pow(flatNorthUpZoom - 1)) {
        rect.flatRegion(screenToCoordinate)
    } else {
        sampleVisibleRect(rect, screenToCoordinate)?.let(::visibleRegionFromSamples)
    }
}

private data class ScreenRectDp(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp)

private fun ScreenRectDp.flatRegion(screenToCoordinate: (DpOffset) -> GeoCoordinate?): MapVisibleRegion? {
    fun point(x: Dp, y: Dp) = screenToCoordinate(DpOffset(x, y))?.takeIf(GeoCoordinate::isFinite)
    val northwest = point(left, top)
    val southeast = point(right, bottom)
    val center = point(left + (right - left) / 2, top + (bottom - top) / 2)
    val complete = northwest != null && southeast != null && center != null
    if (!complete || northwest.latitude < southeast.latitude) return null
    val west = RouteGeometry.normalizedLongitude(northwest.longitude)
    val east = RouteGeometry.normalizedLongitude(southeast.longitude)
    return visibleRegion(
        center = center,
        bounds = GeoBoundingBox(
            southLat = southeast.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE),
            westLon = west,
            northLat = northwest.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE),
            eastLon = east
        ),
        longitudeDelta = RouteGeometry.normalizedLongitudeDelta(east - west)
    )
}

/**
 * The part of a [viewportHeight]-tall map that *Search This Area* counts as showing: the viewport
 * less [viewportPadding], and less the bottom sheet from where it measurably begins ([sheetTop],
 * dp from the map's top, or `null` with no sheet over the map). Camera framing counts an expanded
 * sheet as half height, so [cameraFocusPadding] stands in for the sheet only when none is measured.
 */
fun visibleSearchPadding(
    viewportPadding: PaddingValues,
    cameraFocusPadding: PaddingValues,
    layoutDirection: LayoutDirection,
    viewportHeight: Dp,
    sheetTop: Dp?
): PaddingValues {
    val viewportBottom = viewportPadding.calculateBottomPadding()
    val bottom = if (sheetTop != null && sheetTop.value.isFinite()) {
        maxOf(viewportBottom, viewportHeight - sheetTop)
    } else {
        viewportBottom + cameraFocusPadding.calculateBottomPadding()
    }
    return PaddingValues(
        start = viewportPadding.calculateStartPadding(layoutDirection) +
            cameraFocusPadding.calculateStartPadding(layoutDirection),
        top = viewportPadding.calculateTopPadding() + cameraFocusPadding.calculateTopPadding(),
        end = viewportPadding.calculateEndPadding(layoutDirection) +
            cameraFocusPadding.calculateEndPadding(layoutDirection),
        bottom = bottom.coerceAtLeast(0.dp)
    )
}

private data class VisibleSamples(
    /** Rows top to bottom, each sampled left to right; the middle row's middle is the center. */
    val rows: List<List<GeoCoordinate>>,
    /** Columns left to right, each sampled top to bottom; they cross the rows at their ends and middle. */
    val columns: List<List<GeoCoordinate>>
) {
    val center: GeoCoordinate
        get() = rows[1][SAMPLES_PER_LINE / 2]
}

/**
 * Points sampled along each row and column. Longitudes are unwrapped from one sample to the next,
 * so a line is read right while it spans less than half a turn per step; a step of a quarter turn
 * or more is taken as the view showing the whole world (several world copies side by side).
 */
private const val SAMPLES_PER_LINE = 9
private const val MAX_RESOLVED_STEP_DEGREES = 90.0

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
    val last = SAMPLES_PER_LINE - 1
    val xs = List(SAMPLES_PER_LINE) { i -> rect.left + (rect.right - rect.left) * (i.toFloat() / last) }
    val ys = List(SAMPLES_PER_LINE) { i -> rect.top + (rect.bottom - rect.top) * (i.toFloat() / last) }
    val lineIndexes = listOf(0, last / 2, last)
    val projected = HashMap<Pair<Int, Int>, GeoCoordinate>()
    fun at(column: Int, row: Int): GeoCoordinate? = projected[column to row]
        ?: screenToCoordinate(DpOffset(xs[column], ys[row]))
            ?.takeIf(GeoCoordinate::isFinite)
            ?.also { projected[column to row] = it }
    val rows = lineIndexes.map { row -> List(SAMPLES_PER_LINE) { column -> at(column, row) } }
    val columns = lineIndexes.map { column -> List(SAMPLES_PER_LINE) { row -> at(column, row) } }
    val complete = (rows + columns).all { line -> line.all { it != null } }
    return if (complete) {
        VisibleSamples(rows = rows.map { it.filterNotNull() }, columns = columns.map { it.filterNotNull() })
    } else {
        null
    }
}

/**
 * Unwraps [line]'s longitudes outward from its middle sample, which is taken as [middleLongitude],
 * or returns `null` when two neighbors are too far apart to tell which world copy follows.
 */
private fun unwrapLine(line: List<GeoCoordinate>, middleLongitude: Double): DoubleArray? {
    val middle = line.size / 2
    val unwrapped = DoubleArray(line.size)
    unwrapped[middle] = middleLongitude
    for (direction in intArrayOf(-1, 1)) {
        var index = middle + direction
        while (index in line.indices) {
            val previous = unwrapped[index - direction]
            val step = RouteGeometry.normalizedLongitudeDelta(line[index].longitude - previous)
            if (abs(step) >= MAX_RESOLVED_STEP_DEGREES) return null
            unwrapped[index] = previous + step
            index += direction
        }
    }
    return unwrapped
}

private fun unwrappedLongitudes(samples: VisibleSamples): List<Double>? {
    val centerLon = samples.center.longitude
    val (middleColumn, middleRow) = unwrapLines(
        lines = listOf(samples.columns[1], samples.rows[1]),
        middles = listOf(centerLon, centerLon)
    ) ?: return null
    val last = SAMPLES_PER_LINE - 1
    val middles = listOf(middleColumn[0], centerLon, middleColumn[last], middleRow[0], centerLon, middleRow[last])
    return unwrapLines(samples.rows + samples.columns, middles)?.flatMap(DoubleArray::asList)
}

private fun unwrapLines(lines: List<List<GeoCoordinate>>, middles: List<Double>): List<DoubleArray>? {
    val unwrapped = lines.zip(middles) { line, middle -> unwrapLine(line, middle) }
    return if (unwrapped.all { it != null }) unwrapped.filterNotNull() else null
}

private fun visibleRegionFromSamples(samples: VisibleSamples): MapVisibleRegion? {
    val latitudes = (samples.rows + samples.columns).flatten().map { it.latitude }
    val southLat = latitudes.min().coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
    val northLat = latitudes.max().coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
    val longitudes = unwrappedLongitudes(samples)
    val lonDelta = if (longitudes == null) {
        FULL_TURN_DEGREES
    } else {
        (longitudes.max() - longitudes.min()).coerceAtMost(FULL_TURN_DEGREES)
    }

    val (westLon, eastLon) = if (longitudes == null || lonDelta >= FULL_TURN_DEGREES) {
        -HALF_TURN_DEGREES to HALF_TURN_DEGREES
    } else {
        RouteGeometry.normalizedLongitude(longitudes.min()) to RouteGeometry.normalizedLongitude(longitudes.max())
    }

    return visibleRegion(
        center = samples.center,
        bounds = GeoBoundingBox(southLat = southLat, westLon = westLon, northLat = northLat, eastLon = eastLon),
        longitudeDelta = lonDelta
    )
}

private fun visibleRegion(center: GeoCoordinate, bounds: GeoBoundingBox, longitudeDelta: Double): MapVisibleRegion? {
    val latitudeDelta = bounds.northLat - bounds.southLat
    val validSpan = latitudeDelta.isFinite() && latitudeDelta > 0.0 && longitudeDelta.isFinite() && longitudeDelta > 0.0
    if (!validSpan) return null
    return MapVisibleRegion(
        center = GeoCoordinate(
            latitude = center.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE),
            longitude = RouteGeometry.normalizedLongitude(center.longitude)
        ),
        bounds = bounds,
        latitudeDelta = latitudeDelta,
        longitudeDelta = longitudeDelta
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
    flatNorthUpZoom = camera.zoom.takeIf { camera.bearing == 0.0 && camera.pitch == 0.0 },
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

private fun Dp.isPositiveFinite(): Boolean = value.isFinite() && value > 0f

private fun GeoCoordinate.isFinite(): Boolean = latitude.isFinite() && longitude.isFinite()
