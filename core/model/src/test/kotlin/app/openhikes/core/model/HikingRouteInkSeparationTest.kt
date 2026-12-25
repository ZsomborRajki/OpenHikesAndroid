package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Test

/** Compare the actual inks, including the zoom where local routes first appear. */
class HikingRouteInkSeparationTest {
    private val networks = listOf(
        RouteNetworkSet.LOCAL,
        RouteNetworkSet.REGIONAL,
        RouteNetworkSet.NATIONAL,
        RouteNetworkSet.INTERNATIONAL
    )

    @Test
    fun allFourNetworksStayAtLeastTwentyDeltaEApartAtEverySharedZoom() {
        for (band in HikingRoutesStyle.strokeBands) {
            val strokes = HikingRoutesStyle.strokes(band.first)
            val inks = networks.mapNotNull { network -> strokes.lastOrNull { it.draws(network) }?.color }
            if (inks.size != networks.size) continue
            for (vision in Vision.entries) {
                val colors = inks.map(vision::lab)
                val smallest = colors.indices.drop(1).minOf { i ->
                    colors.take(i).minOf { other -> difference(colors[i], other) }
                }
                assertWithMessage("zoom ${band.first}, $vision").that(smallest).isAtLeast(20.0)
            }
        }
        assertThat(HikingRoutesStyle.signFrame(RouteNetwork.LOCAL))
            .isEqualTo(HikingRoutesStyle.strokes(12).last { it.draws(RouteNetworkSet.LOCAL) }.color)
    }

    @Test
    fun theSimulationReproducesTheMeasurementsForTheFormerPurpleAgainstBlue() {
        val expected = listOf(11.0, 5.3, 9.2)
        Vision.entries.forEachIndexed { index, vision ->
            val previous = difference(vision.lab(0xFF7D31C6), vision.lab(0xFF152EEC))
            assertThat(previous).isWithin(0.05).of(expected[index])
        }
    }

    private data class Lab(val lightness: Double, val a: Double, val b: Double)

    /** Machado et al. (2009), full severity, applied to linear sRGB before conversion to Lab D65. */
    private enum class Vision {
        TYPICAL,
        PROTANOPIA,
        DEUTERANOPIA;

        fun lab(argb: Long): Lab {
            fun channel(shift: Int): Double {
                val value = (argb shr shift and 255L) / 255.0
                return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
            }
            val red = channel(16)
            val green = channel(8)
            val blue = channel(0)
            fun mix(r: Double, g: Double, b: Double) = (r * red + g * green + b * blue).coerceIn(0.0, 1.0)
            val (r, g, b) = when (this) {
                TYPICAL -> Triple(red, green, blue)
                PROTANOPIA -> Triple(
                    mix(0.152286, 1.052583, -0.204868),
                    mix(0.114503, 0.786281, 0.099216),
                    mix(-0.003882, -0.048116, 1.051998)
                )
                DEUTERANOPIA -> Triple(
                    mix(0.367322, 0.860646, -0.227968),
                    mix(0.280085, 0.672501, 0.047413),
                    mix(-0.011820, 0.042940, 0.968881)
                )
            }
            fun axis(t: Double) = if (t > (6.0 / 29).pow(3)) Math.cbrt(t) else t * 841 / 108 + 4.0 / 29
            val x = axis((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047)
            val y = axis(0.2126729 * r + 0.7151522 * g + 0.0721750 * b)
            val z = axis((0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883)
            return Lab(116 * y - 16, 500 * (x - y), 200 * (y - z))
        }
    }

    /** CIEDE2000 with unit weights for these chromatic inks. Angles below are in degrees. */
    private fun difference(first: Lab, second: Lab): Double {
        fun ratio(c: Double) = sqrt(c.pow(7) / (c.pow(7) + 25.0.pow(7)))
        val chroma = (hypot(first.a, first.b) + hypot(second.a, second.b)) / 2
        val scale = 1 + 0.5 * (1 - ratio(chroma))
        val c1 = hypot(scale * first.a, first.b)
        val c2 = hypot(scale * second.a, second.b)
        val meanC = (c1 + c2) / 2
        fun hue(color: Lab) = Math.toDegrees(atan2(color.b, scale * color.a))
        val deltaHue = (hue(second) - hue(first) + 540) % 360 - 180
        val meanHue = (hue(first) + deltaHue / 2 + 360) % 360
        fun cosine(angle: Double) = cos(Math.toRadians(angle))
        val t = 1 - 0.17 * cosine(meanHue - 30) + 0.24 * cosine(2 * meanHue) +
            0.32 * cosine(3 * meanHue + 6) - 0.20 * cosine(4 * meanHue - 63)
        val offset = ((first.lightness + second.lightness) / 2 - 50).pow(2)
        val light = (second.lightness - first.lightness) / (1 + 0.015 * offset / sqrt(20 + offset))
        val saturation = (c2 - c1) / (1 + 0.045 * meanC)
        val angle = 2 * sqrt(c1 * c2) * sin(Math.toRadians(deltaHue / 2)) / (1 + 0.015 * meanC * t)
        val rotation = 60 * exp(-((meanHue - 275) / 25).pow(2))
        val cross = -2 * ratio(meanC) * sin(Math.toRadians(rotation)) * saturation * angle
        return sqrt(light * light + saturation * saturation + angle * angle + cross)
    }
}
