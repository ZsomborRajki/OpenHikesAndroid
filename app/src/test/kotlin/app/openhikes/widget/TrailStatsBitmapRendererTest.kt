package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.Color
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStatsProfile
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailStatsBitmapRendererTest {
    private val tint = Color.rgb(0x2E, 0x7D, 0x32)
    private val ground = Color.rgb(0xF0, 0xF0, 0xE8)
    private val panel = Color.rgb(0xDD, 0xE5, 0xD8)

    @Test
    fun theProfileIsOpaqueWithTheHikersMarkOnTheLineAndAGapAtAPause() {
        val profile = checkNotNull(
            TrailStatsProfile.of(
                heights = listOf(100.0, 300.0, 300.0, 100.0, 100.0),
                pauseIndices = listOf(3),
                position = 0.25
            )
        )

        val bitmap = TrailStatsBitmapRenderer.renderProfile(
            profile = profile,
            tintColorArgb = tint,
            groundArgb = ground,
            widthPx = 400,
            heightPx = 120,
            density = 2f
        )

        assertThat(bitmap.width).isEqualTo(400)
        assertThat(bitmap.height).isEqualTo(120)
        assertThat(allOpaque(bitmap)).isTrue()
        // The mark stands a quarter of the way along, at the top: 7 dp under the edge.
        assertThat(bitmap.getPixel(100, 14)).isEqualTo(tint)
        // Halfway between the third and the fourth height is the pause: no line falls down it.
        val column = 250
        val lineOrFill = (0 until 100).count { bitmap.getPixel(column, it) == tint }
        assertThat(lineOrFill).isEqualTo(0)
        // The ground shows above the low piece after the pause.
        assertThat(bitmap.getPixel(350, 20)).isEqualTo(ground)
    }

    @Test
    fun thePanelIsOpaqueWithTheTrailOnItsFillAndTheGroundOutsideItsInnerCorner() {
        val polyline = listOf(
            GeoCoordinate(47.630, 12.860),
            GeoCoordinate(47.634, 12.864),
            GeoCoordinate(47.638, 12.868)
        )

        val bitmap = TrailStatsBitmapRenderer.renderPanel(
            polyline = polyline,
            pauseIndices = emptyList(),
            liveFix = null,
            tintColorArgb = tint,
            groundArgb = ground,
            panelArgb = panel,
            widthPx = 180,
            heightPx = 280,
            innerCornerRadiusPx = 36f,
            lineWidthPx = 6f,
            insetPx = 24f,
            isDarkTheme = false
        )

        assertThat(allOpaque(bitmap)).isTrue()
        assertThat(bitmap.getPixel(1, 278)).isEqualTo(ground)
        assertThat(bitmap.getPixel(178, 2)).isEqualTo(panel)
        assertThat(countPixels(bitmap, tint)).isGreaterThan(50)
    }

    @Test
    fun blendingIsWholeNumberArithmeticIntoAnOpaqueColor() {
        assertThat(
            TrailStatsBitmapRenderer.blend(Color.BLACK, Color.WHITE, share = 50)
        ).isEqualTo(Color.rgb(128, 128, 128))
        assertThat(TrailStatsBitmapRenderer.blend(tint, ground, share = 100)).isEqualTo(tint)
        assertThat(TrailStatsBitmapRenderer.blend(tint, ground, share = 0)).isEqualTo(ground)
    }

    private fun allOpaque(bitmap: Bitmap): Boolean {
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) != OPAQUE) return false
            }
        }
        return true
    }

    private fun countPixels(bitmap: Bitmap, color: Int): Int {
        var count = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == color) count += 1
            }
        }
        return count
    }

    private companion object {
        const val OPAQUE = 255
    }
}
