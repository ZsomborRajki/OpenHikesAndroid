package app.openhikes.core.map

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The MapLibre layers the hiking-routes layer asks for: Waymarked Trails' figures of slippy zoom
 * `Z` at camera zooms `[Z - 1, Z)`, a tile pixel a dp, as the 256-pixel raster layer it replaces
 * showed them.
 */
class HikingRoutesRenderPlanTest {
    private val layers = HikingRoutesRenderPlan.strokeLayers

    /** Every network set a line can carry, and which colors stroke it from the bottom up at [cameraZoom]. */
    private fun colorsAt(cameraZoom: Float, networks: RouteNetworkSet): List<Long> = layers
        .filter { cameraZoom >= it.minZoom && cameraZoom < it.maxZoom && networks.bits in it.networkMasks }
        .map { it.color }

    @Test
    fun eachCameraZoomDrawsTheFiguresOfTheSlippyZoomOneDeeper() {
        for (cameraZoom in 6..20) {
            val slippy = cameraZoom + HikingRoutesRenderPlan.SLIPPY_ZOOM_OFFSET
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                val expected = HikingRoutesStyle.strokes(slippy).filter { it.draws(networks) }.map { it.color }
                assertThat(colorsAt(cameraZoom + 0.5f, networks)).containsExactlyElementsIn(expected).inOrder()
            }
        }
    }

    @Test
    fun nothingIsDrawnShallowerThanCameraZoomSixAndTheDeepestBandHasNoEnd() {
        assertThat(layers.minOf { it.minZoom }).isEqualTo(6f)
        assertThat(HikingRoutesRenderPlan.minimumCameraZoom).isEqualTo(6)
        assertThat(layers.maxOf { it.maxZoom }).isEqualTo(HikingRoutesRenderPlan.MAX_LAYER_ZOOM)
        assertThat(colorsAt(5.9f, RouteNetworkSet.INTERNATIONAL)).isEmpty()
    }

    @Test
    fun aLineIsAsWideInDpAsItsStrokeIsInTilePixels() {
        val national = layers.first { it.minZoom == 13f && it.networkMasks == listOf(4, 5, 6, 7, 12, 13, 14, 15) }
        assertThat(national.widthDp).isEqualTo(6f)
        assertThat(national.dashInWidths).isNull()
    }

    /** MapLibre measures a dash in widths of its line, Waymarked Trails in tile pixels. */
    @Test
    fun aRegionalRouteAlongANationalOneIsDottedInWidthsOfItsLine() {
        val dotted = layers.filter { it.dashInWidths != null }
        assertThat(dotted).isNotEmpty()
        val atTwelve = dotted.single { it.minZoom == 11f }
        assertThat(atTwelve.widthDp).isEqualTo(3f)
        assertThat(atTwelve.dashInWidths).containsExactly(1f / 3f, 7f / 3f).inOrder()
        val regionalAndNational = (RouteNetworkSet.REGIONAL + RouteNetworkSet.NATIONAL).bits
        assertThat(atTwelve.networkMasks).contains(regionalAndNational)
        assertThat(atTwelve.networkMasks).doesNotContain(RouteNetworkSet.REGIONAL.bits)
    }

    @Test
    fun layerIdsAreUniqueAndTheyStackInStyleOrder() {
        val all = layers.map { it.id } + HikingRoutesRenderPlan.signLayers.map { it.id }
        assertThat(all.toSet()).hasSize(all.size)
        assertThat(layers.zipWithNext().all { (lower, upper) -> lower.minZoom <= upper.minZoom }).isTrue()
    }

    @Test
    fun onlyTheLongRoutesAreSignedFromFarOutAndEveryRouteFromCameraZoomTwelve() {
        val signs = HikingRoutesRenderPlan.signLayers
        assertThat(signs.map { it.minimumNetwork }).containsExactly(
            RouteNetwork.INTERNATIONAL,
            RouteNetwork.NATIONAL,
            RouteNetwork.REGIONAL,
            RouteNetwork.LOCAL
        ).inOrder()
        assertThat(signs.map { it.minZoom }).containsExactly(6f, 8f, 9f, 12f).inOrder()
        assertThat(signs.zipWithNext().all { (shallower, deeper) -> shallower.maxZoom == deeper.minZoom }).isTrue()
        assertThat(signs.last().maxZoom).isEqualTo(HikingRoutesRenderPlan.MAX_LAYER_ZOOM)
    }

    /**
     * MapLibre hides two icons whose padded boxes meet, so each sign is padded by half the margin
     * the squares keep between any two, less its rim: none the squares placed is hidden.
     */
    @Test
    fun aSignIsPaddedByHalfTheMarginTheSquaresKeepLessItsRim() {
        for (layer in HikingRoutesRenderPlan.signLayers) {
            val slippy = layer.minZoom.toInt() + HikingRoutesRenderPlan.SLIPPY_ZOOM_OFFSET
            val margin = HikingRoutesStyle.waymarkRule(slippy).margin
            val rim = HikingRouteSignRenderer.EDGE_DP
            assertThat(2 * (layer.paddingDp + rim)).isWithin(1e-6f).of(margin.toFloat())
        }
        val regional = HikingRoutesRenderPlan.signLayers.single { it.minimumNetwork == RouteNetwork.REGIONAL }
        assertThat(regional.paddingDp).isEqualTo(4f)
    }
}
