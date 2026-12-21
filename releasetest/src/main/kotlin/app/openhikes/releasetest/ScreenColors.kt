package app.openhikes.releasetest

import android.app.UiAutomation
import android.graphics.Rect

/**
 * What a band of the screen shows: how many points were sampled, how many show the map's
 * background, and how many show one of the colors a hike's line is drawn in.
 */
data class BandColors(val samples: Int, val background: Int, val hikeLine: Int) {
    val backgroundShare: Float get() = if (samples == 0) 0f else background.toFloat() / samples
}

/**
 * Reads what the screen shows in a band of it. MapLibre draws the style's background where it
 * has no data. Counting the hike's base tint and elevation shades keeps the hiker's dot, its
 * accuracy circle, and other map features from passing for the hike.
 */
object ScreenColors {
    fun inBand(automation: UiAutomation, band: Rect): BandColors {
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
                        matchesRgb(pixel, AppMapLook.DEFAULT_STYLE_BACKGROUND_RGB) -> background++
                        AppMapLook.isHikeLineColor(pixel) -> hikeLine++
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
                    if (matchesRgb(screenshot.getPixel(x, y), rgb)) matching++
                }
            }
        }
        screenshot.recycle()
        return if (samples == 0) 0f else matching.toFloat() / samples
    }

    private val NOTHING = BandColors(samples = 0, background = 0, hikeLine = 0)
    private const val SAMPLE_STEP_PX = 4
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
