package app.openhikes.core.map

import android.graphics.Color
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A row of hiking-route signs, drawn: white boxes framed in each route's network color, side by side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikingRouteSignRendererTest {
    private val density = 3f
    private val renderer = HikingRouteSignRenderer(density)

    @Test
    fun aSignIsSixteenDpHighAndSquareForAShortNumberDrawnAtTheScreensDensity() {
        val bitmap = renderer.render(HikingRouteSignRow(listOf(WaymarkSign(RouteNetwork.NATIONAL, "4"))))

        assertThat(bitmap.height).isEqualTo((HikingRouteSignRenderer.SIDE_DP * density).roundToInt())
        assertThat(bitmap.width).isEqualTo(bitmap.height)
    }

    @Test
    fun aLongerNumberWidensItsSignAndSignsStandSideBySide() {
        val short = WaymarkSign(RouteNetwork.REGIONAL, "4")
        val long = WaymarkSign(RouteNetwork.REGIONAL, "SL-LP101")
        assertThat(renderer.widthDp(long)).isGreaterThan(renderer.widthDp(short))

        val row = renderer.render(HikingRouteSignRow(listOf(short, long)))
        val expected = (renderer.widthDp(short) + HikingRouteSignRenderer.GAP_DP + renderer.widthDp(long)) * density
        assertThat(row.width).isEqualTo(expected.roundToInt())
    }

    @Test
    fun theFrameIsTheNetworksColorAroundAWhiteBox() {
        val bitmap = renderer.render(HikingRouteSignRow(listOf(WaymarkSign(RouteNetwork.INTERNATIONAL, "E4"))))
        val frame = bitmap.getPixel(1, bitmap.height / 2)
        val inside = bitmap.getPixel((2.5f * density).roundToInt(), (2.5f * density).roundToInt())

        assertThat(Color.red(frame)).isGreaterThan(150)
        assertThat(Color.green(frame)).isLessThan(60)
        assertThat(Color.blue(frame)).isLessThan(60)
        assertThat(inside).isEqualTo(Color.WHITE)
    }
}
