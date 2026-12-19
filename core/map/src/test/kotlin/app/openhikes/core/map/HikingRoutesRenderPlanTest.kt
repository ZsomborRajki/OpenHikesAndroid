package app.openhikes.core.map

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

    /**
     * The fixture was written from this plan before the dark maps' casing came in: a light map
     * still draws exactly those layers, with the same ids, zooms, filters, colors, widths and dashes.
     */
    @Test
    fun overALightMapTheLinesAreWaymarkedTrailsOwnAsTheyWereBeforeTheCasing() {
        val overLight = HikingRoutesRenderPlan.linesOver(mapIsDark = false)
        assertThat(overLight.casings).isEmpty()
        assertThat(overLight.strokes).isEqualTo(layers)
        assertThat(overLight.strokes.map(::describe))
            .containsExactlyElementsIn(fixtureLines("HikingRoutesOverLightMap.txt"))
            .inOrder()
    }

    @Test
    fun overADarkMapEachBandIsCasedUnderItsStrokesOneDpPastTheWidestOnEachSide() {
        val overDark = HikingRoutesRenderPlan.linesOver(mapIsDark = true)
        val bands = layers.map { it.minZoom to it.maxZoom }.distinct()
        assertThat(overDark.casings.map { it.minZoom to it.maxZoom }).containsExactlyElementsIn(bands).inOrder()
        assertThat((overDark.casings.map { it.id } + overDark.strokes.map { it.id }).toSet())
            .hasSize(overDark.casings.size + overDark.strokes.size)
        for (casing in overDark.casings) {
            assertThat(casing.color).isEqualTo(HikingRoutesStyle.OverDarkMap.CASING)
            val bandStrokes = overDark.strokes.filter { it.minZoom == casing.minZoom }
            for ((mask, widthDp) in casing.widthDpByMask) {
                val widest = bandStrokes.filter { mask in it.networkMasks }.maxOf { it.widthDp }
                assertWithMessage("${casing.id}, networks $mask").that(widthDp).isWithin(1e-4f).of(widest + 2f)
            }
            assertThat(casing.masksByWidthDp.flatMap { it.second }).containsExactlyElementsIn(casing.widthDpByMask.keys)
        }
        // Camera zoom 13: an international line is cased to 11 dp, a national one to 8, a local
        // one to 4.5; a regional one is not cased.
        val close = overDark.casings.single { it.minZoom == 13f }
        assertThat(close.widthDpByMask[RouteNetworkSet.INTERNATIONAL.bits]).isEqualTo(11f)
        assertThat(close.widthDpByMask[RouteNetworkSet.NATIONAL.bits]).isEqualTo(8f)
        assertThat(close.widthDpByMask[RouteNetworkSet.LOCAL.bits]).isEqualTo(4.5f)
        assertThat(close.widthDpByMask).doesNotContainKey(RouteNetworkSet.REGIONAL.bits)
        assertThat(close.masksByWidthDp.map { it.first }).containsExactly(4.5f, 8f, 11f).inOrder()
    }

    @Test
    fun overADarkMapTheStrokesKeepTheirIdsAndOnlyTheSeeThroughShadowsGo() {
        val overDark = HikingRoutesRenderPlan.linesOver(mapIsDark = true).strokes
        val shadows = layers.filter { it.color ushr 24 != 0xFFL }
        assertThat(shadows.map { it.id }).containsExactly(
            "openhikes-hiking-routes-z13-3",
            "openhikes-hiking-routes-z14-0",
            "openhikes-hiking-routes-z14-4"
        )
        assertThat(overDark).containsExactlyElementsIn(layers - shadows.toSet()).inOrder()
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

    /** A stroke layer as the fixture writes it: every property MapLibre is handed for it. */
    private fun describe(layer: HikingRouteStrokeLayer): String {
        val dash = layer.dashInWidths?.joinToString(",") ?: "solid"
        val color = layer.color.toString(radix = 16).uppercase().padStart(length = 8, padChar = '0')
        return "${layer.id} zooms=${layer.minZoom}..${layer.maxZoom} " +
            "networks=${layer.networkMasks.joinToString(",")} color=#$color width=${layer.widthDp} dash=$dash"
    }

    private fun fixtureLines(name: String): List<String> {
        val path = "/fixtures/hikingroutes/$name"
        val stream = requireNotNull(javaClass.getResourceAsStream(path)) { "Missing fixture $path" }
        return stream.bufferedReader().use { reader -> reader.readLines() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
    }
}
