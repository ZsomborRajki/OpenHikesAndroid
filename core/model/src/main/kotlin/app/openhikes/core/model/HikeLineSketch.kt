package app.openhikes.core.model

import kotlin.math.hypot

/**
 * A hike's line as its list row draws it: the walked runs of its map outline fitted into a unit
 * square (`[0, 1] x [0, 1]`, north up, y growing downwards), one run per walked piece, in order.
 *
 * Every row used to lead with the same hiking figure, so the only thing a row's mark said about a
 * hike was its color. The line is the one drawing no other hike has.
 *
 * ## Where it comes from
 *
 * The thinned outline the library already reads for the map ([LibraryLine.runs]), so a list never
 * decodes a route. That outline is already cut at every pause and GPX `<trkseg>` break it keeps,
 * and past its pause budget it leaves the shortest pieces out rather than joining across them, so
 * nothing drawn here bridges a [RouteBoundary]. Each run stays its own polyline: no gap is closed,
 * however narrow, because a paused leg is not trail.
 *
 * ## The fit
 *
 * [WalkShareRouteShape]'s, the one the share card draws a trail with: equirectangular around the
 * line's middle latitude, antimeridian-safe, the longer side spanning the square and the line
 * centered on the shorter. It is fitted once, so a row draws it at any size without projecting it
 * again.
 *
 * ## Simpler than the map's
 *
 * A row draws the line in a square a couple of dozen dp across, where every wiggle narrower than
 * the stroke thickens it into beads. So each run is thinned ([simplified]) to the points that stand
 * further than [TOLERANCE] from the segment through their kept neighbors: a switchback wider than
 * the stroke survives, and a path's weave under the trees does not.
 */
data class HikeLineSketch(val runs: List<List<WalkSharePoint>>) {
    /** Where the walk began, which the row marks with a dot. */
    val start: WalkSharePoint?
        get() = runs.firstOrNull()?.firstOrNull()

    companion object {
        /**
         * How far a point may stand from the segment that replaces it, in sides of the square:
         * about a quarter of the stroke a row draws the line with.
         */
        const val TOLERANCE = 0.02

        private const val MIN_RUN_POINTS = 2

        /**
         * Fits [outline] (a line cut at its pauses, one run per walked piece) into one unit square,
         * or returns `null` when no run holds two points and there is nothing to draw.
         */
        fun fit(outline: List<List<GeoCoordinate>>): HikeLineSketch? {
            val lines = outline.filter { it.size >= MIN_RUN_POINTS }
            if (lines.isEmpty()) return null
            val points = ArrayList<GeoCoordinate>(lines.sumOf { it.size })
            // The first point of every run after the first is the point its pause arrived at,
            // which is how [TrailRuns] names a pause.
            val pauseIndices = ArrayList<Int>(lines.size - 1)
            for ((index, line) in lines.withIndex()) {
                if (index > 0) pauseIndices.add(points.size)
                points.addAll(line)
            }
            val cut = TrailRuns(pointCount = points.size, pauseIndices = pauseIndices)
            val runs = WalkShareRouteShape.fit(trail = points, walked = emptyList(), runs = cut).trail
                .map { simplified(it) }
                .filter { it.size >= MIN_RUN_POINTS }
            return if (runs.isEmpty()) null else HikeLineSketch(runs)
        }

        /**
         * Fits a whole [route], such as the one a community listing carries: thinned first to the
         * outline the map draws ([LibraryLineOutline.runs]), which splits it at every pause and
         * GPX `<trkseg>` break and never joins across one, then fitted as [fit] does. Returns
         * `null` for a route with no line in it (none, a lone point, or nothing valid).
         */
        fun fitRoute(route: List<RouteCoordinate>): HikeLineSketch? = fit(LibraryLineOutline.runs(route))

        /**
         * [points] without those that stand within [tolerance] of the segment between their kept
         * neighbors, both ends always kept (Ramer–Douglas–Peucker).
         *
         * Measured against the segment rather than the infinite line through its ends: an
         * out-and-back turns round on the line through its two ends, and a loop's two ends are one
         * point with no line through it at all.
         */
        fun simplified(points: List<WalkSharePoint>, tolerance: Double = TOLERANCE): List<WalkSharePoint> {
            if (points.size <= MIN_RUN_POINTS) return points
            val isKept = BooleanArray(points.size)
            isKept[0] = true
            isKept[points.lastIndex] = true
            val spans = ArrayDeque<Pair<Int, Int>>()
            spans.addLast(0 to points.lastIndex)
            while (spans.isNotEmpty()) {
                val (first, last) = spans.removeLast()
                var farthest = first
                var largest = 0.0
                for (index in first + 1 until last) {
                    val distance = segmentDistance(points[index], points[first], points[last])
                    if (distance > largest) {
                        largest = distance
                        farthest = index
                    }
                }
                if (largest > tolerance) {
                    isKept[farthest] = true
                    spans.addLast(first to farthest)
                    spans.addLast(farthest to last)
                }
            }
            return points.filterIndexed { index, _ -> isKept[index] }
        }

        private fun segmentDistance(point: WalkSharePoint, start: WalkSharePoint, end: WalkSharePoint): Double {
            val across = end.x - start.x
            val down = end.y - start.y
            val lengthSquared = across * across + down * down
            val projection = (point.x - start.x) * across + (point.y - start.y) * down
            val along = if (lengthSquared > 0.0) (projection / lengthSquared).coerceIn(0.0, 1.0) else 0.0
            return hypot(point.x - (start.x + along * across), point.y - (start.y + along * down))
        }
    }
}
