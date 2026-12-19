package app.openhikes.releasetest

import android.app.UiAutomation
import android.graphics.Rect
import kotlin.math.abs

/**
 * What a band of the screen shows: how many points were sampled, how many show the map's
 * background, and how many show one of the colors a hike's line is drawn in.
 */
data class BandColors(val samples: Int, val background: Int, val hikeLine: Int) {
    val backgroundShare: Float get() = if (samples == 0) 0f else background.toFloat() / samples
}

/**
 * Reads what the screen shows in a band of it, against the map style's own background color and
 * the colors of a hike's line: a map MapLibre has drawn shows the background where it has no data,
 * and a map it failed to draw never does (it stays black or shows the window behind it). Counting
 * the line's own colors, rather than anything that is not background, keeps the hiker's dot, its
 * accuracy circle, or a marker from passing for the hike.
 */
object ScreenColors {
    fun inBand(automation: UiAutomation, band: Rect, backgroundRgb: Int, hikeLineRgbs: List<Int>): BandColors {
        val screenshot = automation.takeScreenshot() ?: return NOTHING
        val clipped = Rect(band)
        var samples = 0
        var background = 0
        var hikeLine = 0
        if (clipped.intersect(0, 0, screenshot.width, screenshot.height)) {
            for (y in clipped.top until clipped.bottom step SAMPLE_STEP_PX) {
                for (x in clipped.left until clipped.right step SAMPLE_STEP_PX) {
                    samples++
                    val pixel = screenshot.getPixel(x, y)
                    when {
                        isNear(pixel, backgroundRgb) -> background++
                        hikeLineRgbs.any { rgb -> isNear(pixel, rgb) } -> hikeLine++
                    }
                }
            }
        }
        screenshot.recycle()
        return BandColors(samples = samples, background = background, hikeLine = hikeLine)
    }

    /** The share of [band]'s sampled points that show [rgb], from 0 to 1. */
    fun shareOf(automation: UiAutomation, band: Rect, rgb: Int): Float {
        val screenshot = automation.takeScreenshot() ?: return 0f
        val clipped = Rect(band)
        var samples = 0
        var matching = 0
        if (clipped.intersect(0, 0, screenshot.width, screenshot.height)) {
            for (y in clipped.top until clipped.bottom step SAMPLE_STEP_PX) {
                for (x in clipped.left until clipped.right step SAMPLE_STEP_PX) {
                    samples++
                    if (isNear(screenshot.getPixel(x, y), rgb)) matching++
                }
            }
        }
        screenshot.recycle()
        return if (samples == 0) 0f else matching.toFloat() / samples
    }

    private fun isNear(pixel: Int, rgb: Int): Boolean = CHANNEL_SHIFTS.all { shift ->
        abs((pixel shr shift and CHANNEL) - (rgb shr shift and CHANNEL)) <= CHANNEL_TOLERANCE
    }

    private val NOTHING = BandColors(samples = 0, background = 0, hikeLine = 0)
    private const val SAMPLE_STEP_PX = 4
    private const val CHANNEL = 0xFF
    private val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)

    // Room for rounding in the renderer; no chrome color comes this close to the map's water or
    // land, and no two of the colors read here come this close to each other.
    private const val CHANNEL_TOLERANCE = 6
}

/** The bands of the map a journey reads, clear of the chrome that floats over it. */
object MapBands {
    /**
     * The middle of the home map on a phone held upright: below the search pill and chips, inside
     * the controls along the trailing edge, and above the sheet resting at its peek.
     */
    fun homeMiddle(map: Rect): Rect = map.part(left = 0.3f, top = 0.25f, right = 0.7f, bottom = 0.6f)

    /**
     * The middle of the map beside the side panel (a phone on its side), where a screen frames
     * what it shows: clear of the controls in the map's corners and the credits along its foot.
     */
    fun besidePanel(map: Rect, panel: Rect): Rect {
        val strip = if (panel.centerX() <= map.centerX()) {
            Rect(panel.right, map.top, map.right, map.bottom)
        } else {
            Rect(map.left, map.top, panel.left, map.bottom)
        }
        return strip.part(left = 0.2f, top = 0.2f, right = 0.8f, bottom = 0.8f)
    }

    private fun Rect.part(left: Float, top: Float, right: Float, bottom: Float): Rect = Rect(
        this.left + (width() * left).toInt(),
        this.top + (height() * top).toInt(),
        this.left + (width() * right).toInt(),
        this.top + (height() * bottom).toInt()
    )
}
