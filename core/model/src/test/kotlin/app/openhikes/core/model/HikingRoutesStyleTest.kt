package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The hiking-routes look, zoom by zoom, as Waymarked Trails draws it: which networks are stroked,
 * which are stacked, and which routes get a sign (ported from the iOS app's `HikingRoutesStyleTests`).
 */
class HikingRoutesStyleTest {
    private fun isStroked(networks: RouteNetworkSet, zoom: Int): Boolean =
        HikingRoutesStyle.strokes(zoom).any { it.draws(networks) }

    @Test
    fun aRouteOutsideOpenStreetMapsSchemeIsDrawnAsALocalOne() {
        assertThat(RouteNetworkSet.of(RouteNetwork.OTHER)).isEqualTo(RouteNetworkSet.LOCAL)
        assertThat(RouteNetworkSet.of(RouteNetwork.INTERNATIONAL)).isEqualTo(RouteNetworkSet.INTERNATIONAL)
    }

    @Test
    fun aLocalRouteIsNotDrawnFromACountrysViewAndIsFromZoomTwelve() {
        for (zoom in listOf(7, 9, 10, 11)) {
            assertThat(isStroked(RouteNetworkSet.LOCAL, zoom)).isFalse()
        }
        for (zoom in listOf(12, 13, 14, 18)) {
            assertThat(isStroked(RouteNetworkSet.LOCAL, zoom)).isTrue()
        }
        assertThat(HikingRoutesStyle.isDrawn(RouteNetworkSet.LOCAL, RouteSquareLevel.REGION)).isFalse()
        assertThat(HikingRoutesStyle.isDrawn(RouteNetworkSet.LOCAL, RouteSquareLevel.AREA)).isTrue()
        assertThat(HikingRoutesStyle.isDrawn(RouteNetworkSet.REGIONAL, RouteSquareLevel.REGION)).isTrue()
    }

    @Test
    fun aRegionalRouteIsDrawnFromZoomTenAndTheLongRoutesAtEveryZoom() {
        assertThat(isStroked(RouteNetworkSet.REGIONAL, 9)).isFalse()
        assertThat(isStroked(RouteNetworkSet.REGIONAL, 10)).isTrue()
        for (zoom in 7..18) {
            assertThat(isStroked(RouteNetworkSet.NATIONAL, zoom)).isTrue()
            assertThat(isStroked(RouteNetworkSet.INTERNATIONAL, zoom)).isTrue()
        }
    }

    @Test
    fun routesThatShareAWayAreStackedTheMoreImportantWiderAndUnderneath() {
        val shared = RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.NATIONAL
        val strokes = HikingRoutesStyle.strokes(12).filter { it.draws(shared) }
        assertThat(strokes).hasSize(2)
        assertThat(strokes.first().width).isGreaterThan(strokes.last().width)
        assertThat(HikingRoutesStyle.widestStroke(12)).isAtLeast(strokes.first().width)
    }

    @Test
    fun aRegionalRouteAlongANationalOneIsDotsOnIt() {
        val strokes = HikingRoutesStyle.strokes(12)
        val shared = RouteNetworkSet.REGIONAL + RouteNetworkSet.NATIONAL
        val dotted = strokes.filter { it.draws(shared) && it.dash.isNotEmpty() }
        val alone = strokes.filter { it.draws(RouteNetworkSet.REGIONAL) }.map { it.dash }
        assertThat(dotted).hasSize(1)
        assertThat(alone).containsExactly(emptyList<Double>())
    }

    @Test
    fun onlyTheLongRoutesGetASignUntilZoomThirteenAndFromThereEveryRouteDoes() {
        assertThat(HikingRoutesStyle.waymarkRule(8).minimumNetwork).isEqualTo(RouteNetwork.INTERNATIONAL)
        assertThat(HikingRoutesStyle.waymarkRule(9).minimumNetwork).isEqualTo(RouteNetwork.NATIONAL)
        for (zoom in 10..12) {
            assertThat(HikingRoutesStyle.waymarkRule(zoom).minimumNetwork).isEqualTo(RouteNetwork.REGIONAL)
        }
        for (zoom in listOf(13, 14, 18)) {
            assertThat(HikingRoutesStyle.waymarkRule(zoom).minimumNetwork).isEqualTo(RouteNetwork.LOCAL)
        }
    }

    @Test
    fun theSameSignStandsFurtherApartThanAnyTwoSignsDoAtEveryZoom() {
        for (zoom in 7..18) {
            val rule = HikingRoutesStyle.waymarkRule(zoom)
            assertThat(rule.repeatDistance).isGreaterThan(rule.margin)
            assertThat(rule.spacing).isGreaterThan(rule.repeatDistance)
        }
    }

    /** Each band is one set of map layers, so a band must never straddle a change of strokes or signs. */
    @Test
    fun bandsCoverEveryDrawnZoomOnceAndKeepOneLookEach() {
        for (bands in listOf(HikingRoutesStyle.strokeBands, HikingRoutesStyle.waymarkBands)) {
            assertThat(bands.first().first).isEqualTo(RouteSquareLevel.MINIMUM_ZOOM)
            bands.zipWithNext { shallower, deeper -> assertThat(deeper.first).isEqualTo(shallower.last + 1) }
        }
        for (band in HikingRoutesStyle.strokeBands) {
            val zooms = band.first..minOf(band.last, 20)
            assertThat(zooms.map { HikingRoutesStyle.strokes(it) }.toSet()).hasSize(1)
        }
        for (band in HikingRoutesStyle.waymarkBands) {
            val zooms = band.first..minOf(band.last, 20)
            assertThat(zooms.map { HikingRoutesStyle.waymarkRule(it) }.toSet()).hasSize(1)
        }
    }

    @Test
    fun aSignIsFramedInItsNetworksColour() {
        assertThat(HikingRoutesStyle.signFrame(RouteNetwork.INTERNATIONAL)).isEqualTo(0xFFB20303)
        assertThat(HikingRoutesStyle.signFrame(RouteNetwork.OTHER))
            .isEqualTo(HikingRoutesStyle.signFrame(RouteNetwork.LOCAL))
    }
}
