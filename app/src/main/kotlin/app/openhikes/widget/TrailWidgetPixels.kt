package app.openhikes.widget

import kotlin.math.sqrt

/**
 * One scale for each bitmap and all its strokes and insets. Keep both orientations together
 * under the launcher's bitmap budget, even for page-sized widgets on a foldable. The thin layers
 * have separate caps so a short, wide widget still leaves room for its line.
 */
internal class TrailWidgetPixels private constructor(
    widthDp: Float,
    heightDp: Float,
    displayDensity: Float,
    pixelBudget: Int
) {
    private val width = widthDp.coerceAtLeast(1f)
    private val height = heightDp.coerceAtLeast(1f)
    val density = minOf(
        displayDensity,
        sqrt(pixelBudget / (width * height)),
        LONGEST_EDGE / maxOf(width, height)
    )
    val widthPx = (width * density).toInt().coerceAtLeast(1)
    val heightPx = (height * density).toInt().coerceAtLeast(1)

    companion object {
        const val GRID_EDGE = 192
        private const val LONGEST_EDGE = 1_200f
        private const val MAP_PIXELS = 360_000
        private const val RIBBON_PIXELS = 95_000
        private const val BAR_PIXELS = 12_000

        fun map(width: Float, height: Float, density: Float) = TrailWidgetPixels(width, height, density, MAP_PIXELS)

        fun ribbon(width: Float, height: Float, density: Float) =
            TrailWidgetPixels(width, height, density, RIBBON_PIXELS)

        fun bar(width: Float, height: Float, density: Float) = TrailWidgetPixels(width, height, density, BAR_PIXELS)
    }
}
