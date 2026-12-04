package app.openhikes.core.model

import kotlin.math.ceil
import kotlin.math.exp

/**
 * Per-row Gaussian and broad range-scale box smoothings applied to tile height grids so slopes
 * remain facet-free and seamlessly aligned across neighboring tiles and latitude bands.
 *
 * Ports iOS `ReliefSmoothing.swift`: `NaN` heights stay `NaN` and are excluded from neighbors'
 * weighted sums.
 */
object ReliefSmoothing {
    private const val REACH_IN_SIGMAS = 2.5
    private const val BROAD_RADIUS = 7
    private const val BROAD_PASSES = 3
    private const val GAUSSIAN_DENOMINATOR = 2.0

    /**
     * Exact half-width read by [broad], allowing tile margins to hold the complete broad filter.
     */
    const val BROAD_REACH = BROAD_RADIUS * BROAD_PASSES

    data class RowSigma(val across: Double, val down: Double)

    private data class LineCursor(val start: Int, val step: Int, val length: Int)

    private data class LineBatch(val count: Int, val length: Int, val step: Int, val lineStep: Int)

    /**
     * Number of samples summed on either side for a Gaussian of standard deviation [sigma].
     */
    fun reach(sigma: Double): Int = ceil(sigma * REACH_IN_SIGMAS).toInt()

    /**
     * Separable per-row Gaussian smoothing: each row is first smoothed horizontally by its own
     * [RowSigma.across], then vertically across neighboring rows by [RowSigma.down].
     */
    fun smoothed(values: FloatArray, width: Int, sigmas: List<RowSigma>): FloatArray {
        val height = values.size / width
        require(sigmas.size == height) { "Expected one RowSigma per row ($height), got ${sigmas.size}" }
        val horizontal = FloatArray(values.size)
        val kernelCache = HashMap<Double, FloatArray>()
        for (row in 0 until height) {
            val sigma = sigmas[row].across
            val weights = kernelCache.getOrPut(sigma) { kernel(sigma) }
            val line = LineCursor(start = row * width, step = 1, length = width)
            val rowOffset = row * width
            for (column in 0 until width) {
                horizontal[rowOffset + column] = smoothSample(values, line, column, weights)
            }
        }
        val vertical = FloatArray(values.size)
        for (row in 0 until height) {
            val weights = kernelCache.getOrPut(sigmas[row].down) { kernel(sigmas[row].down) }
            val rowOffset = row * width
            for (column in 0 until width) {
                val line = LineCursor(start = column, step = width, length = height)
                vertical[rowOffset + column] = smoothSample(horizontal, line, row, weights)
            }
        }
        return vertical
    }

    /**
     * Three-pass horizontal + vertical running mean of radius [BROAD_RADIUS] (~Gaussian σ ≈ 7.5),
     * isolating broad mountain-range relief using `Double` running sums to prevent drift.
     */
    fun broad(values: FloatArray, width: Int): FloatArray {
        val height = values.size / width
        val rows = LineBatch(count = height, length = width, step = 1, lineStep = width)
        val columns = LineBatch(count = width, length = height, step = width, lineStep = 1)
        var current = values
        repeat(BROAD_PASSES) {
            current = runningMean(
                runningMean(current, rows, BROAD_RADIUS),
                columns,
                BROAD_RADIUS
            )
        }
        return current
    }

    private fun kernel(sigma: Double): FloatArray {
        val halfWidth = reach(sigma)
        if (halfWidth <= 0 || sigma <= 0.0) return floatArrayOf(1f)
        val size = halfWidth * 2 + 1
        val weights = FloatArray(size)
        val denom = GAUSSIAN_DENOMINATOR * sigma * sigma
        for (offset in -halfWidth..halfWidth) {
            weights[offset + halfWidth] = exp(-(offset * offset).toDouble() / denom).toFloat()
        }
        return weights
    }

    private fun smoothSample(source: FloatArray, line: LineCursor, position: Int, weights: FloatArray): Float {
        val own = source[line.start + position * line.step]
        if (own.isNaN() || weights.size <= 1) return own
        val halfWidth = weights.size / 2
        val firstTap = maxOf(position - halfWidth, 0)
        val lastTap = minOf(position + halfWidth, line.length - 1)
        var sum = 0f
        var totalWeight = 0f
        for (tap in firstTap..lastTap) {
            val value = source[line.start + tap * line.step]
            if (value.isNaN()) continue
            val weight = weights[tap - position + halfWidth]
            sum += value * weight
            totalWeight += weight
        }
        return sum / totalWeight
    }

    private fun runningMean(source: FloatArray, lines: LineBatch, radius: Int): FloatArray {
        val result = source.copyOf()
        for (lineIndex in 0 until lines.count) {
            val start = lineIndex * lines.lineStep
            var sum = 0.0
            var count = 0.0
            val initialEnd = minOf(radius, lines.length - 1)
            for (i in 0..initialEnd) {
                val value = source[start + i * lines.step]
                if (!value.isNaN()) {
                    sum += value.toDouble()
                    count += 1.0
                }
            }
            for (i in 0 until lines.length) {
                val sampleIdx = start + i * lines.step
                if (count > 0.0 && !source[sampleIdx].isNaN()) {
                    result[sampleIdx] = (sum / count).toFloat()
                }
                val enterIdx = i + radius + 1
                if (enterIdx < lines.length) {
                    val entering = source[start + enterIdx * lines.step]
                    if (!entering.isNaN()) {
                        sum += entering.toDouble()
                        count += 1.0
                    }
                }
                val leaveIdx = i - radius
                if (leaveIdx >= 0) {
                    val leaving = source[start + leaveIdx * lines.step]
                    if (!leaving.isNaN()) {
                        sum -= leaving.toDouble()
                        count -= 1.0
                    }
                }
            }
        }
        return result
    }
}
