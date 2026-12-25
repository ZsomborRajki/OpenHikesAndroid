package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Test

class ReliefShadingTest {
    private val lightLook = ReliefShading.Look.LIGHT

    private fun syntheticHeights(
        side: Int = 32,
        margin: Int = 4,
        metersPerSample: Float = 12f,
        heightAt: (Int, Int) -> Float
    ): ReliefHeights {
        val width = side + 2 * margin
        val values = FloatArray(width * width)
        for (row in 0 until width) {
            for (col in 0 until width) {
                values[row * width + col] = heightAt(col, row)
            }
        }
        return ReliefHeights(
            tile = TileAddress(z = 13, x = 4390, y = 2857),
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { metersPerSample }
        )
    }

    private fun slope(east: Float = 0f, south: Float = 0f): ReliefHeights =
        syntheticHeights { col, row -> 1000f + col * east + row * south }

    private fun middlePixel(heights: ReliefHeights, look: ReliefShading.Look = lightLook): IntArray {
        val rgba = ReliefShading.renderPremultipliedRgba(heights, look)
        val mid = (heights.width / 2 * heights.width + heights.width / 2) * 4
        return IntArray(4) { rgba[mid + it].toInt() and 0xFF }
    }

    @Test
    fun levelGroundTakesNoTintAtAll() {
        val level = syntheticHeights { _, _ -> 640f }
        val rgba = ReliefShading.renderPremultipliedRgba(level, lightLook)
        assertThat(rgba.all { it == 0.toByte() }).isTrue()
        val grid = ReliefShading.light(level, lightLook)
        val mid = level.width / 2 * level.width + level.width / 2
        assertThat(grid.shade[mid]).isEqualTo(0f)
        assertThat(grid.steep[mid]).isEqualTo(0f)
    }

    @Test
    fun northWestSlopeIsLitAndSouthEastSlopeIsShadowed() {
        val lit = slope(east = 8f, south = 8f)
        val shaded = slope(east = -8f, south = -8f)
        val litMid = ReliefShading.light(lit, lightLook)
        val shadedMid = ReliefShading.light(shaded, lightLook)
        val idx = lit.width / 2 * lit.width + lit.width / 2

        assertThat(litMid.shade[idx]).isGreaterThan(0.3f)
        assertThat(shadedMid.shade[idx]).isLessThan(-0.3f)

        val lightPx = middlePixel(lit)
        val shadowPx = middlePixel(shaded)
        assertThat(lightPx[3]).isGreaterThan(40)
        assertThat(shadowPx[3]).isGreaterThan(40)
        assertThat(lightPx[0]).isGreaterThan(200 * lightPx[3] / 255)
        assertThat(shadowPx[0]).isLessThan(60 * shadowPx[3] / 255)
    }

    @Test
    fun shadowDeepensMonotonicallyToKneeLimitAndGentleSlopesStandOut() {
        val rises = listOf(1f, 3f, 8f, 20f, 80f)
        val opacities = rises.map { rise -> middlePixel(slope(east = -rise, south = -rise))[3] }
        assertThat(opacities).isInOrder()
        assertThat(opacities[0]).isLessThan(opacities[2])
        assertThat(opacities[2]).isLessThan(opacities[4])
        val limit = (lightLook.shadow.strength + lightLook.steepness) * 255.0
        assertThat(opacities[4].toDouble()).isAtMost(limit + 1.0)

        val gentle = middlePixel(slope(east = -3f, south = -3f))[3]
        val plain = middlePixel(slope(east = -3f, south = -3f), lightLook.copy(knee = 0.0))[3]
        assertThat(gentle).isGreaterThan(plain)
    }

    @Test
    fun darkLookUsesWarmThinnerHighlightAndMatchesExaggeration() {
        val dark = ReliefShading.Look.DARK
        val darkLightPx = middlePixel(slope(east = 8f, south = 8f), dark)
        val darkShadowPx = middlePixel(slope(east = -8f, south = -8f), dark)
        val lightMapPx = middlePixel(slope(east = 8f, south = 8f), lightLook)

        assertThat(darkLightPx[3]).isGreaterThan(10)
        assertThat(darkShadowPx[3]).isGreaterThan(40)
        assertThat(darkLightPx[3]).isLessThan(lightMapPx[3])
        assertThat(darkLightPx[0]).isGreaterThan(darkLightPx[2])
        assertThat(dark.light.strength).isLessThan(0.25)
        assertThat(ReliefShading.Look.DARK_OVERLAY.light.strength).isLessThan(dark.light.strength)
    }

    @Test
    fun exaggerationAndUnknownGroundAndTileSeams() {
        assertThat(lightLook.exaggerationAtZoom(11)).isGreaterThan(lightLook.exaggerationAtZoom(13))
        assertThat(lightLook.exaggerationAtZoom(13)).isGreaterThan(lightLook.exaggerationAtZoom(15))
        assertThat(lightLook.exaggerationAtZoom(15)).isEqualTo(lightLook.exaggerationAtZoom(19))

        val withHole = syntheticHeights { col, row -> if (col == 20 && row == 20) Float.NaN else 1000f + col * 8f }
        val holeGrid = ReliefShading.light(withHole, lightLook)
        val w = withHole.width
        assertThat(holeGrid.shade[0].isNaN()).isTrue()
        assertThat(holeGrid.shade[20 * w + 20].isNaN()).isTrue()
        assertThat(holeGrid.shade[20 * w + 21].isNaN()).isTrue()
        assertThat(holeGrid.shade[25 * w + 25].isNaN()).isFalse()

        val rugged: (Double, Double) -> Double = { lat, lon ->
            1500.0 + 600.0 * sin(lat * 900.0) * cos(lon * 700.0)
        }
        val west = TileAddress(z = 13, x = 4390, y = 2857)
        val east = TileAddress(z = west.z, x = west.x + 1, y = west.y)
        val left = checkNotNull(ReliefHeights.sample(west, ReliefHeightsTest.buildSquares(west, rugged)))
        val right = checkNotNull(ReliefHeights.sample(east, ReliefHeightsTest.buildSquares(east, rugged)))
        val leftLight = ReliefShading.light(left, lightLook)
        val rightLight = ReliefShading.light(right, lightLook)
        for (offset in -2..1) {
            for (row in left.margin until left.margin + left.side step 16) {
                val here = leftLight.shade[row * left.width + left.margin + left.side + offset]
                val there = rightLight.shade[row * right.width + right.margin + offset]
                assertThat(here).isWithin(0.001f).of(there)
            }
        }
    }
}
