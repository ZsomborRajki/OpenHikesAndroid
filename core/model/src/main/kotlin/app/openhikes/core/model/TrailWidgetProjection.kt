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
    val liveFixPoint: WalkSharePoint?,
    val start: WalkSharePoint,
    val end: WalkSharePoint,
    val directedRuns: DirectedTrailWidgetRuns?
)

data class DirectedTrailWidgetRuns(val behind: List<List<WalkSharePoint>>, val ahead: List<List<WalkSharePoint>>)

/**
 * The widget's line, on its own or on the exact Web Mercator camera used for the map behind it.
 * Both projections split pauses and the two directions of a walk at the same vertices.
 */
object TrailWidgetProjection {
    private const val MIN_COS_LAT = 0.15
    private const val MIN_BOUNDS_EXTENT = 1e-9
    private const val DEGREES_TO_RADIANS = PI / 180.0
    private const val HALF = 2.0

    /**
     * The camera for a placed widget. Even the first fix has a neighborhood. Include a matched
     * bend the simplified line left out, and keep the line alone beyond the map's polar limits.
     */
    fun mapView(
        polyline: List<GeoCoordinate>,
        liveFix: GeoCoordinate?,
        card: WalkShareSize,
        frame: WalkShareRect
    ): WalkShareMapView? {
        if (polyline.isEmpty() || frame.width <= 0.0 || frame.height <= 0.0) return null
        val points = if (liveFix == null) polyline else polyline + liveFix
        return LibraryFootprint.fromCoordinates(points)?.let { bounds ->
            WalkShareMapView.fitting(bounds, card, frame)
        }?.takeIf {
            it.zoom >= 0.0 && it.originY >= 0.0 && it.originY + card.height * it.scale <= 1.0
        }
    }

    /** Project onto the finished picture, including any downscaling for the launcher's bitmap limit. */
    fun onMap(
        view: WalkShareMapView,
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int>,
        liveFix: GeoCoordinate?,
        position: TrailWidgetPosition?,
        pixels: WalkShareSize
    ): ProjectedTrailGlyph? {
        if (polyline.isEmpty()) return null
        fun place(coordinate: GeoCoordinate): WalkSharePoint {
            val point = view.project(coordinate)
            return WalkSharePoint(point.x * pixels.width / view.card.width, point.y * pixels.height / view.card.height)
        }
        return glyph(polyline.map(::place), pauseIndices, liveFix?.let(::place), position)
    }

    fun project(
        polyline: List<GeoCoordinate>,
        pauseIndices: List<Int> = emptyList(),
        liveFix: GeoCoordinate? = null,
        widthPx: Double,
        heightPx: Double,
        insetPx: Double,
        insetTopPx: Double = insetPx,
        insetBottomPx: Double = insetPx,
        position: TrailWidgetPosition? = null
    ): ProjectedTrailGlyph? {
        val finitePolyline = if (widthPx > 0.0 && heightPx > 0.0) {
            polyline.filter { it.latitude.isFinite() && it.longitude.isFinite() }
        } else {
            emptyList()
        }
        if (finitePolyline.isEmpty()) return null

        val validPosition = position?.takeIf { it.distancesMeters.size == finitePolyline.size }
        val validFix = liveFix?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
        // A matched bend can lie outside the decimated bounds. Make room for it when it joins
        // the two stroke widths.
        val footprintPoints = if (validPosition != null) finitePolyline + listOfNotNull(validFix) else finitePolyline
        val flatten = flattenAround(LibraryFootprint.fromCoordinates(footprintPoints), finitePolyline.first())
        val rawPoints = footprintPoints.map(flatten)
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
        val availableWidth = max(widthPx - insetPx.coerceAtLeast(0.0) * HALF, 1.0)
        val top = insetTopPx.coerceAtLeast(0.0)
        val availableHeight = max(heightPx - top - insetBottomPx.coerceAtLeast(0.0), 1.0)
        val scale = min(availableWidth / boundsWidth, availableHeight / boundsHeight)
        // Center on actual drawn extent so standing-still identical points stay centered.
        val originX = (widthPx - actualWidth * scale) / HALF
        val originY = top + (availableHeight - actualHeight * scale) / HALF

        fun fit(point: WalkSharePoint): WalkSharePoint = WalkSharePoint(
            x = originX + (point.x - minX) * scale,
            y = originY + (point.y - minY) * scale
        )

        val fittedPoints = rawPoints.subList(0, finitePolyline.size).map(::fit)
        val validPauseIndices = if (finitePolyline.size == polyline.size) pauseIndices else emptyList()
        return glyph(fittedPoints, validPauseIndices, validFix?.let { fit(flatten(it)) }, validPosition)
    }

    private fun glyph(
        fittedPoints: List<WalkSharePoint>,
        pauseIndices: List<Int>,
        liveFixPoint: WalkSharePoint?,
        position: TrailWidgetPosition?
    ): ProjectedTrailGlyph {
        val runs = TrailRuns(pointCount = fittedPoints.size, pauseIndices = pauseIndices)
        val walkedRuns = runs.walkedRuns.map { range -> fittedPoints.subList(range.first, range.last + 1) }
        val pausedStretches = runs.pausedStretches.map { range -> fittedPoints.subList(range.first, range.last + 1) }
        val validPosition = position?.takeIf { it.distancesMeters.size == fittedPoints.size }

        return ProjectedTrailGlyph(
            walkedRuns = walkedRuns,
            pausedStretches = pausedStretches,
            liveFixPoint = liveFixPoint,
            start = fittedPoints.first(),
            end = fittedPoints.last(),
            directedRuns = splitRuns(fittedPoints, runs.walkedRuns, validPosition, liveFixPoint)
        )
    }

    private fun flattenAround(
        footprint: LibraryFootprint?,
        fallback: GeoCoordinate
    ): (GeoCoordinate) -> WalkSharePoint {
        val centerLat = footprint?.let { (it.southLat + it.northLat) / HALF } ?: fallback.latitude
        val centerLon = footprint?.let { it.westLon + it.lonSpan / HALF } ?: fallback.longitude
        val cosLat = max(cos(centerLat * DEGREES_TO_RADIANS), MIN_COS_LAT)
        return { coordinate ->
            val unwrappedLon = centerLon + RouteGeometry.normalizedLongitudeDelta(coordinate.longitude - centerLon)
            WalkSharePoint(x = unwrappedLon * cosLat, y = -coordinate.latitude)
        }
    }

    /**
     * The position chooses the original pass. On a retained leg the matched dot refines the
     * decimated line and joins both widths. A pause crossed by decimation still stays a gap:
     * if it consumed the leg that held the match, there is nothing at the cut to join.
     */
    private fun splitRuns(
        points: List<WalkSharePoint>,
        runs: List<IntRange>,
        position: TrailWidgetPosition?,
        dot: WalkSharePoint?
    ): DirectedTrailWidgetRuns? {
        if (position == null || dot == null) return null
        val next = position.distancesMeters.indexOfFirst { it >= position.distanceMeters }
        val atVertex = position.distancesMeters[next] == position.distanceMeters
        val before = mutableListOf<List<WalkSharePoint>>()
        val after = mutableListOf<List<WalkSharePoint>>()
        for (run in runs) {
            when {
                run.last < next || atVertex && run.last == next -> before += points.subList(run.first, run.last + 1)
                run.first >= next -> after += points.subList(run.first, run.last + 1)
                atVertex -> {
                    before += points.subList(run.first, next + 1)
                    after += points.subList(next, run.last + 1)
                }
                else -> {
                    before += points.subList(run.first, next) + dot
                    after += listOf(dot) + points.subList(next, run.last + 1)
                }
            }
        }
        return when (position.direction) {
            TrailWalkDirection.TOWARDS_START -> DirectedTrailWidgetRuns(behind = after, ahead = before)
            TrailWalkDirection.TOWARDS_END -> DirectedTrailWidgetRuns(behind = before, ahead = after)
        }
    }
}
