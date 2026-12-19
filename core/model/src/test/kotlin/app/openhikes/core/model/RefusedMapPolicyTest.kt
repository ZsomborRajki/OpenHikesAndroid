package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RefusedMapPolicyTest {
    private val osm = MapBasemapDecision(chosenStyleId = MapStyleId.OSM_RASTER)
    private val refusedOsm = setOf(MapStyleId.OSM_RASTER)

    @Test
    fun theMapDrawnIsToldOfWhenItsServerRefusesIt() {
        val decision = RefusedMapPolicy.decide(osm, refusedOsm, MapBasemapSession())

        assertThat(decision.notice).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER))
        // Nothing drawn changes: the notice only offers the switch.
        assertThat(decision.displayedStyleId).isEqualTo(MapStyleId.OSM_RASTER)
        assertThat(decision.chosenStyleId).isEqualTo(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aMapThatLoadsIsToldNothing() {
        assertThat(RefusedMapPolicy.decide(osm, emptySet(), MapBasemapSession())).isEqualTo(osm)
    }

    @Test
    fun aRefusedMapThatIsNotDrawnIsToldNothing() {
        val liberty = MapBasemapDecision(chosenStyleId = MapStyleId.OPENFREEMAP)
        assertThat(RefusedMapPolicy.decide(liberty, refusedOsm, MapBasemapSession())).isEqualTo(liberty)

        // The downloaded map stands in for the chosen one: that is what is drawn, and it loads.
        val standingIn = MapBasemapDecision(
            chosenStyleId = MapStyleId.OSM_RASTER,
            displayedStyleId = OfflineBasemapPolicy.DOWNLOADED_MAP_STYLE_ID
        )
        assertThat(RefusedMapPolicy.decide(standingIn, refusedOsm, MapBasemapSession())).isEqualTo(standingIn)
    }

    @Test
    fun anOfflineNoticeGoesFirst() {
        val offer = osm.copy(notice = MapBasemapNotice.OfferDownloadedMap(MapStyleId.OSM_RASTER))

        assertThat(RefusedMapPolicy.decide(offer, refusedOsm, MapBasemapSession())).isEqualTo(offer)
    }

    @Test
    fun aNoticeTheHikerClosedStaysClosedForThatMapOnly() {
        val closed = MapBasemapSession(dismissedNotices = setOf(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER)))

        assertThat(RefusedMapPolicy.decide(osm, refusedOsm, closed).notice).isNull()

        val thunderforest = MapBasemapDecision(chosenStyleId = MapStyleId.THUNDERFOREST_OUTDOORS)
        val decision = RefusedMapPolicy.decide(thunderforest, setOf(MapStyleId.THUNDERFOREST_OUTDOORS), closed)
        assertThat(decision.notice).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.THUNDERFOREST_OUTDOORS))
    }
}
