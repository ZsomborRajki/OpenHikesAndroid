package app.openhikes.core.model

import app.openhikes.core.model.ElevationChartShade.Band
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ElevationChartShadeTest {
    @Test
    fun stretchesThatMeetAreBandsThatMeet() {
        val bands = ElevationChartShade.bands(
            shades = listOf(shade(0.0, 250.0, RouteShade.EASIEST), shade(250.0, 1_000.0, RouteShade.HARD)),
            totalMeters = 1_000.0
        )

        assertThat(bands).containsExactly(
            Band(0.0, 0.25, RouteShade.EASIEST),
            Band(0.25, 1.0, RouteShade.HARD)
        ).inOrder()
    }

    @Test
    fun aStretchNothingWasMeasuredAlongKeepsTheHikesColor() {
        val bands = ElevationChartShade.bands(
            shades = listOf(shade(100.0, 400.0, RouteShade.EASY), shade(600.0, 800.0, RouteShade.HARDER)),
            totalMeters = 1_000.0
        )

        assertThat(bands).containsExactly(
            Band(0.0, 0.1, null),
            Band(0.1, 0.4, RouteShade.EASY),
            Band(0.4, 0.6, null),
            Band(0.6, 0.8, RouteShade.HARDER),
            Band(0.8, 1.0, null)
        ).inOrder()
    }

    @Test
    fun stretchesOfAnotherLineNeverOverlapOrRunPastTheGraph() {
        val bands = ElevationChartShade.bands(
            shades = listOf(
                shade(0.0, 600.0, RouteShade.EASY),
                shade(400.0, 900.0, RouteShade.HARD),
                shade(900.0, 1_500.0, RouteShade.HARDER),
                shade(1_500.0, 1_800.0, RouteShade.HARDEST)
            ),
            totalMeters = 1_000.0
        )

        assertThat(bands).containsExactly(
            Band(0.0, 0.6, RouteShade.EASY),
            Band(0.6, 0.9, RouteShade.HARD),
            Band(0.9, 1.0, RouteShade.HARDER)
        ).inOrder()
    }

    @Test
    fun neighborsOfOneShadeAreOneBand() {
        val bands = ElevationChartShade.bands(
            shades = listOf(shade(0.0, 500.0, RouteShade.EASY), shade(500.0, 1_000.0, RouteShade.EASY)),
            totalMeters = 1_000.0
        )

        assertThat(bands).containsExactly(Band(0.0, 1.0, RouteShade.EASY))
    }

    @Test
    fun nothingToColorIsNoBands() {
        val short = shade(0.0, 100.0, RouteShade.EASY)

        assertThat(ElevationChartShade.bands(emptyList(), 1_000.0)).isEmpty()
        assertThat(ElevationChartShade.bands(listOf(short), 0.0)).isEmpty()
        assertThat(ElevationChartShade.bands(listOf(short), Double.NaN)).isEmpty()
        assertThat(ElevationChartShade.bands(listOf(shade(2_000.0, 2_100.0, RouteShade.EASY)), 1_000.0)).isEmpty()
        assertThat(ElevationChartShade.bands(listOf(shade(300.0, 300.0, RouteShade.EASY)), 1_000.0)).isEmpty()
    }

    @Test
    fun aPointIsInTheBandItLiesInAndWhereTwoMeetInTheOneThatBegins() {
        val bands = ElevationChartShade.bands(
            shades = listOf(shade(0.0, 250.0, RouteShade.EASIEST), shade(250.0, 500.0, RouteShade.HARD)),
            totalMeters = 1_000.0
        )

        assertThat(ElevationChartShade.shadeAt(bands, 0.0)).isEqualTo(RouteShade.EASIEST)
        assertThat(ElevationChartShade.shadeAt(bands, 0.25)).isEqualTo(RouteShade.HARD)
        assertThat(ElevationChartShade.shadeAt(bands, 1.0)).isNull()
        assertThat(ElevationChartShade.shadeAt(emptyList(), 0.5)).isNull()
    }

    private fun shade(start: Double, end: Double, shade: RouteShade) =
        ElevationChartShade(meters = start..end, shade = shade)
}
