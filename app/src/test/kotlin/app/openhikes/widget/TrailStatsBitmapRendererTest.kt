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
    fun theProfileIsTheHikesColorOnNothingWithTheMarkOnTheLineAndAGapAtAPause() {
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
            widthPx = 400,
            heightPx = 120,
            density = 2f
        )

        assertThat(bitmap.width).isEqualTo(400)
        assertThat(bitmap.height).isEqualTo(120)
        // No theme color is drawn in: every pixel is the hike's color or white, or nothing.
        assertThat(otherColor(bitmap)).isNull()
        // The mark stands a quarter of the way along, at the top: 7 dp under the edge.
        assertThat(bitmap.getPixel(100, 14)).isEqualTo(tint)
        // Halfway between the third and the fourth height is the pause: no line falls down it.
        val column = 250
        assertThat((0 until 100).count { Color.alpha(bitmap.getPixel(column, it)) == OPAQUE }).isEqualTo(0)
        // Nothing above the low piece after the pause: the launcher's background shows there.
        assertThat(bitmap.getPixel(350, 20)).isEqualTo(Color.TRANSPARENT)
        // The fill under the line lets the background through.
        assertThat(Color.alpha(bitmap.getPixel(20, 110))).isIn(1 until OPAQUE)
    }

    @Test
    fun thePanelIsAWhiteMaskForTheLauncherToTintWithTheLineOnNothingOverIt() {
        val polyline = listOf(
            GeoCoordinate(47.630, 12.860),
            GeoCoordinate(47.634, 12.864),
            GeoCoordinate(47.638, 12.868)
        )

        val field = TrailStatsBitmapRenderer.renderPanelField(widthPx = 180, heightPx = 280, innerCornerRadiusPx = 36f)
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = polyline,
            pauseIndices = emptyList(),
            liveFix = null,
            tintColorArgb = tint,
            widthPx = 180,
            heightPx = 280,
            lineWidthPx = 6f,
            insetPx = 24f
        )

        assertThat(onlyWhite(field)).isTrue()
        // Outside the rounded inner corner the mask is empty, so the widget's background shows.
        assertThat(field.getPixel(1, 278)).isEqualTo(Color.TRANSPARENT)
        assertThat(field.getPixel(178, 2)).isEqualTo(Color.WHITE)
        assertThat(onlyTintWhiteOrClear(line)).isTrue()
        assertThat(countPixels(line, tint)).isGreaterThan(50)
    }

    @Test
    fun theBarIsATrackMaskUnderTheShareDoneInTheHikesColor() {
        val track = TrailStatsBitmapRenderer.renderBarTrack(widthPx = 200, heightPx = 10)
        val fill = TrailStatsBitmapRenderer.renderBarFill(
            fraction = 0.5,
            tintColorArgb = tint,
            widthPx = 200,
            heightPx = 10
        )

        assertThat(onlyWhite(track)).isTrue()
        assertThat(Color.alpha(track.getPixel(100, 5))).isIn(1 until OPAQUE)
        assertThat(fill.getPixel(50, 5)).isEqualTo(tint)
        assertThat(fill.getPixel(150, 5)).isEqualTo(Color.TRANSPARENT)
    }

    @Test
    fun flatteningTintsEachMaskAsTheLauncherDoesAndLaysTheLayersOverTheGround() {
        val field = TrailStatsBitmapRenderer.renderPanelField(widthPx = 180, heightPx = 280, innerCornerRadiusPx = 36f)
        val track = TrailStatsBitmapRenderer.renderBarTrack(widthPx = 180, heightPx = 280)

        val flatField = TrailStatsBitmapRenderer.flatten(ground, listOf(TrailStatsBitmapRenderer.Layer(field, panel)))
        val flatTrack = TrailStatsBitmapRenderer.flatten(
            ground,
            listOf(TrailStatsBitmapRenderer.Layer(track, Color.BLACK))
        )

        assertThat(allOpaque(flatField)).isTrue()
        assertThat(flatField.getPixel(178, 2)).isEqualTo(panel)
        assertThat(flatField.getPixel(1, 278)).isEqualTo(ground)
        // The track's share of black over the ground: darker than the ground, far lighter than black.
        val shaded = flatTrack.getPixel(90, 140)
        assertThat(Color.red(shaded)).isIn(Color.red(ground) * 6 / 10..Color.red(ground) * 8 / 10)
    }

    @Test
    fun flatteningBlendsASeeThroughPixelToTheNearestWholeStepOnEveryMachine() {
        val mask = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.argb(TRACK_ALPHA, 255, 255, 255))
        }

        val flat = TrailStatsBitmapRenderer.flatten(ground, listOf(TrailStatsBitmapRenderer.Layer(mask, Color.BLACK)))

        val expected = { channel: Int -> (channel * (255 - TRACK_ALPHA) + 127) / 255 }
        assertThat(flat.getPixel(1, 1)).isEqualTo(
            Color.argb(255, expected(Color.red(ground)), expected(Color.green(ground)), expected(Color.blue(ground)))
        )
    }

    private fun pixels(bitmap: Bitmap): Sequence<Int> = sequence {
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) yield(bitmap.getPixel(x, y))
        }
    }

    private fun allOpaque(bitmap: Bitmap): Boolean = pixels(bitmap).all { Color.alpha(it) == OPAQUE }

    /** Every pixel white at some alpha: a mask, with no color of its own. */
    private fun onlyWhite(bitmap: Bitmap): Boolean = pixels(bitmap).all { pixel ->
        Color.alpha(pixel) == 0 || (pixel or OPAQUE_MASK) == Color.WHITE
    }

    /** Every pixel the hike's color or white, each at some alpha, or nothing: no theme color in it. */
    private fun onlyTintWhiteOrClear(bitmap: Bitmap): Boolean = otherColor(bitmap) == null

    private fun otherColor(bitmap: Bitmap): String? = pixels(bitmap).firstOrNull { pixel ->
        // An edge pixel's color, read back from a few levels of alpha, says too little to judge.
        Color.alpha(pixel) >= READABLE_ALPHA && !isMixOfTintAndWhite(pixel or OPAQUE_MASK)
    }?.let { Integer.toHexString(it) }

    /** A color on the line between the hike's color and white, as the ring around the mark blends into it. */
    private fun isMixOfTintAndWhite(color: Int): Boolean {
        val share = (Color.red(color) - Color.red(tint)).toFloat() / (WHITE_LEVEL - Color.red(tint))
        val expectedGreen = Color.green(tint) + share * (WHITE_LEVEL - Color.green(tint))
        val expectedBlue = Color.blue(tint) + share * (WHITE_LEVEL - Color.blue(tint))
        return share in -TOLERANCE..1f + TOLERANCE &&
            kotlin.math.abs(Color.green(color) - expectedGreen) <= CHANNEL_SLACK &&
            kotlin.math.abs(Color.blue(color) - expectedBlue) <= CHANNEL_SLACK
    }

    private fun countPixels(bitmap: Bitmap, color: Int): Int = pixels(bitmap).count { it == color }

    private companion object {
        const val OPAQUE = 255
        const val OPAQUE_MASK = -0x1000000
        const val WHITE_LEVEL = 255
        const val TOLERANCE = 0.08f
        const val READABLE_ALPHA = 32

        /** Rounding in a premultiplied pixel read back at a low alpha. */
        const val CHANNEL_SLACK = 12f

        /** The bar track mask's alpha. */
        const val TRACK_ALPHA = 71
    }
}
