package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareScrimTest {
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)
    private val nearBottom = WalkShareRect(x = 18.0, y = 600.0, width = 300.0, height = 100.0)
    private val nearTop = WalkShareRect(x = 18.0, y = 40.0, width = 300.0, height = 100.0)
    private val middle = WalkShareRect(x = 18.0, y = 350.0, width = 300.0, height = 100.0)
    private val feather = 100.0 * WalkShareScrim.FEATHER

    @Test
    fun figuresNearTheBottomAreDarkenedFromTheBottomEdge() {
        val scrim = WalkShareScrim.under(nearBottom, canvas)

        assertThat(scrim.edge).isEqualTo(WalkShareScrim.Edge.BOTTOM)
        assertThat(scrim.band.minX).isEqualTo(0.0)
        assertThat(scrim.band.width).isEqualTo(canvas.width)
        assertThat(scrim.band.maxY).isEqualTo(canvas.height)
        assertThat(scrim.band.minY).isWithin(1e-9).of(600.0 - feather)
    }

    @Test
    fun figuresNearTheTopAreDarkenedFromTheTopEdge() {
        val scrim = WalkShareScrim.under(nearTop, canvas)

        assertThat(scrim.edge).isEqualTo(WalkShareScrim.Edge.TOP)
        assertThat(scrim.band.minY).isEqualTo(0.0)
        assertThat(scrim.band.maxY).isWithin(1e-9).of(140.0 + feather)
    }

    @Test
    fun figuresNearNeitherEdgeGetABandOfTheirOwnAndTheRestOfThePictureIsLeftAlone() {
        val scrim = WalkShareScrim.under(middle, canvas)

        assertThat(scrim.edge).isEqualTo(WalkShareScrim.Edge.MIDDLE)
        assertThat(scrim.band.minY).isWithin(1e-9).of(350.0 - feather)
        assertThat(scrim.band.maxY).isWithin(1e-9).of(450.0 + feather)
        assertThat(scrim.band.maxY).isLessThan(canvas.height * 0.75)
    }

    /** A ramp that ran on through the figures left the name at their top on a fifth of the darkness. */
    @Test
    fun itIsDarkestAcrossTheWholeOfTheFiguresAndFadesOnlyOutsideThem() {
        for (box in listOf(nearBottom, nearTop, middle)) {
            val scrim = WalkShareScrim.under(box, canvas)
            val stops = scrim.stops()
            val top = (box.minY - scrim.band.minY) / scrim.band.height
            val bottom = (box.maxY - scrim.band.minY) / scrim.band.height

            assertThat(stops.maxOf { it.alpha }).isWithin(1e-9).of(WalkShareScrim.STRENGTH)
            for (tenth in 0..10) {
                val location = top + (bottom - top) * tenth / 10.0
                assertThat(darkness(stops, location)).isWithin(1e-6).of(WalkShareScrim.STRENGTH)
            }
            assertThat(stops.map { it.location }).isInOrder()
            when (scrim.edge) {
                WalkShareScrim.Edge.BOTTOM -> {
                    assertThat(stops.first().alpha).isEqualTo(0.0)
                    assertThat(stops.map { it.alpha }).isInOrder()
                }
                WalkShareScrim.Edge.TOP -> {
                    assertThat(stops.last().alpha).isEqualTo(0.0)
                    assertThat(stops.map { it.alpha }).isInOrder(Comparator.reverseOrder<Double>())
                }
                WalkShareScrim.Edge.MIDDLE -> {
                    assertThat(stops.first().alpha).isEqualTo(0.0)
                    assertThat(stops.last().alpha).isEqualTo(0.0)
                }
            }
        }
    }

    @Test
    fun itNeverReachesPastTheCard() {
        for (box in listOf(
            WalkShareRect(18.0, 380.0, 300.0, 340.0),
            WalkShareRect(18.0, 10.0, 300.0, 700.0),
            WalkShareRect(18.0, 200.0, 300.0, 400.0)
        )) {
            val scrim = WalkShareScrim.under(box, canvas)
            assertThat(scrim.band.minY).isAtLeast(0.0)
            assertThat(scrim.band.maxY).isAtMost(canvas.height)
        }
    }

    @Test
    fun atItsDarkestEvenWhiteComesDownToTheLegibleGround() {
        val white = 1.0
        val darkened = white * (1.0 - WalkShareScrim.STRENGTH)

        assertThat(darkened).isWithin(1e-9).of(WalkShareScrim.LEGIBLE_GROUND)
    }

    /** The darkness at [location], between the stops either side of it. */
    private fun darkness(stops: List<WalkShareScrim.Stop>, location: Double): Double {
        val after = stops.indexOfFirst { it.location >= location }
        return when {
            after < 0 -> stops.last().alpha
            after == 0 || stops[after].location <= stops[after - 1].location -> stops[after].alpha
            else -> {
                val before = stops[after - 1]
                val along = (location - before.location) / (stops[after].location - before.location)
                before.alpha + (stops[after].alpha - before.alpha) * along
            }
        }
    }
}
