package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val SHIFT_30 = 30
private const val SHIFT_27 = 27
private const val SHIFT_31 = 31
private const val MUL_1: ULong = 0xBF58_476D_1CE4_E5B9uL
private const val MUL_2: ULong = 0x94D0_49BB_1331_11EBuL
private const val EDGE_INSET_FRACTION = 0.08f
private const val MAX_BEND_RADIANS = 0.65
private const val SLIDE_REACH_PX = 48f
private const val MIN_STEP_PX = 4f
private const val HALF = 2f
private const val FULL_TURN_RADIANS = 2.0 * PI
private const val MIN_CLOSED_POINTS = 3

/**
 * Pure-JVM contour elevation figure placement matching iOS `VectorTileContourFigures.swift`:
 * chessboard tile selection (`(x + y) % 2 == 0`), deterministic SplitMix64 mark scattering,
 * index-line preference, closed-loop unwrapping, and left-to-right smooth path extraction.
 */
object ReliefContourFigures {
    const val INDEX_ZOOM = 13
    const val EVERY_LINE_ZOOM = 16
    const val COORDINATE_BITS = 29
    const val SHARE_BITS = 24
    const val MARK_SHARE = 0.5f
    const val INDEX_LEAD_PX = 32f
    const val FARTHEST_PX = 128f
    const val MOST_TRIED = 8
    const val BASE_TILE_PX = 256f

    data class Scatter(val across: Double, val down: Double)

    data class NearestResult(val along: Float, val away: Float)

    data class PlacedFigure(val text: String, val points: List<ReliefContours.Point>, val isIndex: Boolean)

    /**
     * Chessboard predicate: every other tile carries at most one contour figure so neighboring
     * tiles never crowd labels together.
     */
    fun isMarked(tile: TileAddress): Boolean = (tile.x + tile.y) % 2 == 0

    /**
     * Packs `(z, x, y)` into one 64-bit unsigned seed identical to iOS `VectorTileContourFigures.seed`.
     */
    fun seed(tile: TileAddress): ULong {
        val zPart = tile.z.toULong() shl (2 * COORDINATE_BITS)
        val xPart = tile.x.toULong() shl COORDINATE_BITS
        val yPart = tile.y.toULong()
        return zPart or xPart or yPart
    }

    /**
     * SplitMix64 finalizer identical to iOS `VectorTileContourFigures.stirred`.
     */
    fun stirred(bits: ULong): ULong {
        var value = bits
        value = (value xor (value shr SHIFT_30)) * MUL_1
        value = (value xor (value shr SHIFT_27)) * MUL_2
        return value xor (value shr SHIFT_31)
    }

    /**
     * Deterministic `[0, 1)` scatter fractions derived purely from [tile].
     */
    fun scatter(tile: TileAddress): Scatter {
        val bits = stirred(seed(tile))
        val whole = 1uL shl SHARE_BITS
        val mask = whole - 1uL
        val wholeDouble = whole.toDouble()
        return Scatter(
            across = (bits and mask).toDouble() / wholeDouble,
            down = ((bits shr SHARE_BITS) and mask).toDouble() / wholeDouble
        )
    }

    /**
     * Target placement mark inside a square tile of [tileSidePx] pixels, or `null` when unmarked.
     */
    fun mark(tile: TileAddress, tileSidePx: Float = BASE_TILE_PX): ReliefContours.Point? {
        if (!isMarked(tile)) return null
        val offset = scatter(tile)
        val inset = (1f - MARK_SHARE) / HALF
        return ReliefContours.Point(
            x = tileSidePx * (inset + MARK_SHARE * offset.across.toFloat()),
            y = tileSidePx * (inset + MARK_SHARE * offset.down.toFloat())
        )
    }

    /**
     * Formats [heightMeters] as a plain rounded whole number in [unit] without thousands separators.
     */
    fun figure(heightMeters: Double, unit: ReliefContours.Unit = ReliefContours.Unit.METERS): String =
        (heightMeters / unit.meters).roundToInt().toString()

    /**
     * Finds the closest point along polyline [points] to [mark], returning arc length and distance.
     */
    fun nearest(mark: ReliefContours.Point, points: List<ReliefContours.Point>): NearestResult? {
        var best: NearestResult? = null
        var covered = 0f
        for (i in 0 until points.lastIndex) {
            val from = points[i]
            val to = points[i + 1]
            val dx = to.x - from.x
            val dy = to.y - from.y
            val length = hypot(dx, dy)
            if (length > 0f) {
                val share = (((mark.x - from.x) * dx + (mark.y - from.y) * dy) / (length * length)).coerceIn(0f, 1f)
                val away = hypot(from.x + dx * share - mark.x, from.y + dy * share - mark.y)
                if (best == null || away < best.away) {
                    best = NearestResult(along = covered + share * length, away = away)
                }
            }
            covered += length
        }
        return best
    }

    /**
     * Reopens a closed contour ring opposite [along] so a label centered near the original seam
     * has continuous path length on both sides.
     */
    fun opened(points: List<ReliefContours.Point>, along: Float): Pair<List<ReliefContours.Point>, Float> {
        val distances = if (points.size >= MIN_CLOSED_POINTS) cumulativeDistances(points) else null
        val totalLength = distances?.lastOrNull() ?: 0f
        return if (distances == null || totalLength <= 0f) {
            points to along
        } else {
            val ringCount = points.size - 1
            val far = (along + totalLength / HALF) % totalLength
            val startIndex = (0 until ringCount).firstOrNull { distances[it] >= far } ?: 0
            val rotated = ArrayList<ReliefContours.Point>(points.size)
            for (i in 0 until ringCount) {
                rotated.add(points[(startIndex + i) % ringCount])
            }
            rotated.add(rotated.first())
            val moved = ((along - distances[startIndex]) % totalLength + totalLength) % totalLength
            rotated to moved
        }
    }

    /**
     * A 512 dp MapLibre tile covers four 256 px Carto tiles at the next zoom. The checkerboard
     * marks the northwest and southeast quarters of *every* source tile. Trace and project the
     * original contours once so both figures follow the same lines as the map.
     */
    fun selectPlacements(
        tile: TileAddress,
        heights: ReliefHeights,
        runs: List<ReliefContours.Run>,
        unit: ReliefContours.Unit,
        tileSidePx: Float,
        labelLengthPx: Float
    ): List<PlacedFigure> {
        val styleZoom = tile.z + CARTO_ZOOM_OFFSET
        val eligible = runs.filter { it.isIndex || styleZoom >= EVERY_LINE_ZOOM }
        if (styleZoom < INDEX_ZOOM || eligible.isEmpty()) return emptyList()
        val mapped = projectRuns(eligible, heights, tileSidePx)
        val side = tileSidePx / HALF
        return (0..1).mapNotNull { diagonal ->
            val child = TileAddress(styleZoom, tile.x * 2 + diagonal, tile.y * 2 + diagonal)
            val local = checkNotNull(mark(child, side))
            val origin = diagonal * side
            val target = ReliefContours.Point(local.x + origin, local.y + origin)
            findBestPlacedFigure(eligible, mapped, LabelSquare(target, origin, side), unit, labelLengthPx)
        }
    }
}

private data class ContourFigureCandidate(val runIndex: Int, val along: Float, val rank: Float)

private class LabelSquare(val mark: ReliefContours.Point, origin: Float, side: Float) {
    val scale = side / ReliefContourFigures.BASE_TILE_PX
    private val inset = side * EDGE_INSET_FRACTION
    private val min = origin + inset
    private val max = origin + side - inset

    /**
     * Try half-label steps either side of the mark, up to the Swift renderer's 48 px reach. Prefer a span
     * within 60° of horizontal. On a near-vertical slope keep the closest usable span even if
     * it is steep. Each attempt stays on the same elevation and inside this quarter of the tile.
     */
    fun readableSpan(points: List<ReliefContours.Point>, along: Float, length: Float): List<ReliefContours.Point>? {
        val distances = cumulativeDistances(points)
        val step = maxOf(length / HALF, MIN_STEP_PX * scale)
        val steps = (SLIDE_REACH_PX * scale / step).toInt()
        var fallback: List<ReliefContours.Point>? = null
        for (attempt in 0..steps * 2) {
            val offset = if (attempt % 2 == 0) -(attempt / 2) else (attempt + 1) / 2
            val span = extractLabelSpan(points, distances, along + offset * step, length)
            if (span == null || !isInsideTile(span, min, max) || !isSmoothEnough(span)) continue
            val oriented = orientLeftToRight(span)
            if (oriented.last().x - oriented.first().x >= length / HALF) return oriented
            if (fallback == null) fallback = oriented
        }
        return fallback
    }
}

private fun projectRuns(
    eligible: List<ReliefContours.Run>,
    heights: ReliefHeights,
    tileSidePx: Float
): List<List<ReliefContours.Point>> {
    val pixelScale = tileSidePx / heights.side.toFloat()
    val shift = (ReliefHeights.Frame.MIDDLE.toFloat() - heights.margin.toFloat()) * pixelScale
    return eligible.map { run ->
        val pts = run.points.map { p ->
            ReliefContours.Point(x = p.x * pixelScale + shift, y = p.y * pixelScale + shift)
        }
        if (run.isClosed && pts.size >= 2) pts + pts.first() else pts
    }
}

private fun findBestPlacedFigure(
    eligible: List<ReliefContours.Run>,
    mapped: List<List<ReliefContours.Point>>,
    square: LabelSquare,
    unit: ReliefContours.Unit,
    labelLengthPx: Float
): ReliefContourFigures.PlacedFigure? {
    val candidates = rankedContourCandidates(eligible, mapped, square.mark, square.scale)
    return candidates.firstNotNullOfOrNull { candidate ->
        val run = eligible[candidate.runIndex]
        val rawPoints = mapped[candidate.runIndex]
        val (linePoints, centerAlong) = if (run.isClosed) {
            ReliefContourFigures.opened(rawPoints, candidate.along)
        } else {
            rawPoints to candidate.along
        }
        square.readableSpan(linePoints, centerAlong, labelLengthPx)?.let { oriented ->
            ReliefContourFigures.PlacedFigure(
                text = ReliefContourFigures.figure(run.heightMeters, unit),
                points = oriented,
                isIndex = run.isIndex
            )
        }
    }
}

private fun rankedContourCandidates(
    eligible: List<ReliefContours.Run>,
    mapped: List<List<ReliefContours.Point>>,
    mark: ReliefContours.Point,
    unitRatio: Float
): List<ContourFigureCandidate> {
    val farthest = ReliefContourFigures.FARTHEST_PX * unitRatio
    val indexLead = ReliefContourFigures.INDEX_LEAD_PX * unitRatio
    val candidates = ArrayList<ContourFigureCandidate>()
    for (i in eligible.indices) {
        val hit = ReliefContourFigures.nearest(mark, mapped[i])
        if (hit != null && hit.away <= farthest) {
            val rank = hit.away - if (eligible[i].isIndex) indexLead else 0f
            candidates.add(ContourFigureCandidate(runIndex = i, along = hit.along, rank = rank))
        }
    }
    candidates.sortWith(compareBy<ContourFigureCandidate>({ it.rank }, { it.runIndex }))
    return if (candidates.size > ReliefContourFigures.MOST_TRIED) {
        candidates.subList(0, ReliefContourFigures.MOST_TRIED)
    } else {
        candidates
    }
}

private fun cumulativeDistances(points: List<ReliefContours.Point>): FloatArray {
    val dist = FloatArray(points.size)
    var acc = 0f
    for (i in 1 until points.size) {
        acc += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        dist[i] = acc
    }
    return dist
}

private fun extractLabelSpan(
    points: List<ReliefContours.Point>,
    distances: FloatArray,
    centerAlong: Float,
    spanLength: Float
): List<ReliefContours.Point>? {
    val total = distances.lastOrNull() ?: 0f
    val start = centerAlong - spanLength / HALF
    val end = centerAlong + spanLength / HALF
    val valid = spanLength > 0f && start >= 0f && end <= total
    return if (!valid) {
        null
    } else {
        val result = ArrayList<ReliefContours.Point>()
        result.add(interpolateAlong(points, distances, start))
        for (i in 1 until points.lastIndex) {
            if (distances[i] > start && distances[i] < end) {
                result.add(points[i])
            }
        }
        result.add(interpolateAlong(points, distances, end))
        result.takeIf { it.size >= 2 }
    }
}

private fun interpolateAlong(
    points: List<ReliefContours.Point>,
    distances: FloatArray,
    target: Float
): ReliefContours.Point {
    for (i in 0 until points.lastIndex) {
        val segStart = distances[i]
        val segEnd = distances[i + 1]
        if (target <= segEnd || i == points.lastIndex - 1) {
            val segLen = segEnd - segStart
            val t = if (segLen > 0f) ((target - segStart) / segLen).coerceIn(0f, 1f) else 0f
            return ReliefContours.Point(
                x = points[i].x + (points[i + 1].x - points[i].x) * t,
                y = points[i].y + (points[i + 1].y - points[i].y) * t
            )
        }
    }
    return points.last()
}

private fun orientLeftToRight(points: List<ReliefContours.Point>): List<ReliefContours.Point> =
    if (points.last().x < points.first().x) points.asReversed() else points

private fun isInsideTile(points: List<ReliefContours.Point>, minCoord: Float, maxCoord: Float): Boolean =
    points.all { it.x in minCoord..maxCoord && it.y in minCoord..maxCoord }

private fun isSmoothEnough(points: List<ReliefContours.Point>): Boolean {
    var prevAngle: Double? = null
    for (i in 0 until points.lastIndex) {
        val dx = (points[i + 1].x - points[i].x).toDouble()
        val dy = (points[i + 1].y - points[i].y).toDouble()
        if (dx == 0.0 && dy == 0.0) continue
        val angle = atan2(dy, dx)
        val prev = prevAngle
        if (prev != null) {
            var diff = abs(angle - prev)
            if (diff > PI) diff = FULL_TURN_RADIANS - diff
            if (diff > MAX_BEND_RADIANS) return false
        }
        prevAngle = angle
    }
    return true
}
