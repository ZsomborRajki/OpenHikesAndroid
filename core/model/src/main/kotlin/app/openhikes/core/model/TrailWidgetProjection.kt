package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 2D canvas coordinates for a widget trail glyph split into walked runs, paused dotted stretches,
 * and an optional live position dot.
 */
data class ProjectedTrailGlyph(
    val walkedRuns: List<List<WalkSharePoint>>,
    val pausedStretches: List<List<WalkSharePoint>>,
    val liveFixPoint: WalkSharePoint?
)

/**
 * Antimeridian-safe equirectangular projection fitting a widget polyline and optional live fix
 * cleanly into a pixel canvas with padding.
 */
object TrailWidgetProjection {
    private const val MIN_COS_LAT = 0.15
    private const val MIN_BOUNDS_EXTENT = 1e-9
    private const val DEGREES_TO_RADIANS = PI / 180.0
    private const val HALF = 2.0

    fun project(
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int> = emptyList(),
        liveFix: GeoCoordinate? = null,
        widthPx: Double,
        heightPx: Double,
        insetPx: Double
    ): ProjectedTrailGlyph? {
        val finitePolyline = if (widthPx > 0.0 && heightPx > 0.0) {
            polyline.filter { it.latitude.isFinite() && it.longitude.isFinite() }
        } else {
            emptyList()
        }
        if (finitePolyline.isEmpty()) return null

        val footprint = LibraryFootprint.fromCoordinates(finitePolyline)
        val centerLat = if (footprint != null) {
            (footprint.southLat + footprint.northLat) / HALF
        } else {
            finitePolyline.first().latitude
        }
        val cosLat = max(cos(centerLat * DEGREES_TO_RADIANS), MIN_COS_LAT)
        val centerLon = if (footprint != null) {
            footprint.westLon + footprint.lonSpan / HALF
        } else {
            finitePolyline.first().longitude
        }

        fun flatten(coordinate: GeoCoordinate): WalkSharePoint {
            val unwrappedLon = centerLon + RouteGeometry.normalizedLongitudeDelta(coordinate.longitude - centerLon)
            return WalkSharePoint(x = unwrappedLon * cosLat, y = -coordinate.latitude)
        }

        val rawPoints = finitePolyline.map(::flatten)
        var minX = rawPoints[0].x
        var maxX = rawPoints[0].x
        var minY = rawPoints[0].y
        var maxY = rawPoints[0].y
        for (point in rawPoints) {
            minX = min(minX, point.x)
            maxX = max(maxX, point.x)
            minY = min(minY, point.y)
            maxY = max(maxY, point.y)
        }

        val actualWidth = maxX - minX
        val actualHeight = maxY - minY
        val boundsWidth = max(actualWidth, MIN_BOUNDS_EXTENT)
        val boundsHeight = max(actualHeight, MIN_BOUNDS_EXTENT)
        val safeInset = insetPx.coerceAtLeast(0.0)
        val availableWidth = max(widthPx - safeInset * HALF, 1.0)
        val availableHeight = max(heightPx - safeInset * HALF, 1.0)
        val scale = min(availableWidth / boundsWidth, availableHeight / boundsHeight)
        // Center on actual drawn extent so standing-still identical points stay centered.
        val originX = (widthPx - actualWidth * scale) / HALF
        val originY = (heightPx - actualHeight * scale) / HALF

        fun fit(point: WalkSharePoint): WalkSharePoint = WalkSharePoint(
            x = originX + (point.x - minX) * scale,
            y = originY + (point.y - minY) * scale
        )

        val fittedPoints = rawPoints.map(::fit)
        val validPauseIndices = if (finitePolyline.size == polyline.size) pauseIndices else emptyList()
        val runs = TrailRuns(pointCount = fittedPoints.size, pauseIndices = validPauseIndices)
        val walkedRuns = runs.walkedRuns.map { range -> fittedPoints.subList(range.first, range.last + 1) }
        val pausedStretches = runs.pausedStretches.map { range -> fittedPoints.subList(range.first, range.last + 1) }
        val liveFixPoint = liveFix
            ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
            ?.let { fit(flatten(it)) }

        return ProjectedTrailGlyph(
            walkedRuns = walkedRuns,
            pausedStretches = pausedStretches,
            liveFixPoint = liveFixPoint
        )
    }
}
