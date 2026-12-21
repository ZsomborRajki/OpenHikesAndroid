package app.openhikes.core.model

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Decimated route coordinates and pause arrival indices sized for home screen widgets.
 *
 * Every index in [pauseIndices] points into [polyline] at the resume coordinate of a kept paused
 * leg, preserving [RouteBoundary.PAUSED] separation without bloating widget storage.
 */
data class TrailWidgetLine(
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int>,
    internal val sourceIndices: List<Int>
)

/**
 * Budgeted route decimation preserving both endpoints of the longest paused transfers first so
 * unwalked transfers never fold into walked legs on a widget canvas.
 */
object TrailWidgetLineDecimator {
    const val DEFAULT_MAX_POINTS = 180
    const val DEFAULT_PAUSE_END_BUDGET = 60
    private const val MINIMUM_STRIDE_ENDPOINTS = 2

    /**
     * Fixed-stride index selection across `0 until count` that always keeps the first and last
     * endpoints whenever [count] exceeds [maxPoints] and `maxPoints > 1`.
     */
    fun decimatedIndices(count: Int, maxPoints: Int = DEFAULT_MAX_POINTS): List<Int> {
        val safeCount = count.coerceAtLeast(0)
        if (safeCount <= maxPoints || maxPoints <= 1) {
            return (0 until safeCount).toList()
        }
        val lastIndex = safeCount - 1
        val step = lastIndex.toDouble() / (maxPoints - 1).toDouble()
        val result = ArrayList<Int>(maxPoints)
        for (index in 0 until maxPoints) {
            result.add(min((index * step).roundToInt(), lastIndex))
        }
        return result
    }

    /**
     * Selects up to [maxPoints] ascending indices from `0 until count`, keeping every index in
     * [required] and spending the remaining budget on [decimatedIndices] across the remaining points.
     */
    fun decimatedIndicesKeeping(count: Int, maxPoints: Int, required: Set<Int>): List<Int> {
        val safeCount = count.coerceAtLeast(0)
        val validRequired = required.filterTo(HashSet()) { it in 0 until safeCount }
        if (safeCount <= maxPoints) return (0 until safeCount).toList()
        val others = (0 until safeCount).filter { it !in validRequired }
        val remainingBudget = maxPoints - validRequired.size
        val strided = decimatedIndices(count = others.size, maxPoints = remainingBudget)
        val combined = HashSet<Int>(validRequired.size + strided.size)
        combined.addAll(validRequired)
        for (position in strided) {
            combined.add(others[position])
        }
        return combined.sorted()
    }

    /**
     * Decimates [route] to at most [maxPoints] coordinates, prioritizing both endpoints of the
     * longest paused legs (ties broken in route order) while [pauseEndBudget] lasts.
     */
    fun decimate(
        route: List<RouteCoordinate>,
        maxPoints: Int = DEFAULT_MAX_POINTS,
        pauseEndBudget: Int = DEFAULT_PAUSE_END_BUDGET
    ): TrailWidgetLine {
        if (route.isEmpty()) return TrailWidgetLine(emptyList(), emptyList(), emptyList())
        val runs = route.toTrailRuns()
        val orderedPausedLegs = pausedLegsByLength(runs.pausedLegs, route)
        val kept = keptIndices(
            count = route.size,
            maxPoints = maxPoints,
            pausedLegs = orderedPausedLegs,
            pauseEndBudget = pauseEndBudget
        )
        val pausedLegs = runs.pausedLegs
        val pauseIndices = ArrayList<Int>()
        var pauseCursor = 0
        for (position in 1 until kept.size) {
            val prevOriginal = kept[position - 1]
            val currOriginal = kept[position]
            while (pauseCursor < pausedLegs.size && pausedLegs[pauseCursor] < prevOriginal) {
                pauseCursor += 1
            }
            if (pauseCursor < pausedLegs.size && pausedLegs[pauseCursor] < currOriginal) {
                pauseIndices.add(position)
            }
        }
        return TrailWidgetLine(
            polyline = kept.map { route[it].coordinate },
            pauseIndices = pauseIndices,
            sourceIndices = kept
        )
    }

    internal fun keptIndices(count: Int, maxPoints: Int, pausedLegs: List<Int>, pauseEndBudget: Int): List<Int> {
        val safeCount = count.coerceAtLeast(0)
        if (safeCount <= maxPoints) return (0 until safeCount).toList()
        val budget = min(pauseEndBudget.coerceAtLeast(0), (maxPoints - MINIMUM_STRIDE_ENDPOINTS).coerceAtLeast(0))
        val ends = HashSet<Int>()
        for (leg in pausedLegs) {
            if (leg in 0 until safeCount - 1) {
                val missing = (if (leg !in ends) 1 else 0) + (if (leg + 1 !in ends) 1 else 0)
                if (ends.size + missing <= budget) {
                    ends.add(leg)
                    ends.add(leg + 1)
                }
            }
        }
        return decimatedIndicesKeeping(count = safeCount, maxPoints = maxPoints, required = ends)
    }

    private fun pausedLegsByLength(legs: List<Int>, route: List<RouteCoordinate>): List<Int> {
        if (legs.size <= 1) return legs
        val lengths = DoubleArray(legs.size) { index ->
            val leg = legs[index]
            val meters = RouteGeometry.distanceMeters(route[leg].coordinate, route[leg + 1].coordinate)
            if (meters.isFinite()) meters else 0.0
        }
        return legs.indices
            .sortedWith { left, right ->
                val cmp = lengths[right].compareTo(lengths[left])
                if (cmp != 0) cmp else left.compareTo(right)
            }
            .map { legs[it] }
    }
}
