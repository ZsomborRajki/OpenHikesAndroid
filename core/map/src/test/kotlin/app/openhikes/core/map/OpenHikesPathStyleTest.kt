package app.openhikes.core.map

import app.openhikes.core.common.vectortile.OpenHikesPathDash
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.expressions.value.LineCap

class OpenHikesPathStyleTest {
    @Test
    fun drawsEveryPatternInALayerOfItsOwn() {
        assertThat(OpenHikesPathStyle.DASHES.keys).containsExactlyElementsIn(OpenHikesPathDash.entries)
        assertThat(OpenHikesPathDash.entries.map(OpenHikesPathStyle::layerId)).containsNoDuplicates()
        // Two patterns drawn alike would tell the hiker nothing.
        assertThat(OpenHikesPathStyle.DASHES.values.map { it.map(Number::toDouble) }).containsNoDuplicates()
        assertThat(OpenHikesPathStyle.cap(OpenHikesPathDash.STEPS)).isEqualTo(LineCap.Butt)
    }

    @Test
    fun tellsTracksStepsAndClosedWaysApartByWidthAsWellAsColor() {
        val zooms = OpenHikesPathStyle.WIDTH_ZOOMS.indices
        val allWidths = listOf(
            OpenHikesPathStyle.PATH_WIDTHS,
            OpenHikesPathStyle.TRACK_WIDTHS,
            OpenHikesPathStyle.STEPS_WIDTHS
        )
        for (widths in allWidths) {
            assertThat(widths).hasSize(OpenHikesPathStyle.WIDTH_ZOOMS.size)
            assertThat(widths).isInStrictOrder()
        }
        for (zoom in zooms.drop(1)) {
            assertThat(OpenHikesPathStyle.TRACK_WIDTHS[zoom]).isGreaterThan(OpenHikesPathStyle.PATH_WIDTHS[zoom])
            assertThat(OpenHikesPathStyle.STEPS_WIDTHS[zoom]).isGreaterThan(OpenHikesPathStyle.TRACK_WIDTHS[zoom])
        }
        assertThat(OpenHikesPathStyle.CLOSED_WIDTH_SCALE).isLessThan(1f)
    }

    @Test
    fun keepsTheBandAndTheCasingsInsideEachPalette() {
        for (palette in listOf(OpenHikesCartoLightPalette, OpenHikesTerrainLightPalette, OpenHikesDarkPalette)) {
            assertThat(palette.pathBandOpacity).isIn(Range.open(0f, 1f))
            assertThat(palette.footpathClosed).isNotEqualTo(palette.footpath)
            assertThat(palette.trackClosed).isNotEqualTo(palette.track)
            assertThat(palette.cyclewayClosed).isNotEqualTo(palette.cycleway)
            assertThat(palette.bridlewayClosed).isNotEqualTo(palette.bridleway)
        }
    }
}
