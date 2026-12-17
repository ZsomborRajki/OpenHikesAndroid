package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Color
import app.openhikes.core.common.hikingroutes.OsmcSymbol
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A hiking-route sign, drawn: a route's painted waymark or its number in a white box, framed in its
 * network's color, with a pale rim that keeps it seen on a dark map.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikingRouteSignRendererTest {
    private val density = 3f
    private val renderer = HikingRouteSignRenderer(density)
    private val edge = (HikingRouteSignRenderer.EDGE_DP * density).roundToInt()

    @Test
    fun aSignIsSixteenDpHighAndSquareForAShortNumberWithItsRimDrawnAtTheScreensDensity() {
        val bitmap = renderer.render(reference(RouteNetwork.NATIONAL, "4"))
        val withRim = HikingRouteSignRenderer.SIDE_DP + 2 * HikingRouteSignRenderer.EDGE_DP

        assertThat(bitmap.height).isEqualTo((withRim * density).roundToInt())
        assertThat(bitmap.width).isEqualTo(bitmap.height)
    }

    @Test
    fun aLongerNumberWidensItsSignAndASignIsAsWideAtEveryDensity() {
        val short = reference(RouteNetwork.REGIONAL, "4")
        val long = reference(RouteNetwork.REGIONAL, "SL-LP101")
        assertThat(renderer.widthDp(long)).isGreaterThan(renderer.widthDp(short))
        assertThat(HikingRouteSignRenderer(1f).widthDp(long)).isEqualTo(renderer.widthDp(long))
        assertThat(renderer.width(long)).isEqualTo(renderer.widthDp(long).toDouble())
    }

    @Test
    fun aNumberOfVeryWideCharactersStopsAtTheWidestSign() {
        val wide = reference(RouteNetwork.LOCAL, "﷽﷽﷽﷽﷽﷽﷽﷽")
        assertThat(renderer.widthDp(wide)).isEqualTo(HikingRouteSignRenderer.MAXIMUM_WIDTH_DP)
        val bitmap = renderer.render(wide)
        val widest = HikingRouteSignRenderer.MAXIMUM_WIDTH_DP + 2 * HikingRouteSignRenderer.EDGE_DP
        assertThat(bitmap.width).isEqualTo((widest * density).roundToInt())
    }

    @Test
    fun theFrameIsTheNetworksColorAroundAWhiteBox() {
        val bitmap = renderer.render(reference(RouteNetwork.INTERNATIONAL, "E4"))
        val frame = bitmap.getPixel(edge + 1, bitmap.height / 2)
        val inside = bitmap.getPixel(edge + (2.5f * density).roundToInt(), edge + (2.5f * density).roundToInt())

        assertThat(Color.red(frame)).isGreaterThan(150)
        assertThat(Color.green(frame)).isLessThan(60)
        assertThat(Color.blue(frame)).isLessThan(60)
        assertThat(inside).isEqualTo(Color.WHITE)
    }

    @Test
    fun redWhiteRedIsWhiteAboveAndBelowARedBar() {
        val bitmap = renderer.render(symbol(RouteNetwork.NATIONAL, "red:white:red_bar"))
        val middle = bitmap.width / 2

        assertThat(bitmap.getPixel(middle, bitmap.height / 2)).isEqualTo(Color.rgb(0xE0, 0x26, 0x0D))
        assertThat(bitmap.getPixel(middle, at(4f))).isEqualTo(Color.WHITE)
        assertThat(bitmap.getPixel(middle, at(12.5f))).isEqualTo(Color.WHITE)
    }

    @Test
    fun aPlainBackgroundFillsTheSignAndARoundOneIsADiscOnWhite() {
        val yellow = renderer.render(symbol(RouteNetwork.LOCAL, "yellow:yellow"))
        assertThat(yellow.getPixel(at(4f), at(4f))).isEqualTo(Color.rgb(0xE8, 0xE0, 0x29))

        val round = renderer.render(symbol(RouteNetwork.LOCAL, "blue:blue_round"))
        assertThat(round.getPixel(round.width / 2, round.height / 2)).isEqualTo(Color.rgb(0x08, 0x33, 0xFF))
        assertThat(round.getPixel(at(2.6f), at(2.6f))).isEqualTo(Color.WHITE)

        val whiteRound = renderer.render(symbol(RouteNetwork.LOCAL, "white:white_round"))
        assertThat(whiteRound.getPixel(at(2.6f), at(2.6f))).isEqualTo(Color.BLACK)
    }

    @Test
    fun aWaymarksTextIsDrawnInItsOwnColor() {
        val bitmap = renderer.render(symbol(RouteNetwork.LOCAL, "black:black::E4:yellow"))
        assertThat(colors(bitmap)).contains(Color.rgb(0xE8, 0xE0, 0x29))
        assertThat(renderer.widthDp(symbol(RouteNetwork.LOCAL, "black:black::E4:yellow")))
            .isEqualTo(renderer.widthDp(reference(RouteNetwork.LOCAL, "E4")))
    }

    @Test
    fun everyShapeTheLayerKnowsIsDrawnInsideItsSign() {
        for (shape in OsmcSymbol.Shape.entries) {
            val bitmap = renderer.render(symbol(RouteNetwork.LOCAL, "red:white:red_${shape.tag}"))
            assertThat(colors(bitmap)).contains(Color.rgb(0xE0, 0x26, 0x0D))
        }
    }

    @Test
    fun aTwoColouredDiamondIsItsColourOnTheLeftAndRedOnTheRight() {
        val bitmap = renderer.render(symbol(RouteNetwork.LOCAL, "red:yellow:blue_red_diamond"))
        // The diamond's middle row, a quarter of the sign in from either side.
        assertThat(bitmap.getPixel(at(5f), at(8f))).isEqualTo(Color.rgb(0x08, 0x33, 0xFF))
        assertThat(bitmap.getPixel(at(11f), at(8f))).isEqualTo(Color.rgb(0xE0, 0x26, 0x0D))
        assertThat(bitmap.getPixel(at(2.6f), at(2.6f))).isEqualTo(Color.rgb(0xE8, 0xE0, 0x29))
    }

    @Test
    fun theRimIsPaleOutsideTheFrame() {
        val bitmap = renderer.render(symbol(RouteNetwork.LOCAL, "black:black"))
        val rim = bitmap.getPixel(bitmap.width / 2, 1)
        assertThat(Color.red(rim)).isGreaterThan(200)
        assertThat(Color.alpha(rim)).isGreaterThan(180)
    }

    /** The pixel [dp] from the sign's top or left edge, inside its rim. */
    private fun at(dp: Float): Int = edge + (dp * density).roundToInt()

    private fun colors(bitmap: Bitmap): Set<Int> {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.toSet()
    }

    private fun reference(network: RouteNetwork, text: String) =
        WaymarkSign(network, WaymarkSign.Content.Reference(text))

    private fun symbol(network: RouteNetwork, tag: String) =
        WaymarkSign(network, WaymarkSign.Content.Symbol(OsmcSymbol.parse(tag)!!))
}
