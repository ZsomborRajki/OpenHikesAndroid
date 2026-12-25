package app.openhikes.widget

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailWidgetPixelsTest {
    @Test
    fun theTwoLargestLayoutsFitTogetherInOneAndAHalfSmallScreens() {
        val portrait = totalPixels(1_200f, 1_600f)
        val landscape = totalPixels(1_600f, 1_200f)
        assertThat(portrait + landscape).isLessThan(720 * 1_280 * 3 / 2)
    }

    @Test
    fun aSmallWidgetKeepsItsNativeResolution() {
        val map = TrailWidgetPixels.map(155f, 155f, 3f)
        assertThat(map.widthPx).isEqualTo(465)
        assertThat(map.heightPx).isEqualTo(465)
        assertThat(map.density).isEqualTo(3f)
    }

    private fun totalPixels(widthDp: Float, heightDp: Float): Int {
        val grid = TrailWidgetPixels.GRID_EDGE
        val line = TrailWidgetPixels.map(widthDp, heightDp, 4f)
        val ribbon = TrailWidgetPixels.ribbon(widthDp, 180f, 4f)
        val bar = TrailWidgetPixels.bar(widthDp, TrailWidgetFoot.BAR_HEIGHT_DP.toFloat(), 4f)
        // Two layers in the footer. A bar and a ribbon never appear together.
        val footer = 2 * maxOf(ribbon.widthPx * ribbon.heightPx, bar.widthPx * bar.heightPx)
        return line.widthPx * line.heightPx + grid * grid + footer
    }
}
