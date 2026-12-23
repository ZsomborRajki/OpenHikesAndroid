package app.openhikes.core.ui.components

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.ElevationChartShade.Band
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteShade
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ElevationChartShadeBandsTest {
    private val resources: Resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun eachShadeHasItsColumnsTogetherAndTwoThatMeetShareAnEdge() {
        val columns = shadeColumns(
            bands = listOf(
                Band(0.0, 0.3337, RouteShade.EASY),
                Band(0.3337, 0.5, null),
                Band(0.5, 1.0, RouteShade.EASY)
            ),
            widthPx = 100f
        )

        assertThat(columns).containsExactly(
            RouteShade.EASY,
            listOf(0f..33f, 50f..100f),
            null,
            listOf(33f..50f)
        )
    }

    @Test
    fun thousandsOfBandsAreNoMoreColumnsThanThePlotHasPixels() {
        val count = 5_000
        val shades = listOf(RouteShade.EASIEST, RouteShade.HARD, null)
        val bands = List(count) { index ->
            Band(index.toDouble() / count, (index + 1.0) / count, shades[index % shades.size])
        }

        val columns = shadeColumns(bands, widthPx = 300f)

        assertThat(columns.keys).containsExactlyElementsIn(shades)
        val ranges = columns.values.flatten().sortedBy { it.start }
        assertThat(ranges.size).isAtMost(300)
        assertThat(ranges.first().start).isEqualTo(0f)
        assertThat(ranges.last().endInclusive).isEqualTo(300f)
        ranges.zipWithNext { one, next -> assertThat(next.start).isEqualTo(one.endInclusive) }
    }

    @Test
    fun steepnessIsSaidInPercentAndDifficultyByItsGrade() {
        assertThat(words(RouteColoring.ELEVATION, RouteShade.EASIEST)).isEqualTo("Grade from 0 to 10%")
        assertThat(words(RouteColoring.ELEVATION, RouteShade.HARDER)).isEqualTo("Grade from 30 to 40%")
        assertThat(words(RouteColoring.ELEVATION, RouteShade.HARDEST)).isEqualTo("Grade of 40% or more")
        assertThat(words(RouteColoring.DIFFICULTY, RouteShade.HARDEST)).isEqualTo("Difficult Alpine Hiking")
    }

    @Test
    fun aStretchWithNoShadeSaysNothing() {
        RouteColoring.entries.forEach { assertThat(words(it, shade = null)).isNull() }
        assertThat(words(RouteColoring.OFF, RouteShade.EASY)).isNull()
    }

    private fun words(coloring: RouteColoring, shade: RouteShade?): String? = shadeWords(resources, coloring, shade)
}
