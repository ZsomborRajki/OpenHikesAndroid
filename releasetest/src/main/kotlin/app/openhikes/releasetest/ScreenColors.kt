package app.openhikes.releasetest

import android.app.UiAutomation
import android.graphics.Rect

/**
 * Counts what is drawn on screen: a map with no tiles is one flat color, a drawn one hundreds.
 */
object ScreenColors {
    /**
     * How many distinct colors, to 5 bits a channel, show in a band across the middle of [area]
     * (from 40 to 70 percent of its width and height), clear of the chrome along its edges.
     */
    fun inMiddleBand(automation: UiAutomation, area: Rect): Int {
        val screenshot = automation.takeScreenshot() ?: return 0
        val xs = area.left + (area.width() * BAND_START).toInt() until area.left + (area.width() * BAND_END).toInt()
        val ys = area.top + (area.height() * BAND_START).toInt() until area.top + (area.height() * BAND_END).toInt()
        val colors = HashSet<Int>()
        for (y in ys step SAMPLE_STEP_PX) {
            for (x in xs step SAMPLE_STEP_PX) colors += screenshot.getPixel(x, y) and FIVE_BITS_A_CHANNEL
        }
        screenshot.recycle()
        return colors.size
    }

    private const val BAND_START = 0.4f
    private const val BAND_END = 0.7f
    private const val SAMPLE_STEP_PX = 4
    private const val FIVE_BITS_A_CHANNEL = 0x00F8F8F8
}
