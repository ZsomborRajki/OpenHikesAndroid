package app.openhikes.core.model

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow

/**
 * How bright a share card's picture is, cell by cell: the ground the figures on a card backing stand
 * on, which says how dark that backing has to be — see [WalkShareLayout.Companion.backingOpacity].
 *
 * Read once, off the main thread, from a small copy of the picture whose every pixel is a cell: the
 * copy averages the picture under each cell, as the backing's tint has to answer for all of it.
 *
 * @property cells each cell's brightness, row by row from the top: the gray of the same luminance,
 *   as sRGB writes it, from 0 for black to 1 for white.
 */
class WalkShareGround(val columns: Int, val rows: Int, private val cells: FloatArray) {
    init {
        require(columns > 0 && rows > 0 && cells.size == columns * rows) { "A ground needs a cell for each place" }
    }

    /**
     * The brightest cell [rect] reaches, [rect] given as shares of the picture's width and height,
     * or 0 where it reaches none.
     */
    fun brightest(rect: WalkShareRect): Double {
        val edges = listOf(rect.minX, rect.maxX, rect.minY, rect.maxY)
        if (!edges.all { it.isFinite() }) return 0.0
        val across = cellRange(rect.minX, rect.maxX, columns)
        val down = cellRange(rect.minY, rect.maxY, rows)
        var brightest = 0f
        for (row in down) {
            for (column in across) {
                brightest = max(brightest, cells[row * columns + column])
            }
        }
        return brightest.toDouble()
    }

    override fun equals(other: Any?): Boolean = other is WalkShareGround &&
        other.columns == columns &&
        other.rows == rows &&
        other.cells.contentEquals(cells)

    override fun hashCode(): Int = (columns * HASH_PRIME + rows) * HASH_PRIME + cells.contentHashCode()

    companion object {
        /** The copy's longer side, in cells: enough to tell a white peak from the sky round it. */
        const val SIDE = 96

        private const val HASH_PRIME = 31
        private const val CHANNEL_MAX = 255f
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF

        // The sRGB standard's figures (IEC 61966-2-1), and the weights its primaries carry.
        private const val RED_WEIGHT = 0.2126f
        private const val GREEN_WEIGHT = 0.7152f
        private const val BLUE_WEIGHT = 0.0722f
        private const val GAMMA = 2.4
        private const val SLOPE = 12.92f
        private const val OFFSET = 0.055f
        private const val ENCODED_KNEE = 0.04045f
        private const val LINEAR_KNEE = 0.0031308f

        private val linearChannel = FloatArray(CHANNEL_MASK + 1) { linear(it / CHANNEL_MAX) }

        /**
         * The ground of a picture whose [width] by [height] pixels are [argb], one cell a pixel, or
         * `null` for a picture with none.
         */
        fun fromPixels(argb: IntArray, width: Int, height: Int): WalkShareGround? {
            if (width <= 0 || height <= 0 || argb.size < width * height) return null
            val cells = FloatArray(width * height) { index ->
                val pixel = argb[index]
                val light = RED_WEIGHT * linearChannel[(pixel shr RED_SHIFT) and CHANNEL_MASK] +
                    GREEN_WEIGHT * linearChannel[(pixel shr GREEN_SHIFT) and CHANNEL_MASK] +
                    BLUE_WEIGHT * linearChannel[pixel and CHANNEL_MASK]
                encoded(light)
            }
            return WalkShareGround(columns = width, rows = height, cells = cells)
        }

        /** The cells from [low] to [high] of [count], the shares clamped to the picture. */
        private fun cellRange(low: Double, high: Double, count: Int): IntRange {
            val first = floor(low.coerceIn(0.0, 1.0) * count).toInt().coerceAtMost(count)
            val last = ceil(high.coerceIn(0.0, 1.0) * count).toInt().coerceAtMost(count)
            return first until max(last, first)
        }

        /** An sRGB component as light, from 0 to 1. */
        private fun linear(component: Float): Float = if (component <= ENCODED_KNEE) {
            component / SLOPE
        } else {
            ((component + OFFSET) / (1f + OFFSET)).toDouble().pow(GAMMA).toFloat()
        }

        /** Light from 0 to 1 as sRGB writes it. */
        private fun encoded(light: Float): Float = if (light <= LINEAR_KNEE) {
            light * SLOPE
        } else {
            ((1f + OFFSET) * light.toDouble().pow(1.0 / GAMMA).toFloat() - OFFSET).coerceIn(0f, 1f)
        }
    }
}
