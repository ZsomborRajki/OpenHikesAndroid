package app.openhikes.core.map

import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.style.BaseStyle

class MapStylePlanTest {
    @Test
    fun openHikesUsesCustomVectorLayersAndDrawsHikingRoutesOfflineAndOnline() {
        val offlinePlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(offlinePlan.usesOpenHikesVector).isTrue()
        assertThat(offlinePlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
        assertThat(offlinePlan.reliefStyle).isNull()
        // The OpenHikes map's names are written from glyphs drawn on the phone, never a font server.
        assertThat(offlinePlan.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat((offlinePlan.baseStyle as BaseStyle.Json).json)
            .contains("\"glyphs\":\"openhikes-glyphs://v1/{fontstack}/{range}.pbf\"")
        assertThat(offlinePlan.baseRasterTileUrl).isNull()
        assertThat(offlinePlan.showsHikingRoutes).isTrue()

        val onlinePlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(onlinePlan.usesOpenHikesVector).isTrue()
        assertThat(onlinePlan.showsHikingRoutes).isTrue()
    }

    @Test
    fun openHikesDarkTerrainAndTerrainDarkResolvePalettesAndReliefStyles() {
        val darkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_DARK, showsHikingRoutes = false),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(darkPlan.usesOpenHikesVector).isTrue()
        assertThat(darkPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(darkPlan.reliefStyle).isNull()
        assertThat(darkPlan.showsHikingRoutes).isFalse()

        val terrainPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(terrainPlan.usesOpenHikesVector).isTrue()
        assertThat(terrainPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.TERRAIN_LIGHT)
        assertThat(terrainPlan.reliefStyle).isEqualTo(MapReliefStyle.LIGHT)

        val terrainDarkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(terrainDarkPlan.usesOpenHikesVector).isTrue()
        assertThat(terrainDarkPlan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
        assertThat(terrainDarkPlan.reliefStyle).isEqualTo(MapReliefStyle.DARK)
    }

    @Test
    fun openFreeMapUsesRemoteStyleWhenOnlineAndEmptyWhenOffline() {
        val online = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = false),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(online.usesOpenHikesVector).isFalse()
        assertThat(online.baseStyle).isEqualTo(BaseStyle.Uri(OPENFREEMAP_LIBERTY_STYLE_URL))
        assertThat(online.baseRasterTileUrl).isNull()
        assertThat(online.showsHikingRoutes).isFalse()

        val offline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENFREEMAP, showsHikingRoutes = true),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(offline.baseStyle).isEqualTo(BaseStyle.Empty)
        assertThat(offline.showsHikingRoutes).isTrue()
    }

    @Test
    fun osmRasterResolvesItsRasterUrlOnlyWhenAllowed() {
        val osmOnline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER, showsHikingRoutes = true),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(osmOnline.usesOpenHikesVector).isFalse()
        assertThat(osmOnline.baseStyle).isEqualTo(OpenHikesGlyphs.baseStyle)
        assertThat(osmOnline.baseRasterTileUrl).isNotEqualTo(MapStyleCatalog.OSM_RASTER_URL_TEMPLATE)
        assertThat(osmOnline.baseRasterTileUrl?.substringBefore('#')).isEqualTo(MapStyleCatalog.OSM_RASTER_URL_TEMPLATE)
        assertThat(osmOnline.baseRasterMaxZoom).isEqualTo(19)
        assertThat(osmOnline.showsHikingRoutes).isTrue()

        val osmOffline = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet()
        )
        assertThat(osmOffline.baseRasterTileUrl).isNull()

        val osmAlreadyDrawn = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OSM_RASTER),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = setOf(MapStyleId.OSM_RASTER)
        )
        assertThat(osmAlreadyDrawn.baseRasterTileUrl).isEqualTo(osmOnline.baseRasterTileUrl)
    }

    @Test
    fun theDarkStylesDrawDarkAndOutlineForTheirDarkGround() {
        for (styleId in listOf(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK)) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = true),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = emptySet()
            )
            assertThat(plan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.DARK)
            assertThat(plan.backdrop.chrome).isEqualTo(MapChrome.DARK)
            assertThat(plan.backdrop).isEqualTo(mapBackdropFor(MapStyleCatalog.style(styleId)))
        }
    }

    @Test
    fun aStoredStyleNoLongerOfferedDrawsTheDefaultMap() {
        // The ids of the Stadia Maps and Thunderforest styles, which Android no longer offers.
        for (styleId in listOf("stadia_outdoors", "stadia_stamen_terrain", "thunderforest_outdoors")) {
            val plan = resolveMapStylePlan(
                overlayState = MapOverlayState(mapStyleId = styleId, showsHikingRoutes = true),
                allowRemoteRequests = true,
                loadedRemoteStyleIds = setOf(styleId)
            )
            assertThat(plan.usesOpenHikesVector).isTrue()
            assertThat(plan.openHikesVectorPalette).isEqualTo(OpenHikesVectorPaletteId.CARTO_LIGHT)
            assertThat(plan.baseRasterTileUrl).isNull()
            assertThat(plan.remoteStyleId).isNull()
            assertThat(plan.backdrop).isEqualTo(mapBackdropFor(MapStyleCatalog.default))
        }
    }
}
