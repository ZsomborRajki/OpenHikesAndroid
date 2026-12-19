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
    fun overADarkMapEveryLineIsDrawnAsOverALightOneLessItsSeeThroughShadows() {
        for (zoom in 7..18) {
            val waymarked = HikingRoutesStyle.strokes(zoom)
            val overDark = HikingRoutesStyle.OverDarkMap.strokes(zoom)
            assertThat(overDark).containsExactlyElementsIn(waymarked.filter { it.isOpaque }).inOrder()
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                assertThat(overDark.any { it.draws(networks) }).isEqualTo(waymarked.any { it.draws(networks) })
            }
        }
        // The shadows under the local and regional lines from zoom 13 are the only see-through strokes.
        val seeThrough = (7..18).flatMap { zoom -> HikingRoutesStyle.strokes(zoom).filterNot { it.isOpaque } }
        assertThat(seeThrough.map { it.color }.toSet()).containsExactly(0x80565256, 0x80A76F0F)
        assertThat((7..12).flatMap { HikingRoutesStyle.OverDarkMap.strokes(it) })
            .containsExactlyElementsIn((7..12).flatMap { HikingRoutesStyle.strokes(it) })
    }

    @Test
    fun overADarkMapTheInternationalNationalAndLocalLinesAreCasedAndTheRegionalOnesNot() {
        fun casing(networks: RouteNetworkSet, zoom: Int) = HikingRoutesStyle.OverDarkMap.casingWidth(networks, zoom)
        val international = RouteNetworkSet.INTERNATIONAL
        val national = RouteNetworkSet.NATIONAL
        val regional = RouteNetworkSet.REGIONAL
        val local = RouteNetworkSet.LOCAL

        for (zoom in listOf(13, 14, 18)) {
            assertThat(casing(international, zoom)).isEqualTo(11.0)
            assertThat(casing(national, zoom)).isEqualTo(8.0)
            assertThat(casing(local, zoom)).isEqualTo(4.5)
            assertThat(casing(regional, zoom)).isNull()
            assertThat(casing(regional + local, zoom)).isNull()
            // A regional route's dots along a national one lie on the national line, which is cased.
            assertThat(casing(regional + national, zoom)).isEqualTo(8.0)
        }
        // A continent's threads.
        assertThat(casing(national, 7)).isWithin(1e-9).of(3.3)
        assertThat(casing(international + national, 8)).isEqualTo(4.0)
        // From a country's view a local route is not drawn, so it has nothing to be cased.
        assertThat(casing(local, 10)).isNull()
        assertThat(casing(regional, 10)).isNull()
        // At zoom 12 a local route is a hairline on its pale band, light enough on its own.
        assertThat(casing(local, 12)).isNull()
        // Along a national route that band ties with the blue line, which is drawn over it.
        assertThat(casing(local + national, 12)).isEqualTo(6.0)
        assertThat(casing(international + national, 12)).isEqualTo(9.0)
    }

    @Test
    fun aCasingReachesOneEdgePastItsLinesWidestStrokeOnEachSide() {
        val edge = HikingRoutesStyle.OverDarkMap.CASING_EDGE
        assertThat(edge).isEqualTo(1.0)
        for (zoom in 7..18) {
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                val width = HikingRoutesStyle.OverDarkMap.casingWidth(networks, zoom) ?: continue
                val widest = HikingRoutesStyle.OverDarkMap.strokes(zoom).filter {
                    it.draws(networks)
                }.maxOf { it.width }
                assertThat(width).isWithin(1e-9).of(widest + 2 * edge)
            }
        }
        assertThat(HikingRoutesStyle.OverDarkMap.CASING).isEqualTo(0xFFD9D6D1)
    }

    /** A casing is solid: under a line drawn only in dashes it would show through every gap. */
    @Test
    fun everyDashedStrokeLiesOnASolidOneAtLeastAsWideSoNoCasingShowsThroughItsGaps() {
        for (zoom in 7..18) {
            val strokes = HikingRoutesStyle.OverDarkMap.strokes(zoom)
            for (dashed in strokes.filter { it.dash.isNotEmpty() }) {
                for (networks in RouteNetworkSet.ALL_LINE_SETS.filter(dashed::draws)) {
                    val solid = strokes.filter { it.dash.isEmpty() && it.draws(networks) }
                    assertThat(solid.maxOf { it.width }).isAtLeast(dashed.width)
                }
            }
        }
    }

    @Test
    fun aSignIsFramedInItsNetworksColor() {
        assertThat(HikingRoutesStyle.signFrame(RouteNetwork.INTERNATIONAL)).isEqualTo(0xFFB20303)
        assertThat(HikingRoutesStyle.signFrame(RouteNetwork.OTHER))
            .isEqualTo(HikingRoutesStyle.signFrame(RouteNetwork.LOCAL))
    }
}
