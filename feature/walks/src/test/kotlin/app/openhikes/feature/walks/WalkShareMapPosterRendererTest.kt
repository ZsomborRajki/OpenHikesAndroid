package app.openhikes.feature.walks

import android.graphics.Color
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareMapPoster
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareMapPosterRendererTest {
    private val green = Color.rgb(46, 125, 50)

    @Test
    fun theTrailIsDrawnOnTheHikesColorWhereAMapWouldHaveItAtTheExportsSize() {
        // One line down the middle of the unit square, top to bottom.
        val shape = WalkShareRouteShape(
            trail = listOf(listOf(WalkSharePoint(0.5, 0.0), WalkSharePoint(0.5, 1.0))),
            walked = emptyList()
        )

        for (format in WalkShareFormat.entries) {
            val poster = WalkShareMapPosterRenderer.render(shape, green, format)
            val size = WalkShareSize(poster.width.toDouble(), poster.height.toDouble())
            val frame = WalkShareMapPoster.trailFrame(size)

            assertThat(poster.width).isEqualTo(WalkShareFormat.PIXEL_WIDTH)
            assertThat(poster.height).isEqualTo(format.pixelHeight)
            val onLine = poster.getPixel(frame.midX.roundToInt(), frame.midY.roundToInt())
            val ground = poster.getPixel(20, frame.midY.roundToInt())
            poster.recycle()

            assertThat(Color.red(onLine)).isGreaterThan(240)
            assertThat(Color.green(onLine)).isGreaterThan(240)
            assertThat(Color.blue(onLine)).isGreaterThan(240)
            assertThat(Color.green(ground)).isGreaterThan(Color.red(ground) + 20)
            assertThat(Color.green(ground)).isLessThan(Color.green(green))
        }
    }

    @Test
    fun aPausedTransferIsNeverDrawnOnTheMap() {
        // Two walked runs down the square's left and right edges, paused between the bottom of the
        // first and the top of the second: the transfer would cross the middle.
        val shape = WalkShareRouteShape(
            trail = listOf(
                listOf(WalkSharePoint(0.0, 0.0), WalkSharePoint(0.0, 1.0)),
                listOf(WalkSharePoint(1.0, 0.0), WalkSharePoint(1.0, 1.0))
            ),
            walked = emptyList()
        )

        val poster = WalkShareMapPosterRenderer.render(shape, green, WalkShareFormat.SQUARE)
        val square = WalkShareMapPoster.trailSquare(WalkShareSize(poster.width.toDouble(), poster.height.toDouble()))
        val middle = poster.getPixel(square.midX.roundToInt(), square.midY.roundToInt())
        val leftRun = poster.getPixel(square.minX.roundToInt(), square.midY.roundToInt())
        poster.recycle()

        assertThat(Color.red(leftRun)).isGreaterThan(240)
        assertThat(Color.red(middle)).isLessThan(100)
    }

    @Test
    fun aColorIsShadedTowardsBlackNeverPastIt() {
        val orange = Color.rgb(204, 102, 52)

        val half = WalkShareMapPosterRenderer.shaded(orange, 0.5f)
        val past = WalkShareMapPosterRenderer.shaded(orange, 2f)

        assertThat(Color.red(half)).isEqualTo(102)
        assertThat(Color.green(half)).isEqualTo(51)
        assertThat(Color.blue(half)).isEqualTo(26)
        assertThat(Color.alpha(half)).isEqualTo(255)
        assertThat(past).isEqualTo(Color.BLACK)
    }
}
