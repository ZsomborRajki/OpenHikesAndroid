package app.openhikes.core.testing.android

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.math.abs

/**
 * Reads where an elevation chart's scrub cursor (its dot and dashed rule) was drawn, from two
 * pictures of the chart's plot taken at two scrub positions. Only the cursor is drawn differently
 * below the readout, so the columns that differ there are the cursor's columns in either picture.
 */
object ElevationCursorPictures {
    /** The chart's top padding, which the readout sits in, and its bottom padding. */
    private const val PLOT_TOP_DP = 32f
    private const val PLOT_BOTTOM_DP = 8f

    /** Half the width the cursor's dot and halo take, with a little room. */
    private const val CURSOR_HALF_WIDTH_DP = 10f

    /**
     * Fails unless the cursor moved from [fromX] in [before] to [toX] in [after] (pixels from the
     * plot's leading edge): both places changed, and nothing else in the plot did.
     */
    fun assertCursorMoved(before: ImageBitmap, after: ImageBitmap, fromX: Float, toX: Float, density: Float) {
        val changed = changedColumns(before, after, density)
        val reach = CURSOR_HALF_WIDTH_DP * density
        check(abs(fromX - toX) > 2 * reach) { "The two positions are too close to tell apart" }
        val nearFrom = changed.filter { abs(it - fromX) <= reach }
        val nearTo = changed.filter { abs(it - toX) <= reach }
        val elsewhere = changed - nearFrom.toSet() - nearTo.toSet()
        if (nearFrom.isEmpty() || nearTo.isEmpty() || elsewhere.isNotEmpty()) {
            throw AssertionError(
                "Expected the cursor to move from x=$fromX to x=$toX, but the plot changed in columns $changed"
            )
        }
    }

    private fun changedColumns(before: ImageBitmap, after: ImageBitmap, density: Float): List<Int> {
        check(before.width == after.width && before.height == after.height) { "The pictures differ in size" }
        val first = before.toPixelMap()
        val second = after.toPixelMap()
        val top = (PLOT_TOP_DP * density).toInt()
        val bottom = before.height - (PLOT_BOTTOM_DP * density).toInt()
        return (0 until before.width).filter { x ->
            (top until bottom).any { y -> first[x, y] != second[x, y] }
        }
    }
}
